package io.scholarchain.rag

import io.scholarchain.storage.*
import software.amazon.awssdk.awscore.exception.AwsServiceException
import software.amazon.awssdk.awscore.retry.AwsRetryStrategy
import software.amazon.awssdk.core.SdkBytes
import software.amazon.awssdk.core.client.config.ClientOverrideConfiguration
import software.amazon.awssdk.core.exception.SdkClientException
import software.amazon.awssdk.http.apache5.Apache5HttpClient
import software.amazon.awssdk.regions.Region
import software.amazon.awssdk.services.lambda.LambdaClient
import software.amazon.awssdk.services.lambda.model.{InvocationType, InvokeRequest}

import java.nio.ByteBuffer
import java.nio.charset.StandardCharsets.UTF_8
import java.time.Duration
import scala.concurrent.duration.*
import scala.util.Try

/** The raw synchronous result of one model-proxy function invocation. `functionError` is Lambda's
  * `FunctionError` field (an unhandled exception in the proxy). Expected proxy failures arrive as a
  * normal payload with an `error` object instead (model proxy contract v1).
  */
final case class InvocationResult(payload: String, functionError: Option[String])

/** Port for invoking one exact, preconfigured model-proxy function synchronously. */
trait ModelFunctionInvoker:
  def invoke(functionArn: String, payloadJson: String): StorageResult[InvocationResult]

object ModelFunctionArn:
  // Exact unqualified function ARNs only (IAM grants invoke on the exact ARN).
  private val pattern = "arn:aws(-[a-z]+)*:lambda:[a-z]{2}(-[a-z]+)+-[0-9]:[0-9]{12}:function:" +
    "[A-Za-z0-9_-]{1,64}"
  def isValid(arn: String): Boolean = arn != null && arn.matches(pattern)

/** Lambda RequestResponse invoker. The client must be built with the SDK's own retries disabled
  * (`LambdaModelFunctionInvoker.clientOverrides`), because the callers own the retry budget.
  */
final class LambdaModelFunctionInvoker(client: LambdaClient) extends ModelFunctionInvoker:
  require(
    LambdaModelFunctionInvoker.retriesDisabled(client),
    "Lambda client retries must be disabled (use LambdaModelFunctionInvoker.clientOverrides)"
  )

  def invoke(functionArn: String, payloadJson: String): StorageResult[InvocationResult] =
    if !ModelFunctionArn.isValid(functionArn) || payloadJson == null || payloadJson.isEmpty ||
      !UTF_8.newEncoder().canEncode(payloadJson) ||
      payloadJson.getBytes(UTF_8).length > LambdaModelFunctionInvoker.maxPayloadBytes
    then ModelProxyWire.failure(FailureKind.Invalid, "invalid function ARN or payload bound")
    else
      val request = InvokeRequest
        .builder()
        .functionName(functionArn)
        .invocationType(InvocationType.REQUEST_RESPONSE)
        .payload(SdkBytes.fromUtf8String(payloadJson))
        .build()
      try
        val response = Option(client.invoke(request))
        response match
          case None => ModelProxyWire.failure(FailureKind.Rejected, "missing invocation response")
          case Some(r) if Option(r.statusCode()).exists(_.intValue() != 200) =>
            ModelProxyWire.failure(FailureKind.Rejected, "unexpected invocation status")
          case Some(r) =>
            val bytes = Option(r.payload()).map(_.asByteBuffer()).getOrElse(ByteBuffer.allocate(0))
            if bytes.remaining() > LambdaModelFunctionInvoker.maxPayloadBytes then
              ModelProxyWire.failure(FailureKind.Rejected, "invocation response bound exceeded")
            else
              Try(UTF_8.newDecoder().decode(bytes).toString).toEither.left
                .map(_ =>
                  StorageFailure(FailureKind.Rejected, ModelProxyWire.operation, "invalid UTF-8")
                )
                .map(text => InvocationResult(text, Option(r.functionError()).filter(_.nonEmpty)))
      catch
        case error: AwsServiceException =>
          val status = error.statusCode()
          if status == 429 || status >= 500 then
            ModelProxyWire.failure(FailureKind.Transient, "temporary invocation failure")
          else ModelProxyWire.failure(FailureKind.Rejected, "invocation rejected by service")
        case _: SdkClientException =>
          ModelProxyWire.failure(FailureKind.Transient, "temporary SDK failure")

