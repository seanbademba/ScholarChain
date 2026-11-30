package io.scholarchain.services

import io.scholarchain.core.{
  Codec,
  DatasetContract,
  DatasetContracts,
  GraphWindow,
  RunId,
  RunManifest
}
import io.scholarchain.rag.{
  EmbeddingInputType,
  LambdaModelFunctionInvoker,
  ModelFunctionInvoker,
  ModelProviders,
  SemanticCorpus,
  SemanticParts,
  TitanV2Embedder
}
import io.scholarchain.storage.*

import java.net.URI
import java.nio.charset.StandardCharsets.UTF_8
import java.nio.file.{Files, Path}
import java.time.Duration
import scala.annotation.tailrec
import scala.jdk.CollectionConverters.*
import scala.util.control.NonFatal
import scala.util.{Try, Using}
import software.amazon.awssdk.core.client.config.ClientOverrideConfiguration
import software.amazon.awssdk.regions.Region
import software.amazon.awssdk.services.bedrockruntime.BedrockRuntimeClient
import software.amazon.awssdk.services.dynamodb.DynamoDbClient
import software.amazon.awssdk.services.neptunedata.NeptunedataClient
import software.amazon.awssdk.services.s3.S3Client
import software.amazon.awssdk.services.s3vectors.S3VectorsClient

private[services] enum LoadStep(val wire: String):
  case Graph extends LoadStep("graph")
  case Vectors extends LoadStep("vectors")

/** Every setting the loader reads, prefixed `SCHOLARCHAIN_SERVICE_` like the service roles. */
private[services] final case class LoadSettings(
    region: String,
    graphRunId: String,
    entityRunId: String,
    sparkRoot: Path,
    entityRoot: Path,
    window: GraphWindow,
    comparison: Vector[GraphWindow],
    tables: Map[OperationalTable, String],
    steps: Vector[LoadStep],
    graphBucket: Option[String],
    neptuneEndpoint: Option[URI],
    neptuneLoadRoleArn: Option[String],
    semanticBucket: Option[String],
    vectorBucket: Option[String],
    embedding: Option[EmbeddingSetting],
    maxVectors: Int,
    maxEmbeddingInvocations: Int,
    deadlineMillis: Long,
    pollMillis: Long,
    vectorBatchSize: Int,
    nonce: String,
    codeRevision: Option[String]
):
  /** The Neptune target scopes the completion records, so a replaced cluster is loaded again. */
  def graphTarget: String = neptuneEndpoint.fold("")(e => s"${e.getHost}:${e.getPort}")

