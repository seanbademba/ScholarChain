package io.scholarchain.rag

import io.scholarchain.core.*
import io.scholarchain.storage.*

import java.lang.reflect.{InvocationHandler, InvocationTargetException, Method, Proxy}
import java.nio.charset.StandardCharsets.UTF_8
import scala.collection.mutable
import software.amazon.awssdk.auth.credentials.AnonymousCredentialsProvider
import software.amazon.awssdk.core.SdkBytes
import software.amazon.awssdk.regions.Region
import software.amazon.awssdk.services.lambda.LambdaClient
import software.amazon.awssdk.services.lambda.model.{
  InvocationType,
  InvokeRequest,
  InvokeResponse,
  TooManyRequestsException
}

/** Offline tests for model proxy contract v1. Every invocation goes to an in-memory fake. */
final class ModelProxySuite extends munit.FunSuite:
  import ModelProxyFixtures.*

  // ---- Embedding ----

  test("embed request has the exact contract shape and defaults to document input") {
    val fake = FakeInvoker(_ => Right(InvocationResult(embedOk(2, 7), None)))
    val embedder = voyage(fake)
    assertEquals(embedder.inputType, EmbeddingInputType.Document)
    success(embedder.embed(Vector("alpha", "beta")))
    val body = ujson.read(fake.calls.head._2).obj
    assertEquals(fake.calls.head._1, embedArn)
    assertEquals(
      body.keySet.toSet,
      Set("version", "model", "inputType", "outputDimension", "texts")
    )
    assertEquals(body("version").num, 1.0)
    assertEquals(body("model").str, "voyage-4-lite")
    assertEquals(body("inputType").str, "document")
    assertEquals(body("outputDimension").num, 256.0)
    assertEquals(body("texts").arr.map(_.str).toVector, Vector("alpha", "beta"))
  }

  test("embed success returns vectors in order and maps totalTokens to reportedInputTokens") {
    val fake = FakeInvoker(_ => Right(InvocationResult(embedOk(3, 11), None)))
    val embedder = voyage(fake)
    assertEquals(embedder.model, EmbeddingModelSpec("voyage-4-lite-256-v1", 256))
    val result = success(embedder.embedMeasured(Vector("a", "b", "c")))
    assertEquals(result.values.size, 3)
    assertEquals(result.values.map(_.size), Vector(256, 256, 256))
    assertEquals(result.values.map(_.head), Vector(1f, 2f, 3f))
    assertEquals(result.reportedInputTokens, Some(11L))
  }

  test("every error code maps to its kind and retries at most once when retryable") {
    val cases = Vector(
      ("invalid_request", false, FailureKind.Invalid, 1),
      ("config", false, FailureKind.Rejected, 1),
      ("upstream_rejected", false, FailureKind.Rejected, 1),
      ("refusal", false, FailureKind.Rejected, 1),
      ("bad_upstream_response", false, FailureKind.Rejected, 1),
      ("rate_limited", true, FailureKind.Rejected, 2),
      ("upstream_unavailable", true, FailureKind.Rejected, 2),
      ("timeout", true, FailureKind.Rejected, 2)
    )
    cases.foreach { (code, retryable, kind, calls) =>
      val fake = FakeInvoker(_ => Right(InvocationResult(errorBody(code, retryable), None)))
      val pauses = mutable.ArrayBuffer.empty[Long]
      val embedder = voyage(fake, pause = d => pauses += d.toMillis)
      val failure = embedder.embed(Vector("x")).swap.toOption.get
      assertEquals(failure.kind, kind, code)
      assertEquals(fake.calls.size, calls, code)
      assertEquals(pauses.size, calls - 1, code)
      assert(failure.detail.contains(code), code)
      assert(!failure.detail.contains(vendorText), code)
    }
  }

  test("a retryable error followed by success succeeds after exactly one retry") {
    val replies = mutable.Queue(errorBody("rate_limited", true), embedOk(1, 4))
    val fake = FakeInvoker(_ => Right(InvocationResult(replies.dequeue(), None)))
    val result = success(voyage(fake).embedMeasured(Vector("x")))
    assertEquals(fake.calls.size, 2)
    assertEquals(result.reportedInputTokens, Some(4L))
  }

  test("retry is refused when the proxy flag and the contract table disagree, or code unknown") {
    val notFlagged = FakeInvoker(_ => Right(InvocationResult(errorBody("timeout", false), None)))
    assertEquals(kindOf(voyage(notFlagged).embed(Vector("x"))), Some(FailureKind.Rejected))
    assertEquals(notFlagged.calls.size, 1)
    val wrongFlag =
      FakeInvoker(_ => Right(InvocationResult(errorBody("upstream_rejected", true), None)))
    assertEquals(kindOf(voyage(wrongFlag).embed(Vector("x"))), Some(FailureKind.Rejected))
    assertEquals(wrongFlag.calls.size, 1)
    val unknown = FakeInvoker(_ => Right(InvocationResult(errorBody("mystery", true), None)))
    val failure = voyage(unknown).embed(Vector("x")).swap.toOption.get
    assertEquals(failure.kind, FailureKind.Rejected)
    assert(failure.detail.contains("unknown") && !failure.detail.contains("mystery"))
    assertEquals(unknown.calls.size, 1)
  }

  test("a transient invoker failure (Lambda throttling) is retried once") {
    val fake = FakeInvoker(_ =>
      Left(StorageFailure(FailureKind.Transient, "model-proxy", "temporary invocation failure"))
    )
    assertEquals(kindOf(voyage(fake).embed(Vector("x"))), Some(FailureKind.Rejected))
    assertEquals(fake.calls.size, 2)
  }

  test("FunctionError is internal and never retried") {
    val fake = FakeInvoker(_ => Right(InvocationResult(embedOk(1, 1), Some("Unhandled"))))
    val failure = voyage(fake).embed(Vector("x")).swap.toOption.get
    assertEquals(failure.kind, FailureKind.Rejected)
    assert(failure.detail.contains("internal"))
    assertEquals(fake.calls.size, 1)
  }

  test("count, dimension, version, model and shape mismatches are rejected without retry") {
    def vectorRow(n: Int) = ujson.Arr.from(Vector.fill(n)(ujson.Num(0.5)))
    def body(
        rows: Vector[ujson.Value],
        dimension: Int = 256,
        version: Int = 1,
        model: String = "voyage-4-lite",
        extra: Option[(String, ujson.Value)] = None
    ) =
      val obj = ujson.Obj(
        "version" -> version,
        "model" -> model,
        "dimension" -> dimension,
        "embeddings" -> ujson.Arr.from(rows),
        "usage" -> ujson.Obj("totalTokens" -> 1)
      )
      extra.foreach((k, v) => obj(k) = v)
      ujson.write(obj)
    val bad = Vector(
      "count" -> body(Vector(vectorRow(256))),
      "row length" -> body(Vector(vectorRow(256), vectorRow(255))),
      "dimension field" -> body(Vector(vectorRow(256), vectorRow(256)), dimension = 512),
      "version" -> body(Vector(vectorRow(256), vectorRow(256)), version = 2),
      "model" -> body(Vector(vectorRow(256), vectorRow(256)), model = "voyage-4"),
      "unknown field" -> body(
        Vector(vectorRow(256), vectorRow(256)),
        extra = Some("debug" -> ujson.Str("x"))
      ),
      "all zero" -> body(Vector(vectorRow(256), ujson.Arr.from(Vector.fill(256)(ujson.Num(0))))),
      "negative tokens" -> body(Vector(vectorRow(256), vectorRow(256))).replace(
        "\"totalTokens\":1",
        "\"totalTokens\":-1"
      ),
      "not json" -> "<html>",
      "array" -> "[]"
    )
    bad.foreach { (name, payload) =>
      val fake = FakeInvoker(_ => Right(InvocationResult(payload, None)))
      assertEquals(kindOf(voyage(fake).embed(Vector("a", "b"))), Some(FailureKind.Rejected), name)
      assertEquals(fake.calls.size, 1, name)
    }
  }

  test("NaN, infinite and float-overflowing coordinates are rejected") {
    val good = embedOk(1, 1)
    val variants = Vector(
      good.replaceFirst("\\[\\[1(\\.0)?", "[[NaN"),
      good.replaceFirst("\\[\\[1(\\.0)?", "[[Infinity"),
      good.replaceFirst("\\[\\[1(\\.0)?", "[[1e39")
    )
    variants.foreach { payload =>
      assertNotEquals(payload, good)
      val fake = FakeInvoker(_ => Right(InvocationResult(payload, None)))
      assertEquals(
        kindOf(voyage(fake).embed(Vector("a"))),
        Some(FailureKind.Rejected),
        payload.take(30)
      )
      assertEquals(fake.calls.size, 1)
    }
  }

  test("chunks at 64 texts per invocation and preserves order") {
    val fake = FakeInvoker(body => Right(InvocationResult(echo(body), None)))
    val texts = Vector.tabulate(100)(i => s"t$i")
    val result = success(voyage(fake).embedMeasured(texts))
    assertEquals(fake.calls.map(c => ujson.read(c._2)("texts").arr.size).toVector, Vector(64, 36))
    assertEquals(result.values.size, 100)
    assertEquals(result.values.map(_.head.toInt), Vector.tabulate(100)(identity))
    assertEquals(result.reportedInputTokens, Some(100L))
    success(voyage(FakeInvoker(b => Right(InvocationResult(echo(b), None)))).embed(texts.take(64)))
  }

  test("chunks within the 512 KiB total bound and enforces the 16 KiB per-text bound") {
    val fake = FakeInvoker(body => Right(InvocationResult(echo(body), None)))
    val big = Vector.tabulate(40)(i => f"$i%05d" + ("é" * ((16 * 1024 - 5) / 2)) + "x")
    assert(big.forall(_.getBytes(UTF_8).length == 16 * 1024))
    assertEquals(success(voyage(fake).embed(big)).size, 40)
    val sizes = fake.calls.map(c => ujson.read(c._2)("texts").arr.map(_.str).toVector).toVector
    assertEquals(sizes.map(_.size), Vector(32, 8))
    assert(sizes.forall(_.map(_.getBytes(UTF_8).length).sum <= 512 * 1024))
    assertEquals(sizes.flatten, big)

    val none = FakeInvoker(_ => fail("must not invoke"))
    val over = "a" * (16 * 1024 + 1)
    Vector(Vector.empty[String], Vector(""), Vector("   "), Vector("ok", over), Vector("\ud800"))
      .foreach { input =>
        assertEquals(kindOf(voyage(none).embed(input)), Some(FailureKind.Invalid))
      }
    assertEquals(none.calls.size, 0)
  }

  test("query input type is sent by forInput, and retrieval always embeds queries as query") {
    val fake = FakeInvoker(body => Right(InvocationResult(echo(body), None)))
    val document = voyage(fake)
    success(document.forInput(EmbeddingInputType.Query).embed(Vector("q")))
    success(document.embed(Vector("d")))
    assertEquals(inputTypes(fake), Vector("query", "document"))
    assertEquals(document.forInput(EmbeddingInputType.Query).model, document.model)

    val retrieval = new SemanticRetrieval(EmptyVectors, NoObjects, document)
    assertEquals(success(retrieval.search(VectorIndex.ResearcherProfile, "scala", 3)), Vector.empty)
    assertEquals(inputTypes(fake).last, "query")
    assertEquals(EmptyVectors.lastModel, Some(EmbeddingModelSpec("voyage-4-lite-256-v1", 256)))
  }

  test("ModelProviders builds typed embedders and parses provider selection with Bedrock default") {
    val fake = FakeInvoker(body => Right(InvocationResult(echo(body), None)))
    val loader = ModelProviders.voyageEmbedder(fake, embedArn, EmbeddingInputType.Document)
    val query = ModelProviders.voyageEmbedder(fake, embedArn, EmbeddingInputType.Query)
    success(loader.embed(Vector("a")))
    success(query.embed(Vector("b")))
    assertEquals(inputTypes(fake), Vector("document", "query"))
    import ModelProviders.*
    assertEquals(embeddingProvider(None), Right(EmbeddingProvider.Bedrock))
    assertEquals(embeddingProvider(Some(" ")), Right(EmbeddingProvider.Bedrock))
    assertEquals(embeddingProvider(Some("voyage-lambda")), Right(EmbeddingProvider.VoyageLambda))
    assert(embeddingProvider(Some("voyage")).isLeft)
    assertEquals(synthesisProvider(None), Right(SynthesisProvider.Bedrock))
    assertEquals(
      synthesisProvider(Some("anthropic-lambda")),
      Right(SynthesisProvider.AnthropicLambda)
    )
    assert(synthesisProvider(Some("anthropic")).isLeft)
  }

  test("Voyage config and ARNs are fixed by the contract") {
    intercept[IllegalArgumentException](VoyageEmbeddingConfig(dimension = 512))
    intercept[IllegalArgumentException](VoyageEmbeddingConfig(revision = "voyage-4-lite-v2"))
    intercept[IllegalArgumentException](VoyageEmbeddingConfig(model = "voyage-4"))
    val fake = FakeInvoker(_ => fail("must not invoke"))
    Vector(
      "scholarchain-course-model-embed",
      embedArn + ":live",
      "arn:aws:lambda:us-east-1:12345678901:function:x",
      "arn:aws:s3:::bucket"
    ).foreach(arn => intercept[IllegalArgumentException](new VoyageLambdaEmbedder(fake, arn)))
  }

  test("plain embedders (Titan path) are used by retrieval unchanged") {
    val plain = new RecordingEmbedder
    val retrieval = new SemanticRetrieval(EmptyVectors, NoObjects, plain)
    success(retrieval.search(VectorIndex.ResearcherProfile, "scala", 1))
    assertEquals(plain.calls.toVector, Vector(Vector("scala")))
  }

  // ---- Synthesis ----

  test("synthesis request has the exact contract shape and success reports tokens") {
    val fake = FakeInvoker(_ => Right(InvocationResult(synthOk("{\"a\":1}", "end_turn"), None)))
    val result = success(anthropic(fake).generate("system prompt", "{\"facts\":[]}", 1024))
    assertEquals(result, SynthesisResult("{\"a\":1}", Some(120), Some(30)))
    val body = ujson.read(fake.calls.head._2).obj
    assertEquals(fake.calls.head._1, synthArn)
    assertEquals(body.keySet.toSet, Set("version", "model", "system", "factsJson", "maxTokens"))
    assertEquals(body("version").num, 1.0)
    assertEquals(body("model").str, "claude-haiku-5-5")
    assertEquals(body("system").str, "system prompt")
    assertEquals(body("factsJson").str, "{\"facts\":[]}")
    assertEquals(body("maxTokens").num, 1024.0)
  }

  test("synthesis keeps the Bedrock pre-checks and never invokes on a bounded-input violation") {
    val fake = FakeInvoker(_ => fail("must not invoke"))
    val synth = anthropic(fake)
    Vector(
      synth.generate("s", "{}", 0),
      synth.generate("s", "{}", 4097),
      synth.generate("", "{}", 10),
      synth.generate("s" * 2049, "{}", 10),
      synth.generate("s", "f" * (26 * 1024 + 1), 10)
    ).foreach(r => assertEquals(kindOf(r), Some(FailureKind.Invalid)))
    assertEquals(fake.calls.size, 0)
  }

  test("refusal and every other proxy error is final, without retry or vendor text") {
    val codes = Vector(
      "invalid_request" -> FailureKind.Invalid,
      "config" -> FailureKind.Rejected,
      "rate_limited" -> FailureKind.Rejected,
      "upstream_unavailable" -> FailureKind.Rejected,
      "timeout" -> FailureKind.Rejected,
      "upstream_rejected" -> FailureKind.Rejected,
      "refusal" -> FailureKind.Rejected,
      "bad_upstream_response" -> FailureKind.Rejected
    )
    codes.foreach { (code, kind) =>
      val retryable = ModelProxyWire.retryableCodes(code)
      val fake = FakeInvoker(_ => Right(InvocationResult(errorBody(code, retryable), None)))
      val failure = anthropic(fake).generate("s", "{}", 10).swap.toOption.get
      assertEquals(failure.kind, kind, code)
      assertEquals(fake.calls.size, 1, code)
      assert(!failure.detail.contains(vendorText), code)
    }
    val refused = FakeInvoker(_ => Right(InvocationResult(errorBody("refusal", false), None)))
    assertEquals(
      anthropic(refused).generate("s", "{}", 10).swap.toOption.map(_.detail),
      Some("model declined the request")
    )
  }

  test("synthesis rejects FunctionError, transport failures, truncation and malformed output") {
    val payloads = Vector(
      "function error" -> Right(InvocationResult(synthOk("{}", "end_turn"), Some("Unhandled"))),
      "transient" -> Left(StorageFailure(FailureKind.Transient, "model-proxy", "temporary")),
      "max_tokens" -> Right(InvocationResult(synthOk("{\"cut", "max_tokens"), None)),
      "refusal stop" -> Right(InvocationResult(synthOk("", "refusal"), None)),
      "wrong model" -> Right(
        InvocationResult(synthOk("{}", "end_turn").replace("claude-haiku-5-5", "other"), None)
      ),
      "oversized" -> Right(InvocationResult(synthOk("x" * (40 * 1024 + 1), "end_turn"), None)),
      "missing usage" -> Right(
        InvocationResult(
          ujson.write(
            ujson.Obj(
              "version" -> 1,
              "model" -> "claude-haiku-5-5",
              "text" -> "{}",
              "stopReason" -> "end_turn"
            )
          ),
          None
        )
      ),
      "not json" -> Right(InvocationResult("oops", None))
    )
    payloads.foreach { (name, reply) =>
      val fake = FakeInvoker(_ => reply)
      assertEquals(
        kindOf(anthropic(fake).generate("s", "{}", 10)),
        Some(FailureKind.Rejected),
        name
      )
      assertEquals(fake.calls.size, 1, name)
    }
  }

  test(
    "AnswerSynthesis does not retry an Anthropic proxy failure, but still retries Bedrock-style transient"
  ) {
    val fake = FakeInvoker(_ => Right(InvocationResult(errorBody("rate_limited", true), None)))
    val proxied = AnswerSynthesis.run(QueryOperation.RankResearchers, Vector.empty, anthropic(fake))
    assertEquals(fake.calls.size, 1)
    assertEquals(proxied.attempts, 1)
    assertEquals(proxied.issue, Some("The approved synthesis model was unavailable."))

    var bedrockCalls = 0
    val transient = new CollaborationSynthesizer:
      val modelId = "fixture"
      def generate(s: String, f: String, m: Int): StorageResult[SynthesisResult] =
        bedrockCalls += 1
        Left(
          StorageFailure(FailureKind.Transient, "bedrock-synthesis", "service invocation failed")
        )
    assertEquals(
      AnswerSynthesis.run(QueryOperation.RankResearchers, Vector.empty, transient).attempts,
      2
    )
    assertEquals(bedrockCalls, 2)
  }

  // ---- Lambda invoker ----

  test("Lambda invoker requires a client with SDK retries disabled") {
    val disabled = realClient(withOverrides = true)
    val default = realClient(withOverrides = false)
    try
      assert(LambdaModelFunctionInvoker.retriesDisabled(disabled))
      assert(!LambdaModelFunctionInvoker.retriesDisabled(default))
      new LambdaModelFunctionInvoker(disabled)
      intercept[IllegalArgumentException](new LambdaModelFunctionInvoker(default))
    finally
      disabled.close()
      default.close()
  }

  test("Lambda client HTTP timeouts outlast a valid proxy run, so slow invokes are not retried") {
    import java.time.Duration
    import software.amazon.awssdk.core.client.config.{ClientOption, SdkClientOption}
    import software.amazon.awssdk.http.{SdkHttpClient, SdkHttpConfigurationOption}
    import software.amazon.awssdk.utils.AttributeMap
    val attempt = LambdaModelFunctionInvoker.clientOverrides.apiCallAttemptTimeout().get()
    assertEquals(LambdaModelFunctionInvoker.httpSocketTimeout, Duration.ofSeconds(65))
    assertEquals(LambdaModelFunctionInvoker.httpConnectionTimeout, Duration.ofSeconds(10))
    // At least the attempt timeout, which is above the 60 s function and 45 s proxy timeouts.
    assert(LambdaModelFunctionInvoker.httpSocketTimeout.compareTo(attempt) >= 0)
    assert(attempt.compareTo(Duration.ofSeconds(60)) > 0)

    // Offline reflection: the resolved options of the HTTP client, through any SDK wrapper.
    def fields(c: Class[?]): Vector[java.lang.reflect.Field] =
      Iterator
        .iterate[Class[?]](c)(_.getSuperclass)
        .takeWhile(_ != null)
        .flatMap(_.getDeclaredFields)
        .toVector
    def resolved(http: AnyRef, depth: Int): Option[AttributeMap] =
      if http == null || depth > 4 then None
      else
        val fs = fields(http.getClass)
        fs.find(_.getName == "resolvedOptions") match
          case Some(f) =>
            f.setAccessible(true)
            Option(f.get(http)).collect { case m: AttributeMap => m }
          case None =>
            fs.iterator
              .filter(f => classOf[SdkHttpClient].isAssignableFrom(f.getType))
              .flatMap { f =>
                f.setAccessible(true)
                resolved(f.get(http), depth + 1)
              }
              .nextOption()
    def assertTimeouts(http: AnyRef): Unit =
      val options = resolved(http, 0).getOrElse(fail(s"no resolved options in ${http.getClass}"))
      assertEquals(options.get(SdkHttpConfigurationOption.READ_TIMEOUT), Duration.ofSeconds(65))
      assertEquals(
        options.get(SdkHttpConfigurationOption.CONNECTION_TIMEOUT),
        Duration.ofSeconds(10)
      )

    val http = LambdaModelFunctionInvoker.httpClientBuilder.build()
    try
      assertEquals(http.clientName(), "Apache5")
      assertTimeouts(http)
    finally http.close()

    // The production client is wired with that HTTP client. Building performs no network call.
    val client = LambdaModelFunctionInvoker.buildClient(Region.US_EAST_1)
    try
      val configField = fields(client.getClass).find(_.getName == "clientConfiguration").get
      configField.setAccessible(true)
      val config = configField.get(client)
      val option = config.getClass.getMethod("option", classOf[ClientOption[?]])
      assertTimeouts(option.invoke(config, SdkClientOption.SYNC_HTTP_CLIENT))
      assert(LambdaModelFunctionInvoker.retriesDisabled(client))
    finally client.close()
  }

  test("Lambda invoker sends RequestResponse to the exact ARN and maps responses and errors") {
    val config = realClient(withOverrides = true)
    try
      val seen = mutable.ArrayBuffer.empty[InvokeRequest]
      val replies = mutable.Queue[() => InvokeResponse](
        () => response("{\"version\":1}", None),
        () => response("{}", Some("Unhandled")),
        () => throw TooManyRequestsException.builder().statusCode(429).build(),
        () => response("{}", None, status = 202)
      )
      val invoker =
        new LambdaModelFunctionInvoker(stubLambda(config, seen, () => replies.dequeue()()))
      assertEquals(
        success(invoker.invoke(embedArn, "{\"a\":1}")),
        InvocationResult("{\"version\":1}", None)
      )
      assertEquals(seen.head.functionName(), embedArn)
      assertEquals(seen.head.invocationType(), InvocationType.REQUEST_RESPONSE)
      assertEquals(seen.head.payload().asUtf8String(), "{\"a\":1}")
      assertEquals(success(invoker.invoke(embedArn, "{}")).functionError, Some("Unhandled"))
      assertEquals(kindOf(invoker.invoke(embedArn, "{}")), Some(FailureKind.Transient))
      assertEquals(kindOf(invoker.invoke(embedArn, "{}")), Some(FailureKind.Rejected))
      assertEquals(seen.size, 4)
      assertEquals(kindOf(invoker.invoke("not-an-arn", "{}")), Some(FailureKind.Invalid))
      assertEquals(kindOf(invoker.invoke(embedArn, "")), Some(FailureKind.Invalid))
      assertEquals(seen.size, 4)
    finally config.close()
  }