object LambdaModelFunctionInvoker:
  /** Lambda's synchronous payload limit (6 MB), applied to both directions. */
  val maxPayloadBytes: Int = 6 * 1000 * 1000

  /** No SDK retries; finite timeouts above the 60 s function timeout. */
  def clientOverrides: ClientOverrideConfiguration =
    ClientOverrideConfiguration
      .builder()
      .retryStrategy(AwsRetryStrategy.doNotRetry())
      .apiCallAttemptTimeout(Duration.ofSeconds(65))
      .apiCallTimeout(Duration.ofSeconds(70))
      .build()

  /** Socket (read) timeout of the HTTP client. The SDK's default (30 s) is shorter than a valid
    * proxy run (up to 45 s), so a slow but successful invoke would surface as `SdkClientException`,
    * be mapped to `Transient`, and be retried while the first call is still running. It must be at
    * least the attempt timeout (65 s), which then bounds the attempt.
    */
  val httpSocketTimeout: Duration = Duration.ofSeconds(65)

  /** TCP connection timeout of the HTTP client. */
  val httpConnectionTimeout: Duration = Duration.ofSeconds(10)

  /** The synchronous HTTP client builder with explicit timeouts. Passed to the SDK client builder,
    * so the SDK owns the HTTP client and closes it with the Lambda client.
    */
  def httpClientBuilder: Apache5HttpClient.Builder =
    Apache5HttpClient
      .builder()
      .socketTimeout(httpSocketTimeout)
      .connectionTimeout(httpConnectionTimeout)

  /** Builds a client with the default credential chain, `clientOverrides` and `httpClientBuilder`.
    * Building performs no network call. The caller owns and closes the client.
    */
  def buildClient(region: Region): LambdaClient =
    LambdaClient
      .builder()
      .region(region)
      .httpClientBuilder(httpClientBuilder)
      .overrideConfiguration(clientOverrides)
      .build()

  def apply(region: Region): LambdaModelFunctionInvoker =
    new LambdaModelFunctionInvoker(buildClient(region))

  private[rag] def retriesDisabled(client: LambdaClient): Boolean =
    Try {
      val overrides = client.serviceClientConfiguration().overrideConfiguration()
      val strategy = overrides.retryStrategy()
      strategy.isPresent && strategy.get().maxAttempts() == 1
    }.getOrElse(false)

/** Shared wire helpers for model proxy contract v1. Error details never carry the proxy message. */
private[rag] object ModelProxyWire:
  val operation = "model-proxy"
  val version = 1

  /** Codes that the contract marks retryable. Every other code, or an unknown one, is final. */
  val retryableCodes: Set[String] = Set("rate_limited", "upstream_unavailable", "timeout")
  val finalCodes: Set[String] = Set(
    "invalid_request",
    "config",
    "upstream_rejected",
    "refusal",
    "bad_upstream_response"
  )

  final case class ProxyError(code: String, retryable: Boolean)

  def failure[A](kind: FailureKind, detail: String): StorageResult[A] =
    Left(StorageFailure(kind, operation, detail))

  /** Parses a JSON object with `version: 1`. Returns Left(error) for an `error` response. */
  def parse(payload: String): Either[Option[ProxyError], ujson.Obj] =
    Try(ujson.read(payload)).toOption match
      case Some(root: ujson.Obj) if root.value.get("version").exists(isVersion) =>
        root.value.get("error") match
          case Some(error) => Left(Some(proxyError(error)))
          case None => Right(root)
      case _ => Left(None)

  private def isVersion(value: ujson.Value): Boolean = value match
    case ujson.Num(n) => n == version.toDouble
    case _ => false

  private def proxyError(value: ujson.Value): ProxyError =
    Try {
      val error = value.obj
      val code = error("code").str
      val flag = error("retryable").bool
      val known = retryableCodes(code) || finalCodes(code)
      // Fail closed: retry only when the code is retryable and the proxy agrees.
      ProxyError(if known then code else "unknown", flag && retryableCodes(code))
    }.getOrElse(ProxyError("unknown", false))

  def kindOf(error: ProxyError): FailureKind =
    if error.code == "invalid_request" then FailureKind.Invalid
    else if error.retryable then FailureKind.Transient
    else FailureKind.Rejected

  def nonNegativeLong(value: ujson.Value): Option[Long] = value match
    case ujson.Num(n) if n.isWhole && n >= 0 && n <= 1e12 => Some(n.toLong)
    case _ => None