private[services] object LoadSettings:
  /** SemanticCorpus.render and EmbeddingBatchQueue each cap one run at 15,000 documents. */
  val absoluteMaxVectors = 15000

  /** Bounded default; matches the Terraform `loader_max_vectors` default. */
  val defaultMaxVectors = 10000

  /** Room for the 10% retry headroom above the absolute vector cap. */
  val absoluteMaxInvocations = 16500
  private val bucketName = "[a-z0-9][a-z0-9.-]{1,61}[a-z0-9]"
  private val tableName = "[A-Za-z0-9_.-]{3,255}"
  private val roleArn = "arn:aws[a-z-]*:iam::[0-9]{12}:role/[A-Za-z0-9+=,.@_/-]{1,512}"

  /** Thrown with the setting name only. Values are never reported. */
  final class Problem(val setting: String) extends RuntimeException(setting, null, false, false)

  def from(env: Map[String, String]): LoadSettings =
    val config = ServiceMain.Configuration(env)
    def setting[A](key: String)(parse: => A): A =
      try parse
      catch
        case problem: Problem => throw problem
        case problem: ModelSettings.Problem => throw Problem(problem.setting)
        case NonFatal(_) => throw Problem(key)
    def required(key: String): String = setting(key)(config.required(key))
    def optional(key: String): Option[String] = config.optional(key)
    def int(key: String, default: Int, min: Int, max: Int): Int =
      setting(key)(config.int(key, default, min, max))
    def matching(key: String, pattern: String): String =
      val value = required(key)
      if value.matches(pattern) then value else throw Problem(key)
    def window(text: String): GraphWindow =
      val Array(first, last) = text.split("-", -1): @unchecked
      val parsed = GraphWindow(first.toInt, last.toInt)
      require(GraphWindow.validate("window", parsed).isEmpty)
      parsed

    setting("PROFILE")(require(required("PROFILE") == "configured"))
    val steps = setting("LOAD_STEPS") {
      val names = optional("LOAD_STEPS").getOrElse("graph,vectors").split(",", -1).toVector
      val selected = names.map(name => LoadStep.values.find(_.wire == name).get)
      require(selected.nonEmpty && selected.distinct.size == selected.size)
      LoadStep.values.toVector.filter(selected.contains)
    }
    val graph = steps.contains(LoadStep.Graph)
    val vectors = steps.contains(LoadStep.Vectors)
    val maxVectors = int("LOAD_MAX_VECTORS", defaultMaxVectors, 1, absoluteMaxVectors)
    val defaultInvocations = math.min(absoluteMaxInvocations, maxVectors + maxVectors / 10)
    LoadSettings(
      region = matching("REGION", "[a-z]{2}(-[a-z]+)+-[0-9]"),
      graphRunId = setting("GRAPH_RUN_ID") {
        val id = required("GRAPH_RUN_ID")
        require(RunId.pathToken(id).isRight)
        id
      },
      entityRunId = setting("ENTITY_RUN_ID") {
        val id = required("ENTITY_RUN_ID")
        require(RunId.pathToken(id).isRight)
        id
      },
      sparkRoot = setting("SPARK_ROOT")(Path.of(required("SPARK_ROOT"))),
      entityRoot = setting("ENTITY_ROOT")(Path.of(required("ENTITY_ROOT"))),
      window = setting("WINDOW_START") {
        window(s"${required("WINDOW_START").toInt}-${required("WINDOW_END").toInt}")
      },
      comparison = setting("COMPARISON_WINDOWS") {
        optional("COMPARISON_WINDOWS").fold(Vector.empty[GraphWindow])(
          _.split(",", -1).toVector.map(window)
        )
      },
      tables = OperationalTable.values.toVector
        .map(table => table -> matching("TABLE_" + table.configName, tableName))
        .toMap,
      steps = steps,
      graphBucket = Option.when(graph)(matching("GRAPH_BUCKET", bucketName)),
      neptuneEndpoint = Option.when(graph)(setting("NEPTUNE_ENDPOINT") {
        val endpoint = URI.create(required("NEPTUNE_ENDPOINT"))
        require(
          endpoint.getScheme == "https" && endpoint.getHost != null && endpoint.getPort > 0 &&
            endpoint.getUserInfo == null && endpoint.getQuery == null &&
            endpoint.getFragment == null && Option(endpoint.getPath).forall(p =>
              p.isEmpty || p == "/"
            )
        )
        endpoint
      }),
      neptuneLoadRoleArn = Option.when(graph)(matching("NEPTUNE_LOAD_ROLE_ARN", roleArn)),
      semanticBucket = Option.when(vectors)(matching("SEMANTIC_BUCKET", bucketName)),
      vectorBucket =
        Option.when(vectors)(matching("VECTOR_BUCKET", "[a-z0-9][a-z0-9-]{1,61}[a-z0-9]")),
      // The loader embeds only: it never reads SYNTHESIS_PROVIDER or the synthesis function ARN.
      embedding = Option.when(vectors)(setting("EMBEDDING_MODEL")(ModelSettings.embedding(config))),
      maxVectors = maxVectors,
      maxEmbeddingInvocations =
        int("LOAD_MAX_EMBEDDING_INVOCATIONS", defaultInvocations, 1, absoluteMaxInvocations),
      deadlineMillis = int("LOAD_DEADLINE_MS", 2700000, 60000, 7200000).toLong,
      pollMillis = int("LOAD_NEPTUNE_POLL_MS", 15000, 1000, 60000).toLong,
      vectorBatchSize = int("LOAD_VECTOR_BATCH_SIZE", 20, 1, 100),
      nonce = optional("LOAD_NONCE").fold(java.util.UUID.randomUUID().toString) { value =>
        if value.matches("[A-Za-z0-9-]{1,64}") then value else throw Problem("LOAD_NONCE")
      },
      codeRevision = optional("CODE_REVISION").map { value =>
        if value.matches("[0-9a-f]{40}") then value else throw Problem("CODE_REVISION")
      }
    )

