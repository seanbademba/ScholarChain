package io.scholarchain.services

import io.scholarchain.core.{
  CanonicalResearcher,
  EdgeClass,
  GraphNode,
  GraphWindow,
  NodeClass,
  Provenance,
  ResearcherMetrics
}
import io.scholarchain.rag.*
import io.scholarchain.storage.*

import java.net.{InetSocketAddress, URI}
import java.nio.file.Path
import java.time.Duration
import java.util.{Base64, HexFormat}
import java.util.concurrent.CountDownLatch
import scala.collection.immutable.SortedMap
import scala.util.control.NonFatal
import software.amazon.awssdk.core.client.config.ClientOverrideConfiguration
import software.amazon.awssdk.regions.Region
import software.amazon.awssdk.services.bedrockruntime.BedrockRuntimeClient
import software.amazon.awssdk.services.dynamodb.DynamoDbClient
import software.amazon.awssdk.services.neptunedata.NeptunedataClient
import software.amazon.awssdk.services.s3.S3Client
import software.amazon.awssdk.services.s3vectors.S3VectorsClient

private[services] final class RunningRole(
    role: Role,
    address: InetSocketAddress,
    state: ServiceStateStore,
    operational: OperationalLoader,
    graph: ServiceGraphRead,
    workflow: CollaborationRequest => StorageResult[CollaborationResult],
    auth: Authorizer,
    signer: CursorSigner,
    jobDeadlineMillis: Long = 15000,
    readDeadlineMillis: Long = 2500
) extends AutoCloseable:
  private val counters = Counters()
  private val workload = CallPolicy(jobDeadlineMillis, 4, counters)
  private val commands = CallPolicy(jobDeadlineMillis, 4, counters)
  private val readsPolicy = CallPolicy(readDeadlineMillis, 4, counters)
  private val readyPolicy = CallPolicy(1000, 1, counters)
  private val repository = JobRepository(state, operational)
  private val engine = JobEngine(repository, workflow, workload, jobDeadlineMillis, counters)
  private val reads = ReadService(repository, graph, signer, readsPolicy)
  private val poller = Option.when(role == Role.Jobs)(JobPoller(engine, commands))

  private def readiness(): ApiResult[Unit] =
    if poller.exists(!_.ready) then Left(ApiError.unavailable)
    else readyPolicy.run()(repository.readiness())

  private val http =
    HttpService(
      address,
      Routes(role, auth, engine, commands, reads, () => readiness(), counters),
      counters
    )

  def port: Int = http.port

  def close(): Unit =
    http.close()
    poller.foreach(_.close())
    commands.close()
    workload.close()
    readsPolicy.close()
    readyPolicy.close()