/** Voyage input type. Corpus documents use `Document`; runtime queries use `Query`. */
enum EmbeddingInputType(val wire: String):
  case Document extends EmbeddingInputType("document")
  case Query extends EmbeddingInputType("query")

/** An embedder whose provider distinguishes corpus and query inputs. `SemanticRetrieval` always
  * embeds questions through `forInput(Query)`. Embedders without this trait (Titan) are used as is.
  */
trait InputTypedEmbedder extends BatchEmbedder:
  def inputType: EmbeddingInputType
  def forInput(inputType: EmbeddingInputType): BatchEmbedder

/** Fixed by model proxy contract v1. Vectors are tagged `voyage-4-lite-256-v1`, so they never mix
  * with Titan vectors or checkpoints.
  */
final case class VoyageEmbeddingConfig(
    model: String = VoyageEmbeddingConfig.modelName,
    revision: String = VoyageEmbeddingConfig.revisionName,
    dimension: Int = VoyageEmbeddingConfig.contractDimension
):
  require(model == VoyageEmbeddingConfig.modelName, "unsupported Voyage model")
  require(revision == VoyageEmbeddingConfig.revisionName, "unsupported Voyage revision")
  require(dimension == VoyageEmbeddingConfig.contractDimension, "unsupported Voyage dimension")

  val spec: EmbeddingModelSpec = EmbeddingModelSpec(revision, dimension)

object VoyageEmbeddingConfig:
  val modelName = "voyage-4-lite"
  val revisionName = "voyage-4-lite-256-v1"
  val contractDimension = 256
  val maxTexts = 64
  val maxTextBytes: Int = 16 * 1024
  val maxTotalBytes: Int = 512 * 1024

/** Voyage embeddings through the embed proxy function. One instance has one input type: build a
  * `Document` instance for the loader and a `Query` instance for retrieval (`forInput`). Both share
  * the same model spec, so query vectors search the corpus vectors.
  */
final class VoyageLambdaEmbedder(
    invoker: ModelFunctionInvoker,
    functionArn: String,
    config: VoyageEmbeddingConfig = VoyageEmbeddingConfig(),
    val inputType: EmbeddingInputType = EmbeddingInputType.Document,
    pause: FiniteDuration => Unit = delay => Thread.sleep(delay.toMillis),
    retryDelay: FiniteDuration = 500.millis
) extends InputTypedEmbedder:
  import VoyageEmbeddingConfig.*
  require(ModelFunctionArn.isValid(functionArn), "invalid embed function ARN")
  require(retryDelay >= 0.millis && retryDelay <= 5.seconds, "retry delay must be 0–5 s")

  val model: EmbeddingModelSpec = config.spec

  def forInput(other: EmbeddingInputType): VoyageLambdaEmbedder =
    new VoyageLambdaEmbedder(invoker, functionArn, config, other, pause, retryDelay)

  def embed(texts: Vector[String]): StorageResult[Vector[Vector[Float]]] =
    embedMeasured(texts).map(_.values)

  override def embedMeasured(texts: Vector[String]): StorageResult[MeasuredEmbeddings] =
    if texts.isEmpty || texts.exists(text =>
        text == null || text.isBlank || !UTF_8.newEncoder().canEncode(text) ||
          text.getBytes(UTF_8).length > maxTextBytes
      )
    then ModelProxyWire.failure(FailureKind.Invalid, "embedding input bound exceeded")
    else
      VoyageLambdaEmbedder
        .chunks(texts)
        .foldLeft[StorageResult[MeasuredEmbeddings]](Right(MeasuredEmbeddings(Vector.empty))) {
          (acc, chunk) =>
            for
              current <- acc
              next <- attempt(chunk, 1)
            yield MeasuredEmbeddings(
              current.values ++ next._1,
              Some(current.reportedInputTokens.getOrElse(0L) + next._2)
            )
        }

  private def attempt(
      chunk: Vector[String],
      number: Int
  ): StorageResult[(Vector[Vector[Float]], Long)] =
    call(chunk) match
      case Left(error) if error.kind == FailureKind.Transient && number < 2 =>
        pause(retryDelay)
        attempt(chunk, number + 1)
      case Left(error) if error.kind == FailureKind.Transient =>
        // Retry budget spent. Report a final failure so outer loops do not add more retries.
        ModelProxyWire.failure(FailureKind.Rejected, error.detail + " after one retry")
      case other => other

  private def call(chunk: Vector[String]): StorageResult[(Vector[Vector[Float]], Long)] =
    val body = ujson.write(
      ujson.Obj(
        "version" -> ModelProxyWire.version,
        "model" -> config.model,
        "inputType" -> inputType.wire,
        "outputDimension" -> config.dimension,
        "texts" -> ujson.Arr.from(chunk)
      )
    )
    invoker.invoke(functionArn, body).flatMap { result =>
      if result.functionError.isDefined then
        ModelProxyWire.failure(FailureKind.Rejected, "model proxy function error (internal)")
      else
        ModelProxyWire.parse(result.payload) match
          case Left(Some(error)) =>
            ModelProxyWire.failure(
              ModelProxyWire.kindOf(error),
              s"model proxy error: ${error.code}"
            )
          case Left(None) => malformed
          case Right(root) => decode(root, chunk.size)
    }

  private def decode(root: ujson.Obj, count: Int): StorageResult[(Vector[Vector[Float]], Long)] =
    Try {
      val fields = root.value
      require(fields.keySet == Set("version", "model", "dimension", "embeddings", "usage"))
      require(fields("model").str == config.model)
      require(fields("dimension").num == config.dimension.toDouble)
      val usage = fields("usage").obj.value
      require(usage.keySet == Set("totalTokens"))
      val tokens = ModelProxyWire.nonNegativeLong(usage("totalTokens")).get
      val rows = fields("embeddings").arr.toVector
      require(rows.size == count)
      val vectors = rows.map { row =>
        val values = row.arr.iterator.map(_.num.toFloat).toVector
        require(
          values.size == config.dimension && values.forall(_.isFinite) && values.exists(_ != 0f)
        )
        values
      }
      (vectors, tokens)
    }.toEither.left.map(_ =>
      StorageFailure(FailureKind.Rejected, ModelProxyWire.operation, "malformed embedding response")
    )

  private def malformed[A]: StorageResult[A] =
    ModelProxyWire.failure(FailureKind.Rejected, "malformed model proxy response")