/** The adapters the loader writes through. Graph staging and semantic text may share a bucket. */
private[services] final case class LoadPorts(
    graphObjects: ObjectStore,
    semanticObjects: ObjectStore,
    operational: OperationalStore,
    graph: Option[GraphIngestion],
    vectors: Option[VectorIngestion],
    embedder: Option[BatchEmbedder]
)

/** One bounded, rerunnable load of a completed Spark/ER snapshot into Neptune and S3 Vectors.
  *
  * Graph: GraphLoader stages content-addressed CSV; ArtifactRegistry records each started Neptune
  * job and its verified completion, so a rerun resumes or skips instead of loading again. Vectors:
  * EmbeddingBatchQueue reservations and completions skip finished work; the caps are checked before
  * staging and before every provider call.
  */
private[services] final class SnapshotLoad(
    settings: LoadSettings,
    ports: LoadPorts,
    now: () => Long,
    sleep: Long => Unit
):
  import SnapshotLoad.*

  private val started = now()
  private val deadline = started + settings.deadlineMillis
  private val registry = OperationalLoader(ports.operational)
  private val ledger = LoadLedger(registry, settings.graphRunId)
  private val token = RunId.pathToken(settings.graphRunId).toOption.get
  private val windows = settings.window +: settings.comparison

  val graphResult: ujson.Obj = ujson.Obj()
  val vectorResult: ujson.Obj = ujson.Obj()

  /** Runs the selected steps in order and stops at the first failure. */
  def run(): Either[(String, StorageFailure), Unit] =
    for
      snapshot <- RuntimeSnapshotLoader
        .load(
          settings.sparkRoot,
          settings.graphRunId,
          settings.entityRoot,
          settings.entityRunId,
          settings.window,
          settings.comparison
        )
        .left
        .map("snapshot" -> _)
      _ <-
        if settings.steps.contains(LoadStep.Graph) then graph(snapshot).left.map("graph" -> _)
        else Right(())
      _ <-
        if settings.steps.contains(LoadStep.Vectors) then vectors().left.map("vectors" -> _)
        else Right(())
    yield ()

  private def graph(snapshot: RuntimeSnapshot): StorageResult[Unit] =
    for
      ingestion <- ports.graph.toRight(failure(FailureKind.Invalid, "load-config", "no graph port"))
      nodes <- runDirectory(DatasetContracts.graphNodes).flatMap(parts).flatMap(readDataset(_))
      edges <- runDirectory(DatasetContracts.graphEdges).flatMap(parts).flatMap(readDataset(_))
      parsed <- GraphLoadInput.fromJsonLines(nodes, edges)
      input = parsed.copy(researcherMetrics = snapshot.metrics)
      loader = GraphLoader(ObjectLoader(ports.graphObjects), ingestion, ledger)
      staged <- loader.stage(settings.graphRunId, input)
      _ = record(
        graphResult,
        "manifestKey" -> staged.manifestObject.key.value,
        "verticesStaged" -> staged.manifest.nodeCount,
        "edgesStaged" -> staged.manifest.relationshipCount,
        "metricsStaged" -> staged.manifest.metricCount
      )
      _ <- neptune(loader, staged)
    yield ()

  private def neptune(loader: GraphLoader, staged: StagedGraph): StorageResult[Unit] =
    val namespace = s"neptune-load-v1/${settings.graphTarget}"
    val subject = staged.manifestObject.key.value
    def key(suffix: String) = TableKey.artifact(namespace, s"$subject#$suffix")
    def job(record: OperationalRecord): StorageResult[GraphLoadJob] =
      Try(ujson.read(record.json)("loadId").str).toOption
        .filter(_.matches("[A-Za-z0-9-]{1,100}"))
        .map(GraphLoadJob(_))
        .toRight(failure(FailureKind.Conflict, "neptune-registry", "malformed load record"))
    def attempts(n: Int, found: Vector[(Int, GraphLoadJob)]): StorageResult[
      Vector[(Int, GraphLoadJob)]
    ] =
      if n > maxGraphAttempts then Right(found)
      else
        registry.get(OperationalTable.ArtifactRegistry, key(s"attempt-$n")).flatMap {
          case None => Right(found)
          case Some(record) => job(record).flatMap(j => attempts(n + 1, found :+ (n -> j)))
        }
    def start(n: Int): StorageResult[(Int, GraphLoadJob, GraphLoadStatus)] =
      for
        _ <- withinDeadline("neptune-start")
        job <- loader.start(staged)
        _ = record(graphResult, "loadId" -> job.id, "attempt" -> n)
        _ <- registry.put(
          OperationalTable.ArtifactRegistry,
          OperationalRecord(key(s"attempt-$n"), ujson.write(ujson.Obj("loadId" -> job.id)))
        )
        status <- poll(loader, job)
      yield (n, job, status)

    registry.get(OperationalTable.ArtifactRegistry, key("complete")).flatMap {
      case Some(done) =>
        job(done).map { j =>
          record(
            graphResult,
            "loadId" -> j.id,
            "neptuneStatus" -> "LOAD_COMPLETED",
            "skipped" -> true
          )
        }
      case None =>
        for
          previous <- attempts(1, Vector.empty)
          outcome <- previous.lastOption match
            case None => start(1)
            case Some((n, j)) =>
              record(graphResult, "loadId" -> j.id, "attempt" -> n)
              poll(loader, j).flatMap { status =>
                if !status.succeeded && n < maxGraphAttempts then start(n + 1)
                else Right((n, j, status))
              }
          (_, finished, status) = outcome
          _ = record(graphResult, "skipped" -> false)
          _ <-
            if status.succeeded then
              registry
                .put(
                  OperationalTable.ArtifactRegistry,
                  OperationalRecord(
                    key("complete"),
                    ujson.write(ujson.Obj("loadId" -> finished.id, "status" -> status.state))
                  )
                )
                .map(_ => ())
            else
              Left(
                failure(
                  FailureKind.Rejected,
                  "neptune-load",
                  "Neptune load did not complete cleanly"
                )
              )
        yield ()
    }

  private def poll(loader: GraphLoader, job: GraphLoadJob): StorageResult[GraphLoadStatus] =
    @tailrec def loop(errors: Int): StorageResult[GraphLoadStatus] =
      loader.status(job) match
        case Right(status) =>
          record(graphResult, "neptuneStatus" -> safeState(status.state))
          if !inProgress(status.state) then Right(status)
          else if now() + settings.pollMillis > deadline then
            Left(deadlineFailure("neptune-status"))
          else
            sleep(settings.pollMillis)
            loop(0)
        case Left(error)
            if error.kind == FailureKind.Transient && errors < maxStatusErrors &&
              now() + settings.pollMillis <= deadline =>
          sleep(settings.pollMillis)
          loop(errors + 1)
        case Left(error) => Left(error)
    loop(0)

  private def vectors(): StorageResult[Unit] =
    val guarded = ports.embedder.map(GuardedEmbedder(_, settings.maxEmbeddingInvocations))
    val counting = ports.vectors.map(CountingVectors(_))
    val result =
      for
        embedder <- guarded.toRight(failure(FailureKind.Invalid, "load-config", "no embedder"))
        target <- counting.toRight(failure(FailureKind.Invalid, "load-config", "no vector port"))
        _ <- withinDeadline("vector-render")
        snapshotLabel <- sourceSnapshot()
        nodes <- runDirectory(DatasetContracts.graphNodes).flatMap(parts)
        edges <- runDirectory(DatasetContracts.graphEdges).flatMap(parts)
        communities <- foldResult(windows, Vector.empty[Path]) { (all, w) =>
          summaryDirectory("graph-communities", w).flatMap(parts).map(all ++ _)
        }
        paths <- foldResult(windows, Vector.empty[Path]) { (all, w) =>
          summaryDirectory("graph-paths", w)
            .flatMap { dir =>
              if Files.isDirectory(dir) then parts(dir) else Right(Vector.empty)
            }
            .map(all ++ _)
        }
        documents <- SemanticCorpus.render(
          SemanticParts(settings.graphRunId, snapshotLabel, nodes, edges, communities, paths)
        )
        _ = record(
          vectorResult,
          "documentsRendered" -> documents.size,
          "modelVersion" -> embedder.model.version
        )
        _ <-
          if documents.size <= settings.maxVectors then Right(())
          else Left(failure(FailureKind.Rejected, "load-cap", "documents exceed LOAD_MAX_VECTORS"))
        queue = EmbeddingBatchQueue(
          ports.semanticObjects,
          target,
          registry,
          VectorLoadPolicy(batchSize = settings.vectorBatchSize),
          delay => sleep(delay.toMillis)
        )
        stage <- queue.stageWithReport(settings.graphRunId, embedder.model, documents)
        _ = record(
          vectorResult,
          "manifestKey" -> stage.manifestKey.value,
          "documentsStaged" -> stage.textObjects
        )
        report <- queue.run(stage.manifestKey, embedder)
        _ = record(
          vectorResult,
          "vectorsSkipped" -> report.skipped,
          "vectorsFailed" -> report.rejected.size
        )
        _ <-
          if report.rejected.isEmpty then Right(())
          else Left(failure(FailureKind.Rejected, "vector-load", "vectors were rejected"))
      yield ()
    counting.foreach(c => record(vectorResult, "vectorsWritten" -> c.written))
    guarded.foreach { g =>
      record(vectorResult, "embeddingInvocations" -> g.invocations)
      g.tokens.foreach(t => record(vectorResult, "reportedInputTokens" -> ujson.Num(t.toDouble)))
    }
    result

  /** Bounds every provider call by the invocation cap and the overall deadline. */
  private final class GuardedEmbedder(inner: BatchEmbedder, cap: Int) extends BatchEmbedder:
    val model: EmbeddingModelSpec = inner.model
    var invocations = 0
    var tokens: Option[Long] = None
    def embed(texts: Vector[String]): StorageResult[Vector[Vector[Float]]] =
      embedMeasured(texts).map(_.values)
    override def embedMeasured(texts: Vector[String]): StorageResult[MeasuredEmbeddings] =
      if now() >= deadline then Left(deadlineFailure("bedrock-embedding"))
      else if invocations.toLong + texts.size > cap then
        Left(failure(FailureKind.Rejected, "load-cap", "LOAD_MAX_EMBEDDING_INVOCATIONS reached"))
      else
        // Counted before the call: an upper bound of billed requests, also on partial failure.
        invocations += texts.size
        inner.embedMeasured(texts).map { batch =>
          batch.reportedInputTokens.foreach(t => tokens = Some(tokens.getOrElse(0L) + t))
          batch
        }

  private final class CountingVectors(inner: VectorIngestion) extends VectorIngestion:
    var written = 0
    def bucketName: String = inner.bucketName
    def createBucket(): StorageResult[WriteOutcome] = inner.createBucket()
    def createIndex(config: VectorIndexConfig): StorageResult[WriteOutcome] =
      inner.createIndex(config)
    def put(index: VectorIndex, rows: Vector[Embedding]): StorageResult[Unit] =
      inner.put(index, rows).map(_ => written += rows.size)

  private def withinDeadline(operation: String): StorageResult[Unit] =
    if now() < deadline then Right(()) else Left(deadlineFailure(operation))

  private def runDirectory(contract: DatasetContract): StorageResult[Path] =
    contract
      .directory(settings.sparkRoot.toString, Map("run" -> token))
      .left
      .map(_ => failure(FailureKind.Invalid, "load-input", "invalid Spark run partition"))
      .map(Path.of(_))

  private def summaryDirectory(name: String, w: GraphWindow): StorageResult[Path] =
    DatasetContracts
      .windowToken(w)
      .left
      .map(_ => failure(FailureKind.Invalid, "load-input", "invalid window"))
      .map(t => settings.sparkRoot.resolve(s"curated/$name/v1/run=$token/window=$t"))

  private def sourceSnapshot(): StorageResult[String] =
    for
      dir <- DatasetContracts.runManifests
        .directory(settings.sparkRoot.toString, Map("run" -> token))
        .left
        .map(_ => failure(FailureKind.Invalid, "load-input", "invalid manifest partition"))
      raw <- io("unreadable Spark manifest") {
        val file = Path.of(dir).resolve("manifest.json")
        require(Files.isRegularFile(file) && Files.size(file) <= maxManifestBytes)
        Files.readString(file, UTF_8)
      }
      manifest <- Codec
        .parse[RunManifest](raw)
        .left
        .map(_ => failure(FailureKind.Invalid, "load-input", "invalid Spark manifest"))
      label <- manifest.inputs
        .find(_.dataset == "hadoop-run-manifest")
        .map(_.snapshot)
        .toRight(failure(FailureKind.Invalid, "load-input", "Spark manifest lacks its source"))
    yield label

  private def parts(directory: Path): StorageResult[Vector[Path]] =
    io("missing or incomplete JSONL partition") {
      require(Files.isRegularFile(directory.resolve("_SUCCESS")))
      val files = Using.resource(Files.list(directory)) { stream =>
        stream
          .iterator()
          .asScala
          .filter(_.getFileName.toString.matches("part-[^/]+[.]jsonl"))
          .take(maxParts + 1)
          .toVector
          .sortBy(_.getFileName.toString)
      }
      require(files.nonEmpty && files.size <= maxParts && files.forall(Files.isRegularFile(_)))
      files
    }