/** The same packaged binary starts one explicitly selected independently deployable process. */
object ServiceMain:
  def main(args: Array[String]): Unit =
    // The one-off loader task is a batch command, not a role: it never opens a listener.
    if SnapshotLoad.selected(args) then sys.exit(SnapshotLoad.main(sys.env))
    try
      require(args.length == 1, "select query, jobs, or read")
      val role = Role.values.find(_.wire == args(0)).getOrElse(throw IllegalArgumentException())
      run(role, Configuration(sys.env))
    catch
      case _: InterruptedException => Thread.currentThread().interrupt()
      case problem: ModelSettings.Problem =>
        // The setting name only, never its value.
        System.err.println(
          "ScholarChain could not start: missing or invalid setting SCHOLARCHAIN_SERVICE_" +
            problem.setting + "."
        )
        sys.exit(1)
      case NonFatal(_) =>
        System.err.println(
          "ScholarChain could not start. Check the documented service configuration."
        )
        sys.exit(1)

  private def run(role: Role, config: Configuration): Unit =
    val profile = config.required("PROFILE")
    require(Set("local-fixture", "configured")(profile))
    val defaultPort = role match
      case Role.Query => 8080
      case Role.Jobs => 8081
      case Role.Read => 8082
    val address = InetSocketAddress(
      config.optional("BIND").getOrElse("127.0.0.1"),
      config.int("PORT", defaultPort, 1, 65535)
    )
    if profile == "local-fixture" then require(address.getAddress.isLoopbackAddress)
    val auth = config.authorizer
    val signer = CursorSigner(Base64.getDecoder.decode(config.required("CURSOR_KEY")))
    val deadline = config.int("JOB_DEADLINE_MS", 15000, 100, 60000)
    val readDeadline = config.int("READ_DEADLINE_MS", 2500, 100, 10000)
    val clients = scala.collection.mutable.ArrayBuffer.empty[AutoCloseable]
    def own[A <: AutoCloseable](client: A): A =
      clients += client
      client
    def closeClients(): Unit = clients.reverseIterator.foreach(client =>
      try client.close()
      catch case NonFatal(_) => ()
    )
    try
      val roleDependencies =
        if profile == "local-fixture" then
          val state = FileStateStore(Path.of(config.required("FIXTURE_STATE_DIRECTORY")))
          val operational = OperationalLoader(FileOperationalStore(state))
          val graph = FixtureRuntime.graph
          val workflow = CollaborationWorkflow(
            FixtureRuntime.snapshot,
            graph,
            None,
            FixtureRuntime.synthesizer,
            operational
          )
          Dependencies(state, operational, graph, workflow.run)
        else
          val region = Region.of(config.required("REGION"))
          val awsLimits = ClientOverrideConfiguration
            .builder()
            .apiCallTimeout(Duration.ofSeconds(3))
            .apiCallAttemptTimeout(Duration.ofSeconds(2))
            .build()
          val dynamo = own(
            DynamoDbClient.builder().region(region).overrideConfiguration(awsLimits).build()
          )
          val state = AwsServiceStateStore(
            dynamo,
            config.required("STATE_TABLE"),
            config.required("DUE_INDEX")
          )
          val operational = OperationalLoader(
            AwsOperationalStore(
              dynamo,
              OperationalTable.values
                .map(table => table -> config.required("TABLE_" + table.configName))
                .toMap
            )
          )
          val endpoint = URI.create(config.required("NEPTUNE_ENDPOINT"))
          require(
            endpoint.getScheme == "https" && endpoint.getHost != null &&
              endpoint.getUserInfo == null && endpoint.getQuery == null && endpoint.getFragment == null
          )
          val neptune = own(
            NeptunedataClient
              .builder()
              .region(region)
              .endpointOverride(endpoint)
              .overrideConfiguration(awsLimits)
              .build()
          )
          val graphRun = config.required("GRAPH_RUN_ID")
          val graph = AwsServiceGraphRead(neptune, graphRun)
          val runWorkflow: CollaborationRequest => StorageResult[CollaborationResult] =
            if role == Role.Read then
              _ =>
                Left(
                  StorageFailure(FailureKind.Invalid, "service-role", "unavailable in read role")
                )
            else
              val models = RuntimeModels.from(config, config.optional("VECTOR_BUCKET").isDefined)
              // Only the selected providers' clients are built (no Bedrock client under Lambda).
              val (embedder, synthesizer) = RuntimeModels.build(
                models,
                () =>
                  own(
                    BedrockRuntimeClient
                      .builder()
                      .region(region)
                      .overrideConfiguration(awsLimits)
                      .build()
                  ),
                () =>
                  new LambdaModelFunctionInvoker(
                    own(LambdaModelFunctionInvoker.buildClient(region))
                  )
              )
              val window = GraphWindow(
                config.required("WINDOW_START").toInt,
                config.required("WINDOW_END").toInt
              )
              val comparison = config
                .optional("COMPARISON_WINDOWS")
                .fold(Vector.empty[GraphWindow])(_.split(",", -1).toVector.map { pair =>
                  val Array(first, last) = pair.split("-", -1): @unchecked
                  GraphWindow(first.toInt, last.toInt)
                })
              val snapshot = RuntimeSnapshotLoader
                .load(
                  Path.of(config.required("SPARK_ROOT")),
                  graphRun,
                  Path.of(config.required("ENTITY_ROOT")),
                  config.required("ENTITY_RUN_ID"),
                  window,
                  comparison
                )
                .fold(_ => throw IllegalArgumentException("invalid runtime snapshot"), identity)
              val semantic = config.optional("VECTOR_BUCKET").map { bucket =>
                val s3 =
                  own(S3Client.builder().region(region).overrideConfiguration(awsLimits).build())
                val vectors = own(
                  S3VectorsClient.builder().region(region).overrideConfiguration(awsLimits).build()
                )
                SemanticRetrieval(
                  AwsVectorRead(vectors, bucket),
                  AwsObjectStore(s3, config.required("SEMANTIC_BUCKET")),
                  embedder.get
                )
              }
              val workflow = CollaborationWorkflow(
                snapshot,
                AwsRuntimeGraphRead(neptune, graphRun),
                semantic,
                synthesizer,
                operational
              )
              workflow.run
          Dependencies(state, operational, graph, runWorkflow)

      val service = RunningRole(
        role,
        address,
        roleDependencies.state,
        roleDependencies.operational,
        roleDependencies.graph,
        roleDependencies.workflow,
        auth,
        signer,
        deadline,
        readDeadline
      )
      val stop = CountDownLatch(1)
      Runtime.getRuntime.addShutdownHook(Thread(() => stop.countDown()))
      try stop.await()
      finally service.close()
    finally closeClients()

  private final case class Dependencies(
      state: ServiceStateStore,
      operational: OperationalLoader,
      graph: ServiceGraphRead,
      workflow: CollaborationRequest => StorageResult[CollaborationResult]
  )

  private[services] final class Configuration(env: Map[String, String]):
    def optional(key: String): Option[String] =
      env.get("SCHOLARCHAIN_SERVICE_" + key).filter(v => v.nonEmpty && v.length <= 16384)
    def required(key: String): String =
      optional(key).getOrElse(throw IllegalArgumentException("missing service setting"))
    def int(key: String, default: Int, min: Int, max: Int): Int =
      val parsed = optional(key).fold(default)(_.toInt)
      require(parsed >= min && parsed <= max)
      parsed
    def authorizer: Authorizer =
      val entries = ujson.read(required("PRINCIPALS")).arr.toVector.map { row =>
        val rights = row("rights").arr.toVector.map(item => Access.valueOf(item.str)).toSet
        require(rights.nonEmpty)
        TokenDigest(
          HexFormat.of().parseHex(row("sha256").str),
          Principal(row("subject").str, rights)
        )
      }
      Authorizer(entries)