private object ModelProxyFixtures:
  val embedArn = "arn:aws:lambda:us-east-1:123456789012:function:scholarchain-course-model-embed"
  val synthArn =
    "arn:aws:lambda:us-east-1:123456789012:function:scholarchain-course-model-synthesize"
  val vendorText = "VENDOR-BODY-must-not-leak"

  final class FakeInvoker(reply: String => StorageResult[InvocationResult])
      extends ModelFunctionInvoker:
    val calls = mutable.ArrayBuffer.empty[(String, String)]
    def invoke(functionArn: String, payloadJson: String): StorageResult[InvocationResult] =
      calls += functionArn -> payloadJson
      reply(payloadJson)

  final class RecordingEmbedder extends BatchEmbedder:
    val calls = mutable.ArrayBuffer.empty[Vector[String]]
    val model = EmbeddingModelSpec("fixture-plain", 2)
    def embed(texts: Vector[String]): StorageResult[Vector[Vector[Float]]] =
      calls += texts
      Right(texts.map(_ => Vector(1f, 0f)))

  object EmptyVectors extends VectorRead:
    var lastModel: Option[EmbeddingModelSpec] = None
    def query(config: VectorIndexConfig, search: VectorSearch): StorageResult[Vector[VectorHit]] =
      lastModel = search.equalsFilters
        .get(VectorFilterField.ModelVersion)
        .map(v => EmbeddingModelSpec(v, config.dimension))
      Right(Vector.empty)

  object NoObjects extends ObjectStore:
    def put(k: ObjectKey, p: Array[Byte], s: ObjectSource, c: String): StorageResult[WriteOutcome] =
      Left(StorageFailure(FailureKind.Rejected, "fixture", "read only"))
    def get(key: ObjectKey, maxBytes: Int): StorageResult[Option[Array[Byte]]] = Right(None)

  def voyage(
      invoker: ModelFunctionInvoker,
      pause: scala.concurrent.duration.FiniteDuration => Unit = _ => ()
  ): VoyageLambdaEmbedder =
    new VoyageLambdaEmbedder(invoker, embedArn, pause = pause)

  def anthropic(invoker: ModelFunctionInvoker): AnthropicLambdaSynthesizer =
    new AnthropicLambdaSynthesizer(invoker, synthArn, "claude-haiku-5-5")

  def row(seed: Int): ujson.Arr =
    ujson.Arr.from(ujson.Num(seed.toDouble) +: Vector.fill(255)(ujson.Num(0.5)))

  def embedOk(count: Int, tokens: Int): String = ujson.write(
    ujson.Obj(
      "version" -> 1,
      "model" -> "voyage-4-lite",
      "dimension" -> 256,
      "embeddings" -> ujson.Arr.from(Vector.tabulate(count)(i => row(i + 1))),
      "usage" -> ujson.Obj("totalTokens" -> tokens)
    )
  )

  /** A valid reply whose first coordinate is each text's global index ("t42" or a 5-digit prefix);
    * one token per text.
    */
  def echo(body: String): String =
    val texts = ujson.read(body)("texts").arr.map(_.str).toVector
    val seeds = texts.map(t => t.stripPrefix("t").takeWhile(_.isDigit).toIntOption.getOrElse(0))
    // Coordinate 0 may be 0; the rest are 0.5, so no vector is all zero.
    ujson.write(
      ujson.Obj(
        "version" -> 1,
        "model" -> "voyage-4-lite",
        "dimension" -> 256,
        "embeddings" -> ujson.Arr.from(seeds.map(row)),
        "usage" -> ujson.Obj("totalTokens" -> texts.size)
      )
    )

  def errorBody(code: String, retryable: Boolean): String = ujson.write(
    ujson.Obj(
      "version" -> 1,
      "error" -> ujson.Obj("code" -> code, "retryable" -> retryable, "message" -> vendorText)
    )
  )

  def synthOk(text: String, stop: String): String = ujson.write(
    ujson.Obj(
      "version" -> 1,
      "model" -> "claude-haiku-5-5",
      "text" -> text,
      "stopReason" -> stop,
      "usage" -> ujson.Obj("inputTokens" -> 120, "outputTokens" -> 30)
    )
  )

  def inputTypes(fake: FakeInvoker): Vector[String] =
    fake.calls.map(c => ujson.read(c._2)("inputType").str).toVector

  def kindOf[A](result: StorageResult[A]): Option[FailureKind] = result.swap.toOption.map(_.kind)

  def success[A](result: StorageResult[A]): A =
    result.fold(error => throw AssertionError(s"unexpected failure: $error"), identity)

  def realClient(withOverrides: Boolean): LambdaClient =
    val builder = LambdaClient
      .builder()
      .region(Region.US_EAST_1)
      .credentialsProvider(AnonymousCredentialsProvider.create())
    (if withOverrides then builder.overrideConfiguration(LambdaModelFunctionInvoker.clientOverrides)
     else builder).build()

  def response(payload: String, functionError: Option[String], status: Int = 200): InvokeResponse =
    val builder =
      InvokeResponse.builder().statusCode(status).payload(SdkBytes.fromUtf8String(payload))
    functionError.fold(builder)(builder.functionError).build()

  /** Delegates `serviceClientConfiguration` to a real, never-invoked client; answers `invoke`. */
  def stubLambda(
      real: LambdaClient,
      seen: mutable.ArrayBuffer[InvokeRequest],
      next: () => InvokeResponse
  ): LambdaClient =
    val handler = new InvocationHandler:
      def invoke(proxy: AnyRef, method: Method, args: Array[AnyRef]): AnyRef =
        method.getName match
          case "serviceClientConfiguration" =>
            try method.invoke(real)
            catch case e: InvocationTargetException => throw e.getCause
          case "invoke" if args != null && args.head.isInstanceOf[InvokeRequest] =>
            seen += args.head.asInstanceOf[InvokeRequest]
            next()
          case other => throw UnsupportedOperationException(other)
    Proxy
      .newProxyInstance(
        classOf[LambdaClient].getClassLoader,
        Array[Class[?]](classOf[LambdaClient]),
        handler
      )
      .asInstanceOf[LambdaClient]