private[services] object SnapshotLoad:
  val command = "load"
  val resultPrefix = "LOAD-RESULT "
  val maxGraphAttempts = 3
  private val maxStatusErrors = 3
  private val maxParts = 100

  /** Matches the storage GraphLoadInput and rag SemanticCorpus input bounds (128 MiB). Record
    * counts are bounded by those libraries, so the loader adds no row bound of its own.
    */
  val maxDatasetBytes: Long = 128L * 1024 * 1024
  private val maxManifestBytes = 1024 * 1024
  private val inProgress = Set("LOAD_NOT_STARTED", "LOAD_IN_PROGRESS", "LOAD_IN_QUEUE")

  def selected(args: Array[String]): Boolean = args.length == 1 && args(0) == command

  def datasetBoundDetail(limit: Long): String = s"JSONL dataset exceeds the $limit-byte bound"

  /** Reads one dataset's completed parts as UTF-8, refusing more than `limit` bytes in total. */
  private[services] def readDataset(
      files: Vector[Path],
      limit: Long = maxDatasetBytes
  ): StorageResult[String] =
    for
      total <- io("unreadable JSONL partition")(files.iterator.map(Files.size(_)).sum)
      _ <-
        if total <= limit then Right(())
        else Left(failure(FailureKind.Invalid, "load-input", datasetBoundDetail(limit)))
      texts <- io("unreadable JSONL partition") {
        files.map { file =>
          val bytes = Files.readAllBytes(file)
          require(bytes.length.toLong <= limit)
          UTF_8.newDecoder().decode(java.nio.ByteBuffer.wrap(bytes)).toString
        }
      }
    yield if texts.size == 1 then texts.head else texts.mkString("\n")

  private def io[A](detail: String)(body: => A): StorageResult[A] =
    Try(body).toOption.toRight(failure(FailureKind.Invalid, "load-input", detail))

  private def failure(kind: FailureKind, operation: String, detail: String): StorageFailure =
    StorageFailure(kind, operation, detail)

  private def deadlineFailure(operation: String): StorageFailure =
    failure(FailureKind.Rejected, "load-deadline", s"LOAD_DEADLINE_MS reached at $operation")

  private def safeState(state: String): String =
    if state.matches("[A-Z_]{1,64}") then state else "UNRECOGNIZED"

  private def foldResult[A, B](items: Iterable[A], zero: B)(
      step: (B, A) => StorageResult[B]
  ): StorageResult[B] =
    items.foldLeft[StorageResult[B]](Right(zero))((state, item) => state.flatMap(step(_, item)))

  private def record(target: ujson.Obj, values: (String, ujson.Value)*): Unit =
    values.foreach((k, v) => target(k) = v)

  /** Fixed-alphabet, bounded failure text. Storage details carry IDs and codes, never payloads. */
  private def safe(text: String): String =
    text
      .take(200)
      .map(c => if c.isLetterOrDigit && c < 128 || " :._/()#,=-".contains(c) then c else '?')

  /** The task entry point. Prints exactly one LOAD-RESULT line on stdout and returns the exit code.
    */
  def main(env: Map[String, String]): Int =
    // Before any SDK class logs: route the loader's logging to stderr at WARN, keeping stdout to the
    // single result line. The service roles never set this property.
    System.setProperty("logback.configurationFile", "scholarchain-loader-logback.xml")
    val clients = scala.collection.mutable.ArrayBuffer.empty[AutoCloseable]
    val (code, line) =
      try execute(env, settings => awsPorts(settings, clients), monotonicMillis, Thread.sleep)
      finally
        clients.reverseIterator.foreach(client =>
          try client.close()
          catch case NonFatal(_) => ()
        )
    System.out.println(line)
    System.out.flush()
    code

  private def monotonicMillis(): Long = System.nanoTime() / 1000000L

  /** Testable composition: settings, ports, the load and the evidence line. */
  def execute(
      env: Map[String, String],
      open: LoadSettings => LoadPorts,
      now: () => Long,
      sleep: Long => Unit
  ): (Int, String) =
    val started = now()
    var settings: Option[LoadSettings] = None
    var load: Option[SnapshotLoad] = None
    val outcome: Either[(String, StorageFailure), Unit] =
      try
        val parsed = LoadSettings.from(env)
        settings = Some(parsed)
        val ports =
          try open(parsed)
          catch
            case NonFatal(_) =>
              throw ClientProblem()
        val runner = SnapshotLoad(parsed, ports, now, sleep)
        load = Some(runner)
        runner.run()
      catch
        case problem: LoadSettings.Problem =>
          Left(
            "configuration" -> failure(
              FailureKind.Invalid,
              "load-config",
              s"missing or invalid setting ${problem.setting}"
            )
          )
        case _: ClientProblem =>
          Left(
            "configuration" -> failure(FailureKind.Invalid, "load-clients", "client setup failed")
          )
        case _: InterruptedException =>
          Thread.currentThread().interrupt()
          Left("interrupted" -> failure(FailureKind.Transient, "load-interrupted", "interrupted"))
        case NonFatal(_) =>
          Left("unexpected" -> failure(FailureKind.Rejected, "load-unexpected", "unexpected error"))
    val json = ujson.Obj(
      "schemaVersion" -> 1,
      "status" -> (if outcome.isRight then "succeeded" else "failed"),
      "steps" -> ujson.Arr.from(settings.fold(Vector.empty[String])(_.steps.map(_.wire))),
      "graphRunId" -> settings.fold[ujson.Value](ujson.Null)(s => s.graphRunId),
      "entityRunId" -> settings.fold[ujson.Value](ujson.Null)(s => s.entityRunId),
      "nonce" -> settings.fold[ujson.Value](ujson.Null)(s => s.nonce),
      "codeRevision" -> settings
        .flatMap(_.codeRevision)
        .fold[ujson.Value](ujson.Null)(ujson.Str(_)),
      "graph" -> stepResult(settings, load, LoadStep.Graph, graphKeys, _.graphResult),
      "vectors" -> stepResult(settings, load, LoadStep.Vectors, vectorKeys, _.vectorResult),
      "failure" -> outcome.fold(
        (step, error) =>
          ujson.Obj(
            "step" -> step,
            "operation" -> safe(error.operation),
            "kind" -> error.kind.toString,
            "detail" -> safe(error.detail)
          ),
        _ => ujson.Null
      ),
      "elapsedMs" -> ujson.Num((now() - started).toDouble)
    )
    (if outcome.isRight then 0 else 1, resultPrefix + ujson.write(json))

  /** Every documented key is always present; unknown values are null. */
  val graphKeys: Vector[String] = Vector(
    "manifestKey",
    "loadId",
    "attempt",
    "neptuneStatus",
    "skipped",
    "verticesStaged",
    "edgesStaged",
    "metricsStaged"
  )
  val vectorKeys: Vector[String] = Vector(
    "manifestKey",
    "modelVersion",
    "documentsRendered",
    "documentsStaged",
    "vectorsWritten",
    "vectorsSkipped",
    "vectorsFailed",
    "embeddingInvocations",
    "reportedInputTokens"
  )

  private def stepResult(
      settings: Option[LoadSettings],
      load: Option[SnapshotLoad],
      step: LoadStep,
      keys: Vector[String],
      values: SnapshotLoad => ujson.Obj
  ): ujson.Value =
    if !settings.exists(_.steps.contains(step)) then ujson.Null
    else
      val found = load.map(values).getOrElse(ujson.Obj())
      ujson.Obj.from(keys.map(k => k -> found.value.getOrElse(k, ujson.Null)))

  private final class ClientProblem extends RuntimeException(null, null, false, false)

  /** Semantic text and vector checkpoints are read back, and a missing checkpoint is normal. The
    * exact-key list probe makes absence independent of GetObject's 404-versus-403 answer. The
    * write-only graph store keeps the default.
    */
  private[services] def semanticStore(client: S3Client, bucket: String): ObjectStore =
    AwsObjectStore(client, bucket, listBeforeGet = true)

  /** The corpus embedder. Only the selected provider's client is built; Voyage embeds documents. */
  private[services] def loaderEmbedder(
      setting: EmbeddingSetting,
      bedrock: () => BedrockRuntimeClient,
      invoker: () => ModelFunctionInvoker
  ): BatchEmbedder =
    setting match
      case EmbeddingSetting.Titan(config) => TitanV2Embedder(bedrock(), config)
      case EmbeddingSetting.Voyage(arn, config) =>
        ModelProviders.voyageEmbedder(invoker(), arn, EmbeddingInputType.Document, config)

  private def awsPorts(
      settings: LoadSettings,
      clients: scala.collection.mutable.ArrayBuffer[AutoCloseable]
  ): LoadPorts =
    def own[A <: AutoCloseable](client: A): A =
      clients += client
      client
    val region = Region.of(settings.region)
    // Bulk uploads of bounded CSV and batched writes need longer than the request-path bounds.
    val storeLimits = ClientOverrideConfiguration
      .builder()
      .apiCallTimeout(Duration.ofSeconds(30))
      .apiCallAttemptTimeout(Duration.ofSeconds(15))
      .build()
    // The existing service bounds for Bedrock model calls.
    val modelLimits = ClientOverrideConfiguration
      .builder()
      .apiCallTimeout(Duration.ofSeconds(3))
      .apiCallAttemptTimeout(Duration.ofSeconds(2))
      .build()
    val s3 = own(S3Client.builder().region(region).overrideConfiguration(storeLimits).build())
    val dynamo =
      own(DynamoDbClient.builder().region(region).overrideConfiguration(storeLimits).build())
    val graph = settings.neptuneEndpoint.map { endpoint =>
      val neptune = own(
        NeptunedataClient
          .builder()
          .region(region)
          .endpointOverride(endpoint)
          .overrideConfiguration(storeLimits)
          .build()
      )
      AwsGraphIngestion(
        neptune,
        settings.graphBucket.get,
        settings.region,
        settings.neptuneLoadRoleArn.get
      )
    }
    val vectors = settings.vectorBucket.map { bucket =>
      AwsVectorIngestion(
        own(S3VectorsClient.builder().region(region).overrideConfiguration(storeLimits).build()),
        bucket
      )
    }
    val embedder = settings.embedding.map(
      loaderEmbedder(
        _,
        () =>
          own(
            BedrockRuntimeClient.builder().region(region).overrideConfiguration(modelLimits).build()
          ),
        () => new LambdaModelFunctionInvoker(own(LambdaModelFunctionInvoker.buildClient(region)))
      )
    )
    val semanticBucket = settings.semanticBucket.orElse(settings.graphBucket).get
    LoadPorts(
      AwsObjectStore(s3, settings.graphBucket.getOrElse(semanticBucket)),
      semanticStore(s3, semanticBucket),
      AwsOperationalStore(dynamo, settings.tables),
      graph,
      vectors,
      embedder
    )