/** Deterministic in-process data and model reserved for explicit local fixtures. */
private[services] object FixtureRuntime:
  val ada = "researcher:sc:v1:" + "a" * 64
  val ben = "researcher:sc:v1:" + "b" * 64
  val first = "gedge:v1:" + "a" * 64
  val second = "gedge:v1:" + "b" * 64
  val workId = "work:dblp:fixture-01"
  val runId = "run:v1:" + "a" * 64
  val window = GraphWindow(2023, 2024)
  private def provenance(id: String): Provenance =
    Provenance("fixture-publication", id, "fixture-snapshot", runId, "fixture-v1", 1)
  private val people = Vector(ada -> "Ada Fixture", ben -> "Ben Fixture")
  private def researcher(id: String, name: String): CanonicalResearcher =
    CanonicalResearcher(
      id,
      name,
      mentionCount = 1,
      resolutionPolicyVersion = "fixture-er-v1",
      confidence = 0.95,
      provenance = provenance(id)
    )
  private def metrics(id: String): ResearcherMetrics =
    ResearcherMetrics(
      id,
      1,
      1,
      1,
      1.0,
      1,
      Vector(workId),
      1.0,
      "fixture-component",
      None,
      None,
      None,
      None,
      Some(1),
      window.startYear,
      window.endYear,
      "fixture-metric-v1",
      provenance(id)
    )

  val snapshot: RuntimeSnapshot = RuntimeSnapshot(
    runId,
    window,
    people.map(researcher),
    people.map((id, _) => metrics(id)),
    Vector.empty
  )
  val synthesizer: CollaborationSynthesizer = new CollaborationSynthesizer:
    val modelId = "fixture-model"
    def generate(
        systemPrompt: String,
        factsJson: String,
        maximumTokens: Int
    ): StorageResult[SynthesisResult] =
      val facts = ujson.read(factsJson)("facts")
      Right(SynthesisResult(ujson.write(ujson.Obj("schemaVersion" -> 1, "claims" -> facts))))

  val graph: RuntimeGraphRead & ServiceGraphRead = new RuntimeGraphRead with ServiceGraphRead:
    private def hop(from: String, to: String): RuntimeHop =
      RuntimeHop(first, from, to, 1, 2023, 2023, Vector(workId), window, provenance(first))
    def coauthors(
        researcherId: String,
        selected: GraphWindow,
        limit: Int
    ): StorageResult[Vector[RuntimeHop]] =
      Right(
        people
          .find(_._1 != researcherId)
          .filter(_ => selected == window)
          .map((id, _) => hop(researcherId, id))
          .toVector
          .take(limit)
      )
    def shortestPath(
        from: String,
        to: String,
        selected: GraphWindow,
        maxHops: Int
    ): StorageResult[Option[Vector[RuntimeHop]]] =
      Right(
        Option.when(
          people.map(_._1).contains(from) && people.map(_._1).contains(to) &&
            from != to && selected == window && maxHops >= 1
        )(Vector(hop(from, to)))
      )
    def works(ids: Vector[String]): StorageResult[Vector[RuntimeWork]] =
      Right(ids.filter(_ == workId).map(id => RuntimeWork(id, "Fixture paper", provenance(id))))
    def node(id: String): StorageResult[Option[GraphNode]] =
      Right(
        people
          .find(_._1 == id)
          .map((_, name) =>
            GraphNode(id, NodeClass.Researcher, name, SortedMap.empty, provenance(id))
          )
      )
    def neighbors(
        id: String,
        direction: GraphDirection,
        depth: Int,
        edgeTypes: Vector[EdgeClass],
        limit: Int,
        after: Option[String]
    ): StorageResult[Vector[ServiceGraphNeighbor]] =
      val rows =
        if id == ada then
          Vector(
            ServiceGraphNeighbor(first, ben, EdgeClass.CoauthoredWith, 1),
            ServiceGraphNeighbor(second, workId, EdgeClass.Authored, 1)
          )
        else Vector.empty
      Right(
        rows
          .filter(row => edgeTypes.contains(row.edgeType) && after.forall(_ < row.edgeId))
          .take(limit)
      )
