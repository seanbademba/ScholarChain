package io.scholarchain.services

import io.scholarchain.rag.{CollaborationRequest, CollaborationWorkflow}
import io.scholarchain.storage.{AwsRuntimeGraphRead, OperationalLoader}

import java.lang.reflect.{InvocationHandler, Method, Proxy}
import java.net.{InetSocketAddress, URI}
import java.net.http.{HttpClient, HttpRequest, HttpResponse}
import java.nio.charset.StandardCharsets.UTF_8
import java.nio.file.Files
import java.time.Duration
import java.util.HexFormat
import java.util.concurrent.ConcurrentLinkedQueue
import java.util.logging.{Handler, LogRecord, Logger}
import scala.jdk.CollectionConverters.*
import scala.util.Using
import software.amazon.awssdk.services.neptunedata.NeptunedataClient
import software.amazon.awssdk.services.neptunedata.model.{
  ExecuteOpenCypherQueryRequest,
  NeptunedataException
}

final class Phase11ApiSuite extends munit.FunSuite:
  private val bearer = "phase11-fixture-bearer-" + "x" * 32
  private val idempotency = "phase11-private-fixture-key"
  private val hostileText = "untrusted fixture question sentinel"

  private def role(): RunningRole =
    val root = Files.createTempDirectory("phase11-http-")
    val state = FileStateStore(root)
    val operational = OperationalLoader(FileOperationalStore(state))
    val workflow =
      CollaborationWorkflow(
        FixtureRuntime.snapshot,
        FixtureRuntime.graph,
        None,
        FixtureRuntime.synthesizer,
        operational
      )
    val principal = Principal("phase11-fixture", Access.values.toSet)
    val digest = TokenDigest(HexFormat.of().parseHex(Identifiers.hash(bearer)), principal)
    RunningRole(
      Role.Query,
      InetSocketAddress("127.0.0.1", 0),
      state,
      operational,
      FixtureRuntime.graph,
      workflow.run,
      Authorizer(Vector(digest)),
      CursorSigner(Array.fill[Byte](32)(7))
    )

  private def send(
      service: RunningRole,
      body: Array[Byte],
      credentials: Vector[String]
  ): HttpResponse[String] =
    val request = HttpRequest
      .newBuilder(URI.create(s"http://127.0.0.1:${service.port}/v1/query"))
      .timeout(Duration.ofSeconds(3))
      .header("Content-Type", "application/json")
      .header("Idempotency-Key", idempotency)
      .POST(HttpRequest.BodyPublishers.ofByteArray(body))
    credentials.foreach(token => request.header("Authorization", s"Bearer $token"))
    HttpClient.newHttpClient().send(request.build(), HttpResponse.BodyHandlers.ofString())

  test("cross-module HTTP errors and logs redact credentials, request text and idempotency keys") {
    val captured = ConcurrentLinkedQueue[String]()
    val logger = Logger.getLogger("scholarchain.http")
    val handler = new Handler:
      def publish(record: LogRecord): Unit =
        captured.add(record.getMessage)
        ()
      def flush(): Unit = ()
      def close(): Unit = ()
    logger.addHandler(handler)
    try
      Using.resource(role()) { service =>
        val body = ujson.write(ujson.Obj("question" -> hostileText, "unsupported" -> true))
        val rejected = send(service, body.getBytes(UTF_8), Vector(bearer))
        assert(Set(400, 422)(rejected.statusCode()))
        val utf8Prefix = "{\"question\":\"".getBytes(UTF_8)
        val malformedUtf8 = utf8Prefix ++ Array(0xc3.toByte, 0x28.toByte) ++ "\"}".getBytes(UTF_8)
        val malformed = send(service, malformedUtf8, Vector(bearer))
        assertEquals(malformed.statusCode(), 400)
        val duplicated = send(service, body.getBytes(UTF_8), Vector(bearer, bearer))
        assertEquals(duplicated.statusCode(), 401)
        val responses = Vector(rejected, malformed, duplicated)
        val traces = responses.map { response =>
          val trace = response.headers().firstValue("X-Trace-Id").orElseThrow()
          assertEquals(ujson.read(response.body())("traceId").str, trace)
          assert(!Vector(bearer, idempotency, hostileText).exists(response.body().contains))
          trace
        }.toSet
        assertEquals(traces.size, 3)
        val deadline = System.nanoTime() + Duration.ofSeconds(2).toNanos
        def relevantLogs = captured
          .iterator()
          .asScala
          .map(ujson.read(_))
          .filter(line => traces(line("traceId").str))
          .toVector
        while relevantLogs.size < traces.size && System.nanoTime() < deadline do Thread.sleep(10)
        val records = relevantLogs
        assertEquals(records.map(_("traceId").str).toSet, traces)
        assert(records.forall(_.obj.keySet.toSet == Set("traceId", "requestId", "status")))
        assert(!Vector(bearer, idempotency, hostileText).exists(captured.toString.contains))
      }
    finally logger.removeHandler(handler)
  }

  test("a Neptune 504 during shortest path returns evidence abstention without searching deeper") {
    var calls = 0
    val handler = new InvocationHandler:
      def invoke(proxy: AnyRef, method: Method, arguments: Array[AnyRef]): AnyRef =
        assertEquals(method.getName, "executeOpenCypherQuery")
        val request = arguments(0).asInstanceOf[ExecuteOpenCypherQueryRequest]
        assert(request.overrideConfiguration().get().apiCallTimeout().isPresent)
        calls += 1
        throw NeptunedataException.builder().statusCode(504).build()
    val client = Proxy
      .newProxyInstance(
        classOf[NeptunedataClient].getClassLoader,
        Array(classOf[NeptunedataClient]),
        handler
      )
      .asInstanceOf[NeptunedataClient]
    val state = FileStateStore(Files.createTempDirectory("phase11-timeout-"))
    val workflow = CollaborationWorkflow(
      FixtureRuntime.snapshot,
      AwsRuntimeGraphRead(client, FixtureRuntime.snapshot.runId),
      None,
      FixtureRuntime.synthesizer,
      OperationalLoader(FileOperationalStore(state))
    )
    val result = workflow
      .run(
        CollaborationRequest(
          "fixture-timeout-query",
          "attempt-1",
          """Shortest path between "Ada Fixture" and "Ben Fixture" """,
          "2024-01-01T00:00:00Z"
        )
      )
      .fold(error => fail(error.toString), identity)
    assertEquals(calls, 1)
    assert(result.answer.claims.isEmpty)
    assert(result.answer.uncertainty.exists(_.contains("could not be verified")))
  }
