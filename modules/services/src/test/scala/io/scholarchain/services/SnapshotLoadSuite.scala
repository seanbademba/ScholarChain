package io.scholarchain.services

import io.scholarchain.core.*
import io.scholarchain.storage.*
import java.nio.charset.StandardCharsets.UTF_8
import java.nio.file.{Files, Path}
import scala.collection.immutable.SortedMap
import scala.collection.mutable

/** Local fakes only: no AWS client is constructed and no model is invoked. */
private object LoadFixtures:
  val researcherA = "researcher:sc:v1:" + "a" * 64
  val researcherB = "researcher:sc:v1:" + "b" * 64
  val workId = "work:dblp:conf/example/Smith2023"
  val window = GraphWindow(2020, 2024)
  val model = EmbeddingModelSpec("fixture-embedding-v1", 3)

  final case class Snapshot(sparkRoot: Path, sparkRun: String, entityRoot: Path, entityRun: String)

  /** Immutable conditional-put semantics, stored as plain byte arrays. */
  final class MemoryObjects extends ObjectStore:
    val records = mutable.Map.empty[ObjectKey, (Array[Byte], ObjectSource, String)]
    var inserted = 0
    def put(
        key: ObjectKey,
        payload: Array[Byte],
        source: ObjectSource,
        contentType: String
    ): StorageResult[WriteOutcome] =
      records.get(key) match
        case None =>
          records(key) = (payload.clone(), source, contentType)
          inserted += 1
          Right(WriteOutcome.Inserted)
        case Some((bytes, s, c))
            if java.util.Arrays.equals(bytes, payload) && s == source && c == contentType =>
          Right(WriteOutcome.AlreadyPresent)
        case _ => Left(StorageFailure(FailureKind.Conflict, "fake-put", "conflict"))
    def get(key: ObjectKey, maxBytes: Int): StorageResult[Option[Array[Byte]]] =
      Right(records.get(key).map(_._1.clone()))

  final class MemoryOperational extends OperationalStore:
    val records = mutable.Map.empty[(OperationalTable, TableKey), OperationalRecord]
    def put(table: OperationalTable, record: OperationalRecord): StorageResult[WriteOutcome] =
      records.get((table, record.key)) match
        case None =>
          records((table, record.key)) = record
          Right(WriteOutcome.Inserted)
        case Some(existing) if existing == record => Right(WriteOutcome.AlreadyPresent)
        case _ => Left(StorageFailure(FailureKind.Conflict, "fake-operational", "conflict"))
    def get(table: OperationalTable, key: TableKey): StorageResult[Option[OperationalRecord]] =
      Right(records.get((table, key)))

  /** Each started job reports the scripted states in order, then repeats the last one. */
  final class ScriptedNeptune(var script: Vector[String]) extends GraphIngestion:
    val started = mutable.ArrayBuffer.empty[StagedGraph]
    private val states = mutable.Map.empty[String, Vector[String]]
    def start(staged: StagedGraph): StorageResult[GraphLoadJob] =
      started += staged
      val job = GraphLoadJob(s"fixture-load-${started.size}")
      states(job.id) = script
      Right(job)
    def status(job: GraphLoadJob): StorageResult[GraphLoadStatus] =
      states.get(job.id) match
        case None => Left(StorageFailure(FailureKind.Missing, "fake-status", "unknown job"))
        case Some(remaining) =>
          if remaining.size > 1 then states(job.id) = remaining.tail
          val state = remaining.head
          Right(GraphLoadStatus(state, Some(if state == "LOAD_COMPLETED" then 0L else 1L)))
    def finishAll(): Unit = states.keys.foreach(id => states(id) = Vector("LOAD_COMPLETED"))

  final class MemoryVectors extends VectorIngestion:
    val bucketName = "fixture-vectors"
    val records = mutable.Map.empty[String, Embedding]
    def createBucket(): StorageResult[WriteOutcome] = Right(WriteOutcome.AlreadyPresent)
    def createIndex(config: VectorIndexConfig): StorageResult[WriteOutcome] =
      Right(WriteOutcome.AlreadyPresent)
    def put(index: VectorIndex, vectors: Vector[Embedding]): StorageResult[Unit] =
      vectors.foreach(v => records(v.key) = v)
      Right(())

  final class FixtureEmbedder extends BatchEmbedder:
    val model: EmbeddingModelSpec = LoadFixtures.model
    var calls = 0
    def embed(texts: Vector[String]): StorageResult[Vector[Vector[Float]]] =
      embedMeasured(texts).map(_.values)
    override def embedMeasured(texts: Vector[String]): StorageResult[MeasuredEmbeddings] =
      calls += texts.size
      Right(MeasuredEmbeddings(texts.map(_ => Vector(0.25f, 0.5f, 0.75f)), Some(7L * texts.size)))

  final class Stores(neptuneScript: Vector[String] = Vector("LOAD_COMPLETED")):
    val objects = MemoryObjects()
    val operational = MemoryOperational()
    val neptune = ScriptedNeptune(neptuneScript)
    val vectors = MemoryVectors()
    val embedder = FixtureEmbedder()
    def ports: LoadPorts =
      LoadPorts(objects, objects, operational, Some(neptune), Some(vectors), Some(embedder))

  /** A manual clock: sleeping advances it, so deadlines are deterministic and instant. */
  final class Clock(var millis: Long = 1000L):
    def now(): Long = millis
    def sleep(delay: Long): Unit = millis += delay

  def env(snapshot: Snapshot, extra: (String, String)*): Map[String, String] =
    (Map(
      "PROFILE" -> "configured",
      "REGION" -> "us-east-1",
      "GRAPH_RUN_ID" -> snapshot.sparkRun,
      "ENTITY_RUN_ID" -> snapshot.entityRun,
      "SPARK_ROOT" -> snapshot.sparkRoot.toString,
      "ENTITY_ROOT" -> snapshot.entityRoot.toString,
      "WINDOW_START" -> "2020",
      "WINDOW_END" -> "2024",
      "GRAPH_BUCKET" -> "fixture-lake",
      "NEPTUNE_ENDPOINT" -> "https://neptune.fixture.invalid:8182",
      "NEPTUNE_LOAD_ROLE_ARN" -> "arn:aws:iam::123456789012:role/fixture-neptune-import",
      "SEMANTIC_BUCKET" -> "fixture-lake",
      "VECTOR_BUCKET" -> "fixture-vectors",
      "EMBEDDING_MODEL" -> "amazon.titan-embed-text-v2:0",
      "EMBEDDING_REVISION" -> "fixture-v1",
      "EMBEDDING_DIMENSION" -> "256",
      "LOAD_NONCE" -> "fixture-nonce-1",
      "CODE_REVISION" -> "c" * 40
    ) ++ OperationalTable.values.map(t => "TABLE_" + t.configName -> s"fixture-${t.configName}") ++
      extra).map((k, v) => "SCHOLARCHAIN_SERVICE_" + k -> v)

  def run(
      environment: Map[String, String],
      stores: Stores,
      clock: Clock = Clock()
  ): (Int, ujson.Value) =
    val (code, line) = SnapshotLoad.execute(environment, _ => stores.ports, clock.now, clock.sleep)
    assert(line.startsWith(SnapshotLoad.resultPrefix), line)
    assert(!line.contains("\n"))
    (code, ujson.read(line.stripPrefix(SnapshotLoad.resultPrefix)))

  /** Completed Spark and ER exports that satisfy RuntimeSnapshotLoader, GraphLoader validation and
    * SemanticCorpus: two researchers, one shared paper, two communities and one path.
    */
  def snapshot(): Snapshot =
    val root = Files.createTempDirectory("scholarchain-loader-fixture-")
    val sparkRoot = Files.createDirectory(root.resolve("graph"))
    val entityRoot = Files.createDirectory(root.resolve("entity"))
    val C = DatasetContracts
    def manifest(stage: String, code: String, inputs: Vector[InputSnapshot]): RunManifest =
      RunManifest
        .create(stage, code, "d" * 64, "fixture", inputs, "2026-11-29T00:00:00Z")
        .toOption
        .get
    val entity = manifest(
      "entity-resolution",
      "entity-fixture",
      Vector(InputSnapshot("source", "2024", "a" * 64))
    )
    val entityBytes = Codec.write(entity)
    val spark = manifest(
      "spark-analytics",
      "spark-fixture",
      Vector(
        InputSnapshot("hadoop-run-manifest", "2024", "c" * 64),
        InputSnapshot(
          "er-run-manifest",
          "2024",
          java.util.HexFormat
            .of()
            .formatHex(
              java.security.MessageDigest.getInstance("SHA-256").digest(entityBytes.getBytes(UTF_8))
            )
        )
      )
    )
    val entityToken = RunId.pathToken(entity.runId).toOption.get
    val sparkToken = RunId.pathToken(spark.runId).toOption.get
    val windowToken = C.windowToken(window).toOption.get
    def partition(base: Path, contract: DatasetContract, values: (String, String)*): Path =
      Path.of(contract.directory(base.toString, values.toMap).toOption.get)
    def source(id: String, run: RunManifest): Provenance =
      Provenance("fixture", id, "2024", run.runId, run.codeVersion, 1)
    val coauthorId =
      CoauthorEdgeId.of(researcherA, researcherB, 2020, 2024, "fixture-v1").toOption.get
    def metric(id: String) = ResearcherMetrics(
      id,
      1,
      1,
      1,
      1.0,
      1,
      Vector(workId),
      1.0,
      s"cc:$researcherA",
      communityId = Some(s"community:$id"),
      windowStartYear = 2020,
      windowEndYear = 2024,
      policyVersion = "fixture-v1",
      provenance = source(id, spark)
    )
    def node(id: String, kind: NodeClass, label: String, props: (String, String)*) =
      GraphNode(id, kind, label, SortedMap(props*), source(id, spark))
    def authored(person: String, suffix: String) =
      GraphEdge(
        "gedge:v1:" + suffix * 64,
        person,
        EdgeClass.Authored,
        workId,
        SortedMap.empty,
        provenance = source(workId, spark)
      )
    val coauthored = GraphEdge(
      "gedge:v1:" + "c" * 64,
      researcherA,
      EdgeClass.CoauthoredWith,
      researcherB,
      SortedMap(
        "jointPublicationCount" -> "1",
        "firstCollaborationYear" -> "2023",
        "lastCollaborationYear" -> "2023",
        "coauthorEdgeId" -> coauthorId,
        "representativeWorkIdsJson" -> ujson.write(ujson.Arr(workId))
      ),
      Some(2020),
      Some(2024),
      source(coauthorId, spark)
    )
    def community(person: String) = ujson.write(
      ujson.Obj(
        "communityId" -> s"community:$person",
        "size" -> 1,
        "crossCommunityEdges" -> 1,
        "windowStartYear" -> 2020,
        "windowEndYear" -> 2024
      )
    )
    val path = ujson.write(
      ujson.Obj(
        "windowStartYear" -> 2020,
        "windowEndYear" -> 2024,
        "from" -> researcherA,
        "to" -> researcherB,
        "maxHops" -> 3,
        "found" -> true,
        "hops" -> 1,
        "researchers" -> ujson.Arr(researcherA, researcherB),
        "workIdsPerHop" -> ujson.Arr(ujson.Arr(workId))
      )
    )
    val part = "part-00000.jsonl"
    completed(
      partition(entityRoot, C.runManifests, "run" -> entityToken),
      "manifest.json",
      Vector(entityBytes)
    )
    completed(
      partition(sparkRoot, C.runManifests, "run" -> sparkToken),
      "manifest.json",
      Vector(Codec.write(spark))
    )
    completed(
      partition(entityRoot, C.canonicalResearchers, "run" -> entityToken),
      part,
      Vector(researcherA -> "Ada Fixture", researcherB -> "Ben Fixture").map((id, name) =>
        Codec.write(
          CanonicalResearcher(
            id,
            name,
            mentionCount = 1,
            resolutionPolicyVersion = "fixture-v1",
            confidence = 1.0,
            provenance = source(id, entity)
          )
        )
      )
    )
    completed(
      partition(sparkRoot, C.researcherMetrics, "run" -> sparkToken, "window" -> windowToken),
      part,
      Vector(Codec.write(metric(researcherA)), Codec.write(metric(researcherB)))
    )
    completed(
      partition(sparkRoot, C.coauthorEdges, "run" -> sparkToken, "window" -> windowToken),
      part,
      Vector(
        Codec.write(
          CoauthorEdge(
            coauthorId,
            researcherA,
            researcherB,
            1,
            2023,
            2023,
            Vector(workId),
            2020,
            2024,
            "fixture-v1",
            provenance = source(coauthorId, spark)
          )
        )
      )
    )
    completed(
      sparkRoot.resolve(s"curated/graph-communities/v1/run=$sparkToken/window=$windowToken"),
      part,
      Vector(community(researcherA), community(researcherB))
    )
    completed(
      sparkRoot.resolve(s"curated/graph-paths/v1/run=$sparkToken/window=$windowToken"),
      part,
      Vector(path)
    )
    completed(
      partition(sparkRoot, C.graphNodes, "run" -> sparkToken),
      part,
      Vector(
        node(researcherA, NodeClass.Researcher, "Ada Fixture"),
        node(researcherB, NodeClass.Researcher, "Ben Fixture"),
        node(workId, NodeClass.Work, "Fixture paper", "publicationYear" -> "2023")
      ).map(Codec.write(_))
    )
    completed(
      partition(sparkRoot, C.graphEdges, "run" -> sparkToken),
      part,
      Vector(authored(researcherA, "a"), authored(researcherB, "b"), coauthored).map(Codec.write(_))
    )
    Snapshot(sparkRoot, spark.runId, entityRoot, entity.runId)

  private def completed(directory: Path, name: String, lines: Vector[String]): Unit =
    Files.createDirectories(directory)
    Files.write(directory.resolve("_SUCCESS"), Array.emptyByteArray)
    val text = if name == "manifest.json" then lines.mkString else lines.mkString("", "\n", "\n")
    Files.writeString(directory.resolve(name), text, UTF_8)

