package io.scholarchain.services

import io.scholarchain.core.Codec
import io.scholarchain.rag.{
  CollaborationRequest,
  CollaborationResult,
  CollaborationWorkflow,
  RuntimeSemantic,
  SemanticContext,
  SemanticHit,
  SemanticReference
}
import io.scholarchain.storage.*
import java.net.{InetSocketAddress, Socket, SocketException, URI}
import java.net.http.{HttpClient, HttpRequest, HttpResponse}
import java.nio.charset.StandardCharsets.UTF_8
import java.nio.file.Files
import java.time.{Clock, Duration, Instant, ZoneOffset}
import java.util.HexFormat
import java.util.concurrent.{CountDownLatch, Executors, TimeUnit}
import scala.util.Using

private object ServiceFixtures:
  val aliceToken = "alice-fixture-" + "a" * 32
  val bobToken = "bob-fixture-" + "b" * 32
  val limitedToken = "limited-fixture-" + "l" * 32
  private val rights = Access.values.toSet
  val alice = Principal("alice", rights)
  val authorizer: Authorizer = Authorizer(
    Vector(
      aliceToken -> alice,
      bobToken -> Principal("bob", rights),
      limitedToken -> Principal("limited", Set(Access.Submit))
    ).map((value, principal) =>
      TokenDigest(HexFormat.of().parseHex(Identifiers.hash(value)), principal)
    )
  )
  val signer: CursorSigner = CursorSigner(Array.fill[Byte](32)(1))
  val HTTPClient: HttpClient = HttpClient.newBuilder().connectTimeout(Duration.ofSeconds(2)).build()
  val question = """Focus on direct collaborators between "Ada Fixture" and "Ben Fixture" """
  def parsed(mode: String = "synchronous"): String =
    ujson.write(ujson.Obj("question" -> question, "mode" -> mode))
  def success[A](result: Either[?, A]): A =
    result.fold(error => throw AssertionError(error.toString), identity)
  def temporary(): java.nio.file.Path = Files.createTempDirectory("scholarchain-service-fixture-")

  def workflow(
      operational: OperationalLoader
  ): CollaborationRequest => StorageResult[CollaborationResult] =
    CollaborationWorkflow(
      FixtureRuntime.snapshot,
      FixtureRuntime.graph,
      None,
      FixtureRuntime.synthesizer,
      operational
    ).run

  def semanticWorkflow(
      operational: OperationalLoader,
      scoreFor: String => Double
  ): CollaborationRequest => StorageResult[CollaborationResult] =
    val semantic = new RuntimeSemantic:
      def search(
          index: VectorIndex,
          question: String,
          limit: Int,
          filters: Map[VectorFilterField, String]
      ): StorageResult[Vector[SemanticHit]] =
        val key = success(
          ObjectKey.versioned(
            ObjectZone.SemanticContext,
            FixtureRuntime.runId,
            "api-fixture.json"
          )
        )
        val metadata = VectorMetadata(
          "api-fixture",
          index.documentType,
          "fixture-publication",
          key,
          "a" * 64,
          "fixture-embedding",
          FixtureRuntime.runId
        )
        val score = scoreFor(question)
        Right(
          Vector(
            SemanticHit(
              Embedding(metadata, Vector.empty).key,
              score,
              metadata,
              SemanticContext(
                1,
                index.documentType,
                "Fixture system paper",
                "Synthetic fixture text.",
                Vector(
                  SemanticReference(
                    "fixture-publication",
                    "fixture-snapshot",
                    FixtureRuntime.workId
                  )
                )
              )
            )
          )
        )
    CollaborationWorkflow(
      FixtureRuntime.snapshot,
      FixtureRuntime.graph,
      Some(semantic),
      FixtureRuntime.synthesizer,
      operational
    ).run

  def start(
      role: Role,
      root: java.nio.file.Path,
      fixture: (OperationalLoader => CollaborationRequest => StorageResult[CollaborationResult]) =
        workflow,
      deadline: Long = 1500
  ): RunningRole =
    val state = FileStateStore(root)
    val operational = OperationalLoader(FileOperationalStore(state))
    RunningRole(
      role,
      InetSocketAddress("127.0.0.1", 0),
      state,
      operational,
      FixtureRuntime.graph,
      fixture(operational),
      authorizer,
      signer,
      deadline
    )

  def request(
      service: RunningRole,
      route: String,
      body: Option[String] = None,
      token: Option[String] = Some(aliceToken),
      key: Option[String] = None
  ): HttpResponse[String] =
    val builder = HttpRequest
      .newBuilder(URI.create(s"http://127.0.0.1:${service.port}$route"))
      .timeout(Duration.ofSeconds(4))
    token.foreach(t => builder.header("Authorization", "Bearer " + t))
    key.foreach(k => builder.header("Idempotency-Key", k))
    body.foreach(json =>
      builder
        .header("Content-Type", "application/json")
        .POST(HttpRequest.BodyPublishers.ofString(json))
    )
    HTTPClient.send(builder.build(), HttpResponse.BodyHandlers.ofString())

  def awaitResult[A](f: => Option[A]): A =
    val expires = System.nanoTime() + TimeUnit.SECONDS.toNanos(5)
    var found = f
    while found.isEmpty && System.nanoTime() < expires do
      Thread.sleep(20L)
      found = f
    found.getOrElse(throw AssertionError("fixture did not reach the expected state"))