object VoyageLambdaEmbedder:
  import VoyageEmbeddingConfig.*

  /** Greedy, order-preserving chunks of at most 64 texts and 512 KiB of UTF-8 text each. Each text
    * must already be within the per-text bound.
    */
  private[rag] def chunks(texts: Vector[String]): Vector[Vector[String]] =
    val out = Vector.newBuilder[Vector[String]]
    var current = Vector.empty[String]
    var bytes = 0
    texts.foreach { text =>
      val size = text.getBytes(UTF_8).length
      if current.nonEmpty && (current.size == maxTexts || bytes + size > maxTotalBytes) then
        out += current
        current = Vector.empty
        bytes = 0
      current :+= text
      bytes += size
    }
    if current.nonEmpty then out += current
    out.result()

/** Anthropic synthesis through the synthesize proxy function. No transport retry: every failure is
  * final (`Invalid` or `Rejected`), so `AnswerSynthesis` does not retry it either. Proxy and vendor
  * messages are never copied into the failure.
  */
final class AnthropicLambdaSynthesizer(
    invoker: ModelFunctionInvoker,
    functionArn: String,
    val modelId: String
) extends CollaborationSynthesizer:
  require(ModelFunctionArn.isValid(functionArn), "invalid synthesis function ARN")
  require(modelId.matches("[A-Za-z0-9][A-Za-z0-9._:/@+-]{0,255}"), "invalid configured model ID")

  def generate(
      systemPrompt: String,
      factsJson: String,
      maximumTokens: Int
  ): StorageResult[SynthesisResult] =
    if maximumTokens < 1 || maximumTokens > AnswerSynthesis.maxOutputTokens ||
      !AnswerSynthesis.boundedInput(systemPrompt, factsJson)
    then RuntimeBounds.invalid("synthesis request exceeds policy")
    else
      val body = ujson.write(
        ujson.Obj(
          "version" -> ModelProxyWire.version,
          "model" -> modelId,
          "system" -> systemPrompt,
          "factsJson" -> factsJson,
          "maxTokens" -> maximumTokens
        )
      )
      invoker.invoke(functionArn, body) match
        case Left(error) =>
          val kind = if error.kind == FailureKind.Invalid then FailureKind.Invalid
          else FailureKind.Rejected
          Left(StorageFailure(kind, AnthropicLambdaSynthesizer.operation, error.detail))
        case Right(result) if result.functionError.isDefined =>
          rejected("model proxy function error (internal)")
        case Right(result) =>
          ModelProxyWire.parse(result.payload) match
            case Left(Some(error)) if error.code == "invalid_request" =>
              Left(
                StorageFailure(
                  FailureKind.Invalid,
                  AnthropicLambdaSynthesizer.operation,
                  "model proxy error: invalid_request"
                )
              )
            case Left(Some(error)) if error.code == "refusal" =>
              rejected("model declined the request")
            case Left(Some(error)) => rejected(s"model proxy error: ${error.code}")
            case Left(None) => rejected("malformed model proxy response")
            case Right(root) => decode(root)

  private def decode(root: ujson.Obj): StorageResult[SynthesisResult] =
    Try {
      val fields = root.value
      require(fields.keySet == Set("version", "model", "text", "stopReason", "usage"))
      require(fields("model").str == modelId)
      val usage = fields("usage").obj.value
      require(usage.keySet == Set("inputTokens", "outputTokens"))
      def tokens(name: String): Int =
        ModelProxyWire.nonNegativeLong(usage(name)).filter(_ <= Int.MaxValue).get.toInt
      val input = tokens("inputTokens")
      val output = tokens("outputTokens")
      (fields("stopReason").str, fields("text").str, input, output)
    }.toOption match
      case None => rejected("malformed model proxy response")
      case Some((stop, _, _, _)) if stop != "end_turn" => rejected("incomplete model response")
      case Some((_, text, _, _))
          if text.length > AnswerSynthesis.maxOutputBytes ||
            text.getBytes(UTF_8).length > AnswerSynthesis.maxOutputBytes =>
        rejected("model response bound exceeded")
      case Some((_, text, input, output)) => Right(SynthesisResult(text, Some(input), Some(output)))

  private def rejected[A](detail: String): StorageResult[A] =
    Left(StorageFailure(FailureKind.Rejected, AnthropicLambdaSynthesizer.operation, detail))