final class SnapshotLoadSuite extends munit.FunSuite:
  import LoadFixtures.*

  /** The documented evidence contract: these keys, always present, nulls where unknown. */
  private val topLevel = Set(
    "schemaVersion",
    "status",
    "steps",
    "graphRunId",
    "entityRunId",
    "nonce",
    "codeRevision",
    "graph",
    "vectors",
    "failure",
    "elapsedMs"
  )

  private def keys(value: ujson.Value): Set[String] = value.obj.keySet.toSet

  test("a full load stages, loads once, embeds every document and prints the LOAD-RESULT line") {
    val f = snapshot()
    val stores = Stores()
    val (code, result) = run(env(f), stores)
    assertEquals(code, 0, result.toString)
    assertEquals(keys(result), topLevel)
    assertEquals(result("status").str, "succeeded")
    assertEquals(result("steps").arr.map(_.str).toVector, Vector("graph", "vectors"))
    assertEquals(result("graphRunId").str, f.sparkRun)
    assertEquals(result("entityRunId").str, f.entityRun)
    assertEquals(result("nonce").str, "fixture-nonce-1")
    assertEquals(result("codeRevision").str, "c" * 40)
    assertEquals(result("failure"), ujson.Null)
    val graph = result("graph")
    assertEquals(keys(graph), SnapshotLoad.graphKeys.toSet)
    assertEquals(graph("loadId").str, "fixture-load-1")
    assertEquals(graph("attempt").num.toInt, 1)
    assertEquals(graph("neptuneStatus").str, "LOAD_COMPLETED")
    assertEquals(graph("skipped").bool, false)
    assertEquals(graph("verticesStaged").num.toInt, 3)
    assertEquals(graph("edgesStaged").num.toInt, 3)
    assertEquals(graph("metricsStaged").num.toInt, 2)
    assert(graph("manifestKey").str.startsWith(s"graph/v1/${f.sparkRun}/neptune-manifests/"))
    val vectors = result("vectors")
    assertEquals(keys(vectors), SnapshotLoad.vectorKeys.toSet)
    // Two researcher profiles, one paper, two communities and one path.
    assertEquals(vectors("documentsRendered").num.toInt, 6)
    assertEquals(vectors("documentsStaged").num.toInt, 6)
    assertEquals(vectors("vectorsWritten").num.toInt, 6)
    assertEquals(vectors("vectorsSkipped").num.toInt, 0)
    assertEquals(vectors("vectorsFailed").num.toInt, 0)
    assertEquals(vectors("embeddingInvocations").num.toInt, 6)
    assertEquals(vectors("reportedInputTokens").num.toLong, 42L)
    assertEquals(vectors("modelVersion").str, model.version)
    assertEquals(stores.neptune.started.size, 1)
    assertEquals(stores.vectors.records.size, 6)
    assertEquals(stores.embedder.calls, 6)
  }

  test("a rerun with the same inputs skips the completed Neptune load and every vector") {
    val f = snapshot()
    val stores = Stores()
    assertEquals(run(env(f), stores)._1, 0)
    val objectsBefore = stores.objects.records.size
    val (code, result) = run(env(f, "LOAD_NONCE" -> "fixture-nonce-2"), stores)
    assertEquals(code, 0, result.toString)
    assertEquals(result("graph")("skipped").bool, true)
    assertEquals(result("graph")("loadId").str, "fixture-load-1")
    assertEquals(result("graph")("attempt"), ujson.Null)
    assertEquals(stores.neptune.started.size, 1)
    assertEquals(result("vectors")("vectorsWritten").num.toInt, 0)
    assertEquals(result("vectors")("vectorsSkipped").num.toInt, 6)
    assertEquals(result("vectors")("embeddingInvocations").num.toInt, 0)
    assertEquals(stores.embedder.calls, 6)
    assertEquals(stores.objects.records.size, objectsBefore)
  }

  test("the vector cap refuses the corpus before any staging and leaves no ledger entry") {
    val f = snapshot()
    val stores = Stores()
    val (code, result) =
      run(env(f, "LOAD_STEPS" -> "vectors", "LOAD_MAX_VECTORS" -> "5"), stores)
    assertEquals(code, 1)
    assertEquals(result("status").str, "failed")
    assertEquals(result("graph"), ujson.Null)
    assertEquals(result("failure")("step").str, "vectors")
    assertEquals(result("failure")("operation").str, "load-cap")
    assertEquals(result("vectors")("documentsRendered").num.toInt, 6)
    assertEquals(result("vectors")("documentsStaged"), ujson.Null)
    assertEquals(result("vectors")("embeddingInvocations").num.toInt, 0)
    assert(stores.objects.records.isEmpty)
    assert(stores.operational.records.isEmpty)
    assertEquals(stores.embedder.calls, 0)
    val tooHigh = run(env(f, "LOAD_MAX_VECTORS" -> "15001"), Stores())
    assertEquals(tooHigh._1, 1)
    assertEquals(tooHigh._2("failure")("detail").str, "missing or invalid setting LOAD_MAX_VECTORS")
  }

  test("the invocation cap stops between batches and a rerun completes only the remaining work") {
    val f = snapshot()
    val stores = Stores()
    val capped = env(
      f,
      "LOAD_STEPS" -> "vectors",
      "LOAD_VECTOR_BATCH_SIZE" -> "2",
      "LOAD_MAX_EMBEDDING_INVOCATIONS" -> "3"
    )
    val (code, result) = run(capped, stores)
    assertEquals(code, 1)
    assertEquals(result("failure")("operation").str, "load-cap")
    assert(stores.embedder.calls <= 3)
    val written = result("vectors")("vectorsWritten").num.toInt
    assertEquals(written, stores.vectors.records.size)
    assert(written > 0 && written < 6)
    val (again, resumed) = run(env(f, "LOAD_STEPS" -> "vectors"), stores)
    assertEquals(again, 0, resumed.toString)
    assertEquals(resumed("vectors")("vectorsSkipped").num.toInt, written)
    assertEquals(resumed("vectors")("vectorsWritten").num.toInt, 6 - written)
    assertEquals(stores.vectors.records.size, 6)
    assertEquals(stores.embedder.calls, 6)
  }

  test("the deadline stops polling a running load and a rerun resumes the same Neptune job") {
    val f = snapshot()
    val stores = Stores(Vector("LOAD_IN_PROGRESS"))
    val clock = Clock()
    val bounded = env(f, "LOAD_DEADLINE_MS" -> "60000", "LOAD_NEPTUNE_POLL_MS" -> "15000")
    val (code, result) = run(bounded, stores, clock)
    assertEquals(code, 1)
    assertEquals(result("failure")("step").str, "graph")
    assertEquals(result("failure")("operation").str, "load-deadline")
    assertEquals(result("graph")("neptuneStatus").str, "LOAD_IN_PROGRESS")
    assertEquals(result("graph")("loadId").str, "fixture-load-1")
    assertEquals(result("vectors")("documentsRendered"), ujson.Null)
    assert(clock.millis - 1000L <= 60000L)
    assertEquals(stores.embedder.calls, 0)
    stores.neptune.finishAll()
    val (again, resumed) = run(bounded, stores)
    assertEquals(again, 0, resumed.toString)
    assertEquals(resumed("graph")("loadId").str, "fixture-load-1")
    assertEquals(resumed("graph")("attempt").num.toInt, 1)
    assertEquals(stores.neptune.started.size, 1)
  }

  test("a failed Neptune load exits nonzero, and the rerun starts one bounded new attempt") {
    val f = snapshot()
    val stores = Stores(Vector("LOAD_IN_PROGRESS", "LOAD_FAILED"))
    val (code, result) = run(env(f), stores)
    assertEquals(code, 1)
    assertEquals(result("status").str, "failed")
    assertEquals(result("graph")("neptuneStatus").str, "LOAD_FAILED")
    assertEquals(result("failure")("operation").str, "neptune-load")
    assertEquals(result("vectors")("vectorsWritten"), ujson.Null)
    assertEquals(stores.embedder.calls, 0)
    stores.neptune.script = Vector("LOAD_COMPLETED")
    val (again, resumed) = run(env(f), stores)
    assertEquals(again, 0, resumed.toString)
    assertEquals(resumed("graph")("attempt").num.toInt, 2)
    assertEquals(stores.neptune.started.size, 2)
    val failing = Stores(Vector("LOAD_FAILED"))
    val codes = (1 to 4).map(_ => run(env(f), failing)._1)
    assertEquals(codes, Vector(1, 1, 1, 1))
    assertEquals(failing.neptune.started.size, SnapshotLoad.maxGraphAttempts)
  }

  test("configuration failures print a failed LOAD-RESULT naming the setting, never its value") {
    val f = snapshot()
    val secretLike = "arn:aws:iam::123456789012:user/not-a-role-SECRETVALUE"
    val (code, result) = run(env(f, "NEPTUNE_LOAD_ROLE_ARN" -> secretLike), Stores())
    assertEquals(code, 1)
    assertEquals(keys(result), topLevel)
    assertEquals(result("failure")("step").str, "configuration")
    assertEquals(
      result("failure")("detail").str,
      "missing or invalid setting NEPTUNE_LOAD_ROLE_ARN"
    )
    assert(!result.toString.contains("SECRETVALUE"))
    assertEquals(result("graphRunId"), ujson.Null)
    val (missing, absent) = run(env(f).removed("SCHOLARCHAIN_SERVICE_ENTITY_RUN_ID"), Stores())
    assertEquals(missing, 1)
    assertEquals(absent("failure")("detail").str, "missing or invalid setting ENTITY_RUN_ID")
    val local = run(env(f, "PROFILE" -> "local-fixture"), Stores())
    assertEquals(local._2("failure")("detail").str, "missing or invalid setting PROFILE")
    val failingPorts =
      SnapshotLoad.execute(env(f), _ => throw IllegalStateException("x"), () => 0L, _ => ())
    assertEquals(failingPorts._1, 1)
    assert(failingPorts._2.contains("\"operation\":\"load-clients\""))
  }

  test("a snapshot whose entity run does not match the Spark manifest is refused before writes") {
    val f = snapshot()
    val other = "run:v1:" + "e" * 64
    val stores = Stores()
    val (code, result) = run(env(f, "ENTITY_RUN_ID" -> other), stores)
    assertEquals(code, 1)
    assertEquals(result("failure")("step").str, "snapshot")
    assert(stores.objects.records.isEmpty && stores.operational.records.isEmpty)
  }

  test("only the exact load command selects the loader; the three service roles are unchanged") {
    assertEquals(Role.values.map(_.wire).toVector, Vector("query", "jobs", "read"))
    assert(SnapshotLoad.selected(Array("load")))
    assert(!SnapshotLoad.selected(Array("load", "extra")))
    assert(!SnapshotLoad.selected(Array("LOAD")))
    Role.values.foreach(role => assert(!SnapshotLoad.selected(Array(role.wire))))
    assert(!Role.values.exists(_.wire == SnapshotLoad.command))
  }

  test("the dataset byte bound accepts exactly the limit and refuses one byte more") {
    val dir = Files.createTempDirectory("scholarchain-loader-bound-")
    val first = Files.writeString(dir.resolve("part-00000.jsonl"), "abcd", UTF_8)
    val second = Files.writeString(dir.resolve("part-00001.jsonl"), "efg", UTF_8)
    val both = Vector(first, second)
    assertEquals(SnapshotLoad.readDataset(both, 7L), Right("abcd\nefg"))
    assertEquals(SnapshotLoad.readDataset(Vector(first), 4L), Right("abcd"))
    val refused = SnapshotLoad.readDataset(both, 6L)
    assertEquals(refused.left.map(_.detail), Left(SnapshotLoad.datasetBoundDetail(6L)))
    assertEquals(refused.left.map(_.operation), Left("load-input"))
    assert(SnapshotLoad.readDataset(Vector(first), 3L).isLeft)
    assert(SnapshotLoad.readDataset(Vector(dir.resolve("part-missing.jsonl")), 7L).isLeft)
    assertEquals(SnapshotLoad.maxDatasetBytes, 128L * 1024 * 1024)
    assertEquals(
      SnapshotLoad.datasetBoundDetail(SnapshotLoad.maxDatasetBytes),
      "JSONL dataset exceeds the 134217728-byte bound"
    )
  }

  test("the vector cap accepts 15,000 and refuses 15,001; defaults stay bounded at 10,000") {
    val f = snapshot()
    def settings(extra: (String, String)*) = LoadSettings.from(env(f, extra*))
    val defaults = settings()
    assertEquals(defaults.maxVectors, 10000)
    assertEquals(defaults.maxEmbeddingInvocations, 11000)
    val top = settings("LOAD_MAX_VECTORS" -> "15000")
    assertEquals(top.maxVectors, LoadSettings.absoluteMaxVectors)
    assertEquals(top.maxVectors, 15000)
    assertEquals(top.maxEmbeddingInvocations, 16500)
    assertEquals(
      settings("LOAD_MAX_EMBEDDING_INVOCATIONS" -> "16500").maxEmbeddingInvocations,
      16500
    )
    def refused(name: String, value: String): Unit =
      val problem = intercept[LoadSettings.Problem](settings(name -> value))
      assertEquals(problem.setting, name)
    refused("LOAD_MAX_VECTORS", "15001")
    refused("LOAD_MAX_VECTORS", "0")
    refused("LOAD_MAX_EMBEDDING_INVOCATIONS", "16501")
  }

  test("the loader's semantic store lists the exact key first, so a missing object is absent") {
    val calls = mutable.ArrayBuffer.empty[String]
    val client = java.lang.reflect.Proxy
      .newProxyInstance(
        getClass.getClassLoader,
        Array(classOf[software.amazon.awssdk.services.s3.S3Client]),
        (_, method, args) =>
          calls += method.getName
          method.getName match
            case "listObjectsV2" =>
              val request =
                args(0).asInstanceOf[software.amazon.awssdk.services.s3.model.ListObjectsV2Request]
              assertEquals(request.maxKeys().intValue, 1)
              software.amazon.awssdk.services.s3.model.ListObjectsV2Response.builder().build()
            case "close" => null
            case other =>
              throw software.amazon.awssdk.services.s3.model.S3Exception
                .builder()
                .statusCode(403)
                .message(other)
                .build()
      )
      .asInstanceOf[software.amazon.awssdk.services.s3.S3Client]
    val key = ObjectKey
      .versioned(ObjectZone.SemanticContext, "run:v1:" + "a" * 64, "embedding-vectors", "x.json")
      .toOption
      .get
    // A missing checkpoint reads as absent even though GetObject would answer 403 here.
    assertEquals(SnapshotLoad.semanticStore(client, "fixture-lake").get(key, 1024), Right(None))
    assertEquals(calls.toVector, Vector("listObjectsV2"))
  }
