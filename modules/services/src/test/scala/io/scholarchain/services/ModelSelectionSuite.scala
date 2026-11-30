package io.scholarchain.services

import io.scholarchain.rag.*
import io.scholarchain.storage.*
import software.amazon.awssdk.auth.credentials.AnonymousCredentialsProvider
import software.amazon.awssdk.regions.Region
import software.amazon.awssdk.services.bedrockruntime.BedrockRuntimeClient

import java.net.{InetSocketAddress, URI}
import java.net.http.{HttpClient, HttpRequest, HttpResponse}
import java.nio.file.Files
import java.time.Duration
import java.util.HexFormat
import scala.collection.mutable
import scala.util.Using

/** Offline only: fake model-proxy invokers, no network call, no paid function invoked. */
final class ModelSelectionSuite extends munit.FunSuite:
  private val embedArn =
    "arn:aws:lambda:us-east-1:123456789012:function:scholarchain-course-model-embed"
  private val synthArn =
    "arn:aws:lambda:us-east-1:123456789012:function:scholarchain-course-model-synthesize"
  private val titan = Map(
    "EMBEDDING_MODEL" -> "amazon.titan-embed-text-v2:0",
    "EMBEDDING_REVISION" -> "fixture-v1",
    "EMBEDDING_DIMENSION" -> "256"
  )
  private val voyage = Map(
    "EMBEDDING_PROVIDER" -> "voyage-lambda",
    "EMBEDDING_FUNCTION_ARN" -> embedArn,
    "EMBEDDING_MODEL" -> "voyage-4-lite",
    "EMBEDDING_REVISION" -> "voyage-4-lite-256-v1",
    "EMBEDDING_DIMENSION" -> "256"
  )
  private val anthropic = Map(
    "SYNTHESIS_PROVIDER" -> "anthropic-lambda",
    "SYNTHESIS_FUNCTION_ARN" -> synthArn,
    "SYNTHESIS_MODEL" -> "claude-haiku-5-5"
  )

  private def config(entries: Map[String, String]): ServiceMain.Configuration =
    ServiceMain.Configuration(entries.map((k, v) => "SCHOLARCHAIN_SERVICE_" + k -> v))

  /** Records every invocation; answers embed requests with valid contract-v1 vectors. */
  private final class FakeInvoker extends ModelFunctionInvoker:
    val calls: mutable.ArrayBuffer[(String, ujson.Value)] = mutable.ArrayBuffer.empty
    def invoke(functionArn: String, payloadJson: String): StorageResult[InvocationResult] =
      val request = ujson.read(payloadJson)
      calls += functionArn -> request
      val count = request("texts").arr.size
      val row = ujson.Arr.from(Vector.fill(256)(ujson.Num(0.5)))
      Right(
        InvocationResult(
          ujson.write(
            ujson.Obj(
              "version" -> 1,
              "model" -> "voyage-4-lite",
              "dimension" -> 256,
              "embeddings" -> ujson.Arr.from(Vector.fill(count)(row)),
              "usage" -> ujson.Obj("totalTokens" -> 3)
            )
          ),
          None
        )
      )

  private def offlineBedrock(): BedrockRuntimeClient =
    BedrockRuntimeClient
      .builder()
      .region(Region.US_EAST_1)
      .credentialsProvider(AnonymousCredentialsProvider.create())
      .build()

  private def noBedrock(): BedrockRuntimeClient = fail("no Bedrock client may be built")
  private def noInvoker(): ModelFunctionInvoker = fail("no Lambda invoker may be built")

  test("unset or blank providers select Bedrock with the unchanged Titan and synthesis settings") {
    val entries = titan + ("SYNTHESIS_MODEL" -> "fixture.synthesis-model")
    Vector(entries, entries + ("EMBEDDING_PROVIDER" -> " ") + ("SYNTHESIS_PROVIDER" -> " "))
      .foreach { env =>
        val models = RuntimeModels.from(config(env), semantic = true)
        assertEquals(
          models,
          RuntimeModels(
            Some(
              EmbeddingSetting.Titan(
                TitanEmbeddingConfig("amazon.titan-embed-text-v2:0", "fixture-v1", 256)
              )
            ),
            SynthesisSetting.Bedrock("fixture.synthesis-model")
          )
        )
        assert(models.needsBedrock && !models.needsLambda)
        val clients = mutable.ArrayBuffer.empty[BedrockRuntimeClient]
        def bedrock(): BedrockRuntimeClient =
          val client = offlineBedrock()
          clients += client
          client
        val (embedder, synthesizer) = RuntimeModels.build(models, bedrock, noInvoker)
        try
          assertEquals(clients.size, 1)
          assert(embedder.exists(_.isInstanceOf[TitanV2Embedder]))
          assertEquals(
            embedder.map(_.model),
            Some(TitanEmbeddingConfig("amazon.titan-embed-text-v2:0", "fixture-v1", 256).model)
          )
          assert(synthesizer.isInstanceOf[BedrockCollaborationSynthesizer])
          assertEquals(synthesizer.modelId, "fixture.synthesis-model")
        finally clients.foreach(_.close())
      }
    // Without VECTOR_BUCKET no embedding setting is read, exactly as before.
    val plain = RuntimeModels.from(config(Map("SYNTHESIS_MODEL" -> "m")), semantic = false)
    assertEquals(plain, RuntimeModels(None, SynthesisSetting.Bedrock("m")))
  }

  test("voyage-lambda and anthropic-lambda build one invoker and no Bedrock client") {
    val models = RuntimeModels.from(config(voyage ++ anthropic), semantic = true)
    assertEquals(
      models,
      RuntimeModels(
        Some(EmbeddingSetting.Voyage(embedArn, VoyageEmbeddingConfig())),
        SynthesisSetting.Anthropic(synthArn, "claude-haiku-5-5")
      )
    )
    assert(!models.needsBedrock && models.needsLambda)
    val invoker = FakeInvoker()
    var invokers = 0
    def lambda(): ModelFunctionInvoker =
      invokers += 1
      invoker
    val (embedder, synthesizer) = RuntimeModels.build(models, noBedrock, lambda)
    assertEquals(invokers, 1)
    assertEquals(embedder.map(_.model), Some(EmbeddingModelSpec("voyage-4-lite-256-v1", 256)))
    assert(synthesizer.isInstanceOf[AnthropicLambdaSynthesizer])
    assertEquals(synthesizer.modelId, "claude-haiku-5-5")
    assert(invoker.calls.isEmpty, "building must not invoke a function")
    // The runtime embedder sends queries to the exact embed ARN.
    assert(embedder.get.embed(Vector("who collaborates with Ada?")).isRight)
    assertEquals(invoker.calls.map(_._1).toVector, Vector(embedArn))
    assertEquals(invoker.calls.head._2("inputType").str, "query")
  }

  test("each provider can be selected alone; Lambda synthesis without vectors needs no embed ARN") {
    val mixed = RuntimeModels.from(
      config(voyage + ("SYNTHESIS_MODEL" -> "fixture.synthesis-model")),
      semantic = true
    )
    assertEquals(mixed.synthesis, SynthesisSetting.Bedrock("fixture.synthesis-model"))
    assert(mixed.needsBedrock && mixed.needsLambda)
    val other = RuntimeModels.from(config(titan ++ anthropic), semantic = true)
    assert(other.embedding.exists(_.isInstanceOf[EmbeddingSetting.Titan]))
    assert(other.needsBedrock && other.needsLambda)
    val synthesisOnly = RuntimeModels.from(config(anthropic), semantic = false)
    assertEquals(
      synthesisOnly,
      RuntimeModels(None, SynthesisSetting.Anthropic(synthArn, "claude-haiku-5-5"))
    )
    assert(!synthesisOnly.needsBedrock)
    val (embedder, _) = RuntimeModels.build(synthesisOnly, noBedrock, () => FakeInvoker())
    assertEquals(embedder, None)
  }

  private def refused(entries: Map[String, String], setting: String, semantic: Boolean = true) =
    val problem = intercept[ModelSettings.Problem](RuntimeModels.from(config(entries), semantic))
    assertEquals(problem.setting, setting)
    assert(!Option(problem.getMessage).exists(_.contains("arn:")), "the value is never reported")

  test("an unknown provider is refused, even when no embedder would be built") {
    refused(titan ++ anthropic + ("EMBEDDING_PROVIDER" -> "openai"), "EMBEDDING_PROVIDER")
    refused(anthropic + ("EMBEDDING_PROVIDER" -> "Bedrock"), "EMBEDDING_PROVIDER", false)
    refused(titan ++ anthropic + ("SYNTHESIS_PROVIDER" -> "anthropic"), "SYNTHESIS_PROVIDER")
    refused(voyage + ("SYNTHESIS_PROVIDER" -> "voyage-lambda"), "SYNTHESIS_PROVIDER")
  }

  test("a missing or invalid function ARN or Voyage contract value is refused by name only") {
    val secretLike = "arn:aws:lambda:us-east-1:123456789012:function:embed:SECRETVALUE"
    refused(voyage ++ anthropic - "EMBEDDING_FUNCTION_ARN", "EMBEDDING_FUNCTION_ARN")
    refused(
      voyage ++ anthropic + ("EMBEDDING_FUNCTION_ARN" -> secretLike),
      "EMBEDDING_FUNCTION_ARN"
    )
    refused(
      voyage ++ anthropic + ("EMBEDDING_FUNCTION_ARN" -> "scholarchain-course-model-embed"),
      "EMBEDDING_FUNCTION_ARN"
    )
    refused(voyage ++ anthropic - "SYNTHESIS_FUNCTION_ARN", "SYNTHESIS_FUNCTION_ARN")
    refused(
      voyage ++ anthropic + ("SYNTHESIS_FUNCTION_ARN" -> (synthArn + ":live")),
      "SYNTHESIS_FUNCTION_ARN"
    )
    refused(anthropic - "SYNTHESIS_MODEL", "SYNTHESIS_MODEL", false)
    refused(anthropic + ("SYNTHESIS_MODEL" -> "bad model"), "SYNTHESIS_MODEL", false)
    refused(voyage ++ anthropic + ("EMBEDDING_MODEL" -> "voyage-3"), "EMBEDDING_MODEL")
    refused(voyage ++ anthropic + ("EMBEDDING_REVISION" -> "fixture-v1"), "EMBEDDING_REVISION")
    refused(voyage ++ anthropic + ("EMBEDDING_DIMENSION" -> "512"), "EMBEDDING_DIMENSION")
    refused(voyage ++ anthropic - "EMBEDDING_DIMENSION", "EMBEDDING_DIMENSION")
    refused(titan - "EMBEDDING_REVISION" + ("SYNTHESIS_MODEL" -> "m"), "EMBEDDING_REVISION")
  }

  private val loaderBase = Map(
    "PROFILE" -> "configured",
    "REGION" -> "us-east-1",
    "GRAPH_RUN_ID" -> ("run:v1:" + "a" * 64),
    "ENTITY_RUN_ID" -> ("run:v1:" + "b" * 64),
    "SPARK_ROOT" -> "/snapshots/graph",
    "ENTITY_ROOT" -> "/snapshots/entity",
    "WINDOW_START" -> "2020",
    "WINDOW_END" -> "2024",
    "LOAD_STEPS" -> "vectors",
    "SEMANTIC_BUCKET" -> "fixture-lake",
    "VECTOR_BUCKET" -> "fixture-vectors"
  ) ++ OperationalTable.values.map(t => "TABLE_" + t.configName -> s"fixture-${t.configName}")

  private def loaderEnv(entries: Map[String, String]): Map[String, String] =
    (loaderBase ++ entries).map((k, v) => "SCHOLARCHAIN_SERVICE_" + k -> v)

  test("the loader embeds documents through Voyage and never reads the synthesis settings") {
    // A broken synthesis provider and no synthesis ARN: the loader ignores both.
    val settings =
      LoadSettings.from(loaderEnv(voyage + ("SYNTHESIS_PROVIDER" -> "not-a-provider")))
    assertEquals(
      settings.embedding,
      Some(EmbeddingSetting.Voyage(embedArn, VoyageEmbeddingConfig()))
    )
    val invoker = FakeInvoker()
    val embedder = SnapshotLoad.loaderEmbedder(settings.embedding.get, noBedrock, () => invoker)
    assertEquals(embedder.model, EmbeddingModelSpec("voyage-4-lite-256-v1", 256))
    assert(embedder.embed(Vector("corpus document one", "corpus document two")).isRight)
    assertEquals(invoker.calls.size, 1)
    assertEquals(invoker.calls.head._1, embedArn)
    assertEquals(invoker.calls.head._2("inputType").str, "document")
    assert(!invoker.calls.exists(_._1 == synthArn))
  }

  test("the loader keeps Titan by default and names a missing or invalid Voyage setting") {
    val defaults = LoadSettings.from(loaderEnv(titan))
    assertEquals(
      defaults.embedding,
      Some(
        EmbeddingSetting.Titan(
          TitanEmbeddingConfig("amazon.titan-embed-text-v2:0", "fixture-v1", 256)
        )
      )
    )
    def problem(entries: Map[String, String]): String =
      intercept[LoadSettings.Problem](LoadSettings.from(loaderEnv(entries))).setting
    assertEquals(problem(voyage - "EMBEDDING_FUNCTION_ARN"), "EMBEDDING_FUNCTION_ARN")
    assertEquals(problem(voyage + ("EMBEDDING_FUNCTION_ARN" -> "x")), "EMBEDDING_FUNCTION_ARN")
    assertEquals(problem(voyage + ("EMBEDDING_PROVIDER" -> "titan")), "EMBEDDING_PROVIDER")
    assertEquals(problem(titan - "EMBEDDING_DIMENSION"), "EMBEDDING_DIMENSION")
    // The vectors step alone reads the embedding settings.
    val graphOnly = LoadSettings.from(
      loaderEnv(
        Map(
          "LOAD_STEPS" -> "graph",
          "EMBEDDING_PROVIDER" -> "voyage-lambda",
          "GRAPH_BUCKET" -> "fixture-lake",
          "NEPTUNE_ENDPOINT" -> "https://neptune.fixture.invalid:8182",
          "NEPTUNE_LOAD_ROLE_ARN" -> "arn:aws:iam::123456789012:role/fixture-neptune-import"
        )
      )
    )
    assertEquals(graphOnly.embedding, None)
  }

  test("health, readiness and metrics never invoke the model functions") {
    val invoker = FakeInvoker()
    val root = Files.createTempDirectory("scholarchain-model-selection-")
    val state = FileStateStore(root)
    val operational = OperationalLoader(FileOperationalStore(state))
    val synthesizer = ModelProviders.anthropicSynthesizer(invoker, synthArn, "claude-haiku-5-5")
    val vectors = new VectorRead:
      def query(config: VectorIndexConfig, search: VectorSearch): StorageResult[Vector[VectorHit]] =
        fail("no vector query expected")
    val objects = new ObjectStore:
      def put(
          key: ObjectKey,
          payload: Array[Byte],
          source: ObjectSource,
          contentType: String
      ): StorageResult[WriteOutcome] = fail("no write expected")
      def get(key: ObjectKey, maxBytes: Int): StorageResult[Option[Array[Byte]]] =
        fail("no read expected")
    val embedder = ModelProviders.voyageEmbedder(invoker, embedArn, EmbeddingInputType.Query)
    val semantic = SemanticRetrieval(vectors, objects, embedder)
    val workflow = CollaborationWorkflow(
      FixtureRuntime.snapshot,
      FixtureRuntime.graph,
      Some(semantic),
      synthesizer,
      operational
    )
    val token = "fixture-" + "t" * 40
    val auth = Authorizer(
      Vector(
        TokenDigest(
          HexFormat.of().parseHex(Identifiers.hash(token)),
          Principal("fixture", Access.values.toSet)
        )
      )
    )
    val client = HttpClient.newBuilder().connectTimeout(Duration.ofSeconds(2)).build()
    Role.values.foreach { role =>
      Using.resource(
        RunningRole(
          role,
          InetSocketAddress("127.0.0.1", 0),
          state,
          operational,
          FixtureRuntime.graph,
          workflow.run,
          auth,
          CursorSigner(Array.fill[Byte](32)(1))
        )
      ) { service =>
        Vector("/healthz" -> None, "/readyz" -> None, "/metrics" -> Some(token)).foreach {
          (route, bearer) =>
            val builder = HttpRequest
              .newBuilder(URI.create(s"http://127.0.0.1:${service.port}$route"))
              .timeout(Duration.ofSeconds(4))
            bearer.foreach(b => builder.header("Authorization", "Bearer " + b))
            val response = client.send(builder.build(), HttpResponse.BodyHandlers.ofString())
            assertEquals(response.statusCode(), 200, s"$role $route")
        }
      }
    }
    assert(invoker.calls.isEmpty)
  }