object AnthropicLambdaSynthesizer:
  val operation = "anthropic-synthesis"

/** Provider-neutral construction of the embedders. Bedrock (Titan) stays the default; its behaviour
  * is unchanged and it ignores the input type, as it always has.
  */
object ModelProviders:
  enum EmbeddingProvider(val wire: String):
    case Bedrock extends EmbeddingProvider("bedrock")
    case VoyageLambda extends EmbeddingProvider("voyage-lambda")

  enum SynthesisProvider(val wire: String):
    case Bedrock extends SynthesisProvider("bedrock")
    case AnthropicLambda extends SynthesisProvider("anthropic-lambda")

  /** `None` (unset) selects Bedrock. An unknown value is an error, never a silent default. */
  def embeddingProvider(value: Option[String]): Either[String, EmbeddingProvider] =
    value.map(_.strip()).filter(_.nonEmpty) match
      case None => Right(EmbeddingProvider.Bedrock)
      case Some(v) =>
        EmbeddingProvider.values.find(_.wire == v).toRight("unknown EMBEDDING_PROVIDER")

  def synthesisProvider(value: Option[String]): Either[String, SynthesisProvider] =
    value.map(_.strip()).filter(_.nonEmpty) match
      case None => Right(SynthesisProvider.Bedrock)
      case Some(v) =>
        SynthesisProvider.values.find(_.wire == v).toRight("unknown SYNTHESIS_PROVIDER")

  /** The embedder for corpus loading (`Document`) or retrieval (`Query`). */
  def voyageEmbedder(
      invoker: ModelFunctionInvoker,
      functionArn: String,
      inputType: EmbeddingInputType,
      config: VoyageEmbeddingConfig = VoyageEmbeddingConfig()
  ): BatchEmbedder =
    new VoyageLambdaEmbedder(invoker, functionArn, config, inputType)

  def anthropicSynthesizer(
      invoker: ModelFunctionInvoker,
      functionArn: String,
      modelId: String
  ): CollaborationSynthesizer =
    new AnthropicLambdaSynthesizer(invoker, functionArn, modelId)