final class ServiceSuite extends munit.FunSuite:
  import ServiceFixtures.*

  test(
    "malformed requests, unsupported constraints, authentication and authorization use typed traceable errors"
  ) {
    val root = temporary()
    Using.resources(start(Role.Query, root), start(Role.Read, root)) { (query, read) =>
      val responses = Vector(
        request(query, "/v1/query", Some("{")) -> 400,
        request(
          query,
          "/v1/query",
          Some("""{"question":"Top 2 researchers","retrieval":{"maxPathDepth":200}}""")
        ) -> 422,
        request(query, "/v1/query", Some(parsed()), token = None) -> 401,
        request(read, "/v1/graph/nodes/" + FixtureRuntime.ada, token = Some(limitedToken)) -> 403,
        request(read, "/v1/evidence/evidence:v1:" + "a" * 64) -> 404
      )
      responses.foreach { (response, expected) =>
        assertEquals(response.statusCode(), expected)
        val body = ujson.read(response.body())
        assertEquals(body("traceId").str, response.headers().firstValue("X-Trace-Id").orElseThrow())
        assert(!response.body().contains(aliceToken))
      }
    }
  }

  test("health is independent of readiness and neither returns dependency details") {
    val root = temporary()
    Using.resource(start(Role.Query, root)) { query =>
      assertEquals(request(query, "/readyz", token = None).statusCode(), 200)
      Files.writeString(root.resolve("ready.json"), "internal fixture failure details")
      val ready = request(query, "/readyz", token = None)
      assertEquals(ready.statusCode(), 503)
      assert(!ready.body().contains("fixture failure details"))
      assertEquals(request(query, "/healthz", token = None).statusCode(), 200)
      assertEquals(request(query, "/metrics").statusCode(), 200)
    }
  }

  test("a partial accepted request releases its connection and the listener recovers") {
    Using.resource(start(Role.Query, temporary())) { query =>
      Using.resource(Socket("127.0.0.1", query.port)) { socket =>
        socket.setSoTimeout(5000)
        val partial = "POST /v1/query HTTP/1.1\r\nHost: localhost\r\n" +
          s"Authorization: Bearer $aliceToken\r\nContent-Type: application/json\r\nContent-Length: 64\r\n\r\n{"
        socket.getOutputStream.write(partial.getBytes(UTF_8))
        socket.getOutputStream.flush()
        val closed = try
          val buffer = new Array[Byte](1024)
          var count = socket.getInputStream.read(buffer)
          while count >= 0 do count = socket.getInputStream.read(buffer)
          true
        catch case _: SocketException => true
        assert(closed)
      }
      assertEquals(request(query, "/healthz", token = None).statusCode(), 200)
    }
  }

  test("the synchronous deadline includes slow evidence persistence") {
    val local = FileStateStore(temporary())
    val evidenceWrite = CountDownLatch(1)
    val slow = new ServiceStateStore:
      def get(id: String): StorageResult[Option[ServiceStateRow]] = local.get(id)
      def due(now: Long, limit: Int): StorageResult[Vector[ServiceStateRow]] = local.due(now, limit)
      def compareAndSet(expected: Option[Long], row: ServiceStateRow): StorageResult[Boolean] =
        if row.id.startsWith("e-") then
          evidenceWrite.countDown()
          Thread.sleep(3000L)
        local.compareAndSet(expected, row)
    val operational = OperationalLoader(FileOperationalStore(local))
    Using.resource(
      RunningRole(
        Role.Query,
        InetSocketAddress("127.0.0.1", 0),
        slow,
        operational,
        FixtureRuntime.graph,
        workflow(operational),
        authorizer,
        signer,
        750L
      )
    ) { query =>
      val response = request(query, "/v1/query", Some(parsed()))
      assertEquals(evidenceWrite.getCount, 0L)
      assertEquals(response.statusCode(), 504, response.body())
      assertEquals(request(query, "/healthz", token = None).statusCode(), 200)
    }
  }

  test(
    "parallel idempotency claims converge, conflicts fail, and records survive reopening the store"
  ) {
    val root = temporary()
    val store = FileStateStore(root)
    val repo = JobRepository(store, OperationalLoader(FileOperationalStore(store)))
    val input = QueryInput(question, asynchronous = true)
    val at = 1000L
    val workers = Executors.newFixedThreadPool(4)
    val start = CountDownLatch(1)
    try
      val attempts = Vector.fill(4)(workers.submit(new java.util.concurrent.Callable[Job]:
        def call(): Job =
          start.await()
          success(repo.submit(alice.id, Some("same"), input, at))))
      start.countDown()
      val saved = attempts.map(_.get(5, TimeUnit.SECONDS))
      assertEquals(saved.map(_.queryId).distinct.size, 1)
      val reopened = FileStateStore(root)
      val after = JobRepository(reopened, OperationalLoader(FileOperationalStore(reopened)))
      assertEquals(success(after.status(alice.id, saved.head.queryId)), saved.head)
      assertEquals(
        after.submit(alice.id, Some("same"), input.copy(question = "different"), at),
        Left(ApiError.conflict)
      )
      assertEquals(after.status("bob", saved.head.queryId), Left(ApiError.missing))
    finally workers.shutdownNow()
  }

  test("expired job lease is recovered and a stale attempt cannot finalize the new revision") {
    val root = temporary()
    val state = FileStateStore(root)
    val operational = OperationalLoader(FileOperationalStore(state))
    val repo = JobRepository(state, operational)
    val job = success(repo.submit(alice.id, Some("recover"), QueryInput(question, true), 1L))
    val opened = success(repo.find(job.queryId))
    assert(success(repo.update(opened, job.copy(stage = JobStage.Running, attempt = 1), Some(10L))))
    val stale = success(repo.find(job.queryId))
    val counters = Counters()
    Using.resource(CallPolicy(1000L, 1, counters)) { policy =>
      val fixed = Clock.fixed(Instant.ofEpochMilli(20L), ZoneOffset.UTC)
      val engine = JobEngine(repo, workflow(operational), policy, 1000L, counters, fixed)
      success(engine.execute(job.queryId))
      val recovered = success(repo.status(alice.id, job.queryId))
      assertEquals(recovered.stage, JobStage.Succeeded)
      assertEquals(recovered.attempt, 2)
      assertEquals(recovered.question, "")
      assert(!success(repo.update(stale, stale.job.copy(stage = JobStage.Failed), None)))
    }
  }

  test(
    "timeouts and downstream failures are bounded and sanitized; read retry and circuit are bounded"
  ) {
    val never: OperationalLoader => CollaborationRequest => StorageResult[CollaborationResult] =
      _ =>
        _ =>
          Thread.sleep(1000L)
          throw IllegalStateException("private upstream data")
    val failure: OperationalLoader => CollaborationRequest => StorageResult[CollaborationResult] =
      _ => _ => Left(StorageFailure(FailureKind.Transient, "upstream", "private upstream data"))
    Using.resources(
      start(Role.Query, temporary(), never, 50L),
      start(Role.Query, temporary(), failure)
    ) { (slow, failing) =>
      assertEquals(request(slow, "/v1/query", Some(parsed())).statusCode(), 504)
      val response = request(failing, "/v1/query", Some(parsed()))
      assertEquals(response.statusCode(), 502)
      assert(!response.body().contains("private upstream data"))
    }
    val count = Counters()
    Using.resource(CallPolicy(500, 1, count)) { policy =>
      (1 to 3).foreach(_ =>
        assertEquals(policy.run(true)(Left(ApiError.downstream)), Left(ApiError.downstream))
      )
      assertEquals(count.retries.sum(), 3L)
      assertEquals(policy.run()(Right(true)), Left(ApiError.unavailable))
    }
  }

  test("graph permits bounded cursor paging and binds cursor to owner and request") {
    Using.resource(start(Role.Read, temporary())) { read =>
      val node = "/v1/graph/nodes/" + FixtureRuntime.ada
      val bounds = "/neighbors?edgeTypes=AUTHORED,COAUTHORED_WITH&limit=1"
      val good = request(read, node)
      assertEquals(good.statusCode(), 200)
      val response = ujson.read(request(read, node + bounds).body())
      val cursor = response("nextCursor").str
      val later = request(read, node + bounds + "&cursor=" + cursor)
      assertEquals(later.statusCode(), 200)
      assertEquals(ujson.read(later.body())("neighbors")(0)("edgeId").str, FixtureRuntime.second)
      assertEquals(request(read, node + "/neighbors?depth=4").statusCode(), 400)
      assertEquals(request(read, node + bounds + "&cursor=" + cursor + "x").statusCode(), 400)
      assertEquals(
        request(read, node + bounds + "&cursor=" + cursor, token = Some(bobToken)).statusCode(),
        400
      )
    }
  }

final class ServicesBoundedIntegrationSuite extends munit.FunSuite:
  import ServiceFixtures.*

  test(
    "independent sync query and read roles serve the Phase 9 answer, exact evidence and scoped explain"
  ) {
    val root = temporary()
    Using.resources(start(Role.Query, root), start(Role.Read, root)) { (query, read) =>
      val response = request(query, "/v1/query", Some(parsed()), key = Some("sync-fixture"))
      assertEquals(response.statusCode(), 200, response.body())
      val body = ujson.read(response.body())
      assert(body("claims").arr.nonEmpty)
      val evidence = body("links")("evidence")(0).str
      val explain = body("links")("explain").str
      val record = request(read, evidence)
      assertEquals(record.statusCode(), 200)
      assert(ujson.read(record.body())("sourceRecordId").str.nonEmpty)
      assertEquals(request(read, evidence, token = Some(bobToken)).statusCode(), 404)
      val audit = request(read, explain)
      assertEquals(audit.statusCode(), 200)
      val explained = ujson.read(audit.body())
      assert(explained("plan").obj.nonEmpty)
      assert(explained("stages").arr.contains(ujson.Str("DIRECT_COLLABORATION")))
      assertEquals(explained("scoreComponents").arr.size, 0)
      assert(!audit.body().contains("Ada Fixture"))
      assertEquals(request(read, explain, token = Some(bobToken)).statusCode(), 404)
      assertEquals(
        request(query, "/v1/query", Some(parsed()), key = Some("sync-fixture")).body(),
        response.body()
      )
    }
  }

  test(
    "one owner's shared semantic evidence exposes each query's actual distance only on explain"
  ) {
    val root = temporary()
    val fixture = (operational: OperationalLoader) =>
      semanticWorkflow(operational, query => if query.contains("distributed") then 0.125 else 0.75)
    Using.resources(start(Role.Query, root, fixture), start(Role.Read, root)) { (query, read) =>
      def search(topic: String): ujson.Value =
        val response = request(
          query,
          "/v1/query",
          Some(
            ujson.write(
              ujson.Obj(
                "question" ->
                  s"Find paper abstracts about $topic systems"
              )
            )
          )
        )
        assertEquals(response.statusCode(), 200, response.body())
        ujson.read(response.body())
      val first = search("distributed")
      val second = search("parallel")
      val evidence = first("links")("evidence")(0).str
      assertEquals(second("links")("evidence")(0).str, evidence)
      assertEquals(ujson.read(request(read, evidence).body())("score"), ujson.Null)
      Vector(first -> 0.125, second -> 0.75).foreach { (reply, distance) =>
        val response = request(read, reply("links")("explain").str)
        assertEquals(response.statusCode(), 200, response.body())
        val explain = ujson.read(response.body())
        assert(explain("stages").arr.contains(ujson.Str("SEMANTIC_RETRIEVAL")))
        assertEquals(explain("scoreComponents")(0)("vectorDistance").num, distance)
      }
    }
  }

  test("explain reads the winning attempt after a prior workflow persisted its scored bundle") {
    val state = FileStateStore(temporary())
    val backend = FileOperationalStore(state)
    val operational = OperationalLoader(backend)
    val repo = JobRepository(state, operational)
    val input = QueryInput("Find paper abstracts about distributed systems", asynchronous = true)
    val job = success(repo.submit(alice.id, Some("retry-scored-bundle"), input, 1L))
    val queued = success(repo.find(job.queryId))
    val first = job.copy(stage = JobStage.Running, attempt = 1)
    assert(success(repo.update(queued, first, Some(10L))))
    val abandoned = success(semanticWorkflow(operational, _ => 0.125)(first.request))
    val legacyKey = TableKey.evidenceBundle(abandoned.evidence.bundleId)
    success(
      operational.put(
        OperationalTable.EvidenceBundle,
        OperationalRecord(legacyKey, Codec.write(abandoned.evidence))
      )
    )

    val counters = Counters()
    Using.resource(CallPolicy(1500L, 1, counters)) { policy =>
      val fixed = Clock.fixed(Instant.ofEpochMilli(20L), ZoneOffset.UTC)
      val engine = JobEngine(
        repo,
        semanticWorkflow(operational, _ => 0.75),
        policy,
        1500L,
        counters,
        fixed
      )
      success(engine.execute(job.queryId))
    }
    val winner = success(repo.status(alice.id, job.queryId))
    assertEquals(winner.stage, JobStage.Succeeded)
    assertEquals(winner.attempt, 2)
    val finished = winner.finished.get
    assertEquals(finished.answer.evidenceBundleId, abandoned.evidence.bundleId)
    assertEquals(finished.evidenceIds, abandoned.evidence.items.map(_.evidenceId))
    val explain = success(repo.explain(alice.id, job.queryId))
    assertEquals(explain("scoreComponents")(0)("vectorDistance").num, 0.75)
    assertEquals(repo.explain("bob", job.queryId), Left(ApiError.missing))

    def withoutAttemptBundle(marker: Option[ujson.Value]): JobRepository =
      val view = new OperationalStore:
        def put(table: OperationalTable, record: OperationalRecord): StorageResult[WriteOutcome] =
          backend.put(table, record)
        def get(table: OperationalTable, key: TableKey): StorageResult[Option[OperationalRecord]] =
          if table == OperationalTable.EvidenceBundle && key != legacyKey then Right(None)
          else if table == OperationalTable.QuerySession then
            backend
              .get(table, key)
              .map(_.map { record =>
                val audit = ujson.read(record.json)
                audit.obj.remove("bundleKeyVersion")
                marker.foreach(value => audit("bundleKeyVersion") = value)
                record.copy(json = ujson.write(audit))
              })
          else backend.get(table, key)
      JobRepository(state, OperationalLoader(view))

    val legacy = success(withoutAttemptBundle(None).explain(alice.id, job.queryId))
    assertEquals(legacy("scoreComponents")(0)("vectorDistance").num, 0.125)
    Vector(ujson.Num(2), ujson.Num(99), ujson.Str("2"), ujson.Null).foreach { marker =>
      assertEquals(
        withoutAttemptBundle(Some(marker)).explain(alice.id, job.queryId),
        Left(ApiError.downstream)
      )
    }
  }

  test(
    "queued async job is claimed by a separately started jobs role and result survives process recreation"
  ) {
    val root = temporary()
    val location = Using.resource(start(Role.Query, root)) { query =>
      val queued =
        request(query, "/v1/query", Some(parsed("asynchronous")), key = Some("async-fixture"))
      assertEquals(queued.statusCode(), 202)
      assertEquals(ujson.read(queued.body())("status").str, "QUEUED")
      queued.headers().firstValue("Location").orElseThrow()
    }
    val completed = Using.resource(start(Role.Jobs, root)) { jobs =>
      val result = awaitResult {
        val response = request(jobs, location + "/result")
        Option.when(response.statusCode() == 200)(response.body())
      }
      assert(ujson.read(result)("claims").arr.nonEmpty)
      assertEquals(ujson.read(request(jobs, location).body())("state").str, "SUCCEEDED")
      assertEquals(request(jobs, location + "/result", token = Some(bobToken)).statusCode(), 404)
      result
    }
    Using.resource(start(Role.Jobs, root)) { jobs =>
      assertEquals(request(jobs, location + "/result").body(), completed)
    }
  }
