package io.scholarchain.services

import io.scholarchain.rag.*
import io.scholarchain.rag.ModelProviders.{EmbeddingProvider, SynthesisProvider}
import io.scholarchain.storage.BatchEmbedder
import software.amazon.awssdk.services.bedrockruntime.BedrockRuntimeClient

import scala.util.control.NonFatal

/** The configured embedding provider (model proxy contract v1). Bedrock Titan is the default. */
private[services] enum EmbeddingSetting:
  case Titan(config: TitanEmbeddingConfig)
  case Voyage(functionArn: String, config: VoyageEmbeddingConfig)

/** The configured synthesis provider. Bedrock is the default. */
private[services] enum SynthesisSetting:
  case Bedrock(modelId: String)
  case Anthropic(functionArn: String, modelId: String)

/** Reads the provider settings, prefixed `SCHOLARCHAIN_SERVICE_`. A failure names the setting only,
  * never its value.
  */
private[services] object ModelSettings:
  final class Problem(val setting: String) extends RuntimeException(setting, null, false, false)

  private val modelIdentifier = "[A-Za-z0-9][A-Za-z0-9._:/@+-]{0,255}"

  private def setting[A](key: String)(parse: => A): A =
    try parse
    catch
      case problem: Problem => throw problem
      case NonFatal(_) => throw Problem(key)

  private def required(config: ServiceMain.Configuration, key: String): String =
    setting(key)(config.required(key))

  private def functionArn(config: ServiceMain.Configuration, key: String): String =
    val value = required(config, key)
    if ModelFunctionArn.isValid(value) then value else throw Problem(key)

  private def exact(config: ServiceMain.Configuration, key: String, expected: String): String =
    val value = required(config, key)
    if value == expected then value else throw Problem(key)

  def embeddingProvider(config: ServiceMain.Configuration): EmbeddingProvider =
    ModelProviders
      .embeddingProvider(config.optional("EMBEDDING_PROVIDER"))
      .getOrElse(throw Problem("EMBEDDING_PROVIDER"))

  def synthesisProvider(config: ServiceMain.Configuration): SynthesisProvider =
    ModelProviders
      .synthesisProvider(config.optional("SYNTHESIS_PROVIDER"))
      .getOrElse(throw Problem("SYNTHESIS_PROVIDER"))

  /** Bedrock reads the same three settings as before; Voyage needs the contract values exactly. */
  def embedding(config: ServiceMain.Configuration): EmbeddingSetting =
    embeddingProvider(config) match
      case EmbeddingProvider.Bedrock =>
        EmbeddingSetting.Titan(setting("EMBEDDING_MODEL") {
          TitanEmbeddingConfig(
            config.required("EMBEDDING_MODEL"),
            required(config, "EMBEDDING_REVISION"),
            setting("EMBEDDING_DIMENSION")(config.required("EMBEDDING_DIMENSION").toInt)
          )
        })
      case EmbeddingProvider.VoyageLambda =>
        val arn = functionArn(config, "EMBEDDING_FUNCTION_ARN")
        val model = exact(config, "EMBEDDING_MODEL", VoyageEmbeddingConfig.modelName)
        val revision = exact(config, "EMBEDDING_REVISION", VoyageEmbeddingConfig.revisionName)
        val dimension = exact(
          config,
          "EMBEDDING_DIMENSION",
          VoyageEmbeddingConfig.contractDimension.toString
        ).toInt
        EmbeddingSetting.Voyage(arn, VoyageEmbeddingConfig(model, revision, dimension))

  def synthesis(config: ServiceMain.Configuration): SynthesisSetting =
    synthesisProvider(config) match
      case SynthesisProvider.Bedrock =>
        SynthesisSetting.Bedrock(required(config, "SYNTHESIS_MODEL"))
      case SynthesisProvider.AnthropicLambda =>
        val arn = functionArn(config, "SYNTHESIS_FUNCTION_ARN")
        val model = required(config, "SYNTHESIS_MODEL")
        if !model.matches(modelIdentifier) then throw Problem("SYNTHESIS_MODEL")
        SynthesisSetting.Anthropic(arn, model)

/** The query and jobs roles' model selection. `embedding` is present only with `VECTOR_BUCKET`. */
private[services] final case class RuntimeModels(
    embedding: Option[EmbeddingSetting],
    synthesis: SynthesisSetting
):
  def needsBedrock: Boolean =
    synthesis.isInstanceOf[SynthesisSetting.Bedrock] ||
      embedding.exists(_.isInstanceOf[EmbeddingSetting.Titan])

  def needsLambda: Boolean =
    synthesis.isInstanceOf[SynthesisSetting.Anthropic] ||
      embedding.exists(_.isInstanceOf[EmbeddingSetting.Voyage])

private[services] object RuntimeModels:
  /** Validates both provider names before any client is built, even without semantic retrieval. */
  def from(config: ServiceMain.Configuration, semantic: Boolean): RuntimeModels =
    ModelSettings.embeddingProvider(config)
    val embedding = Option.when(semantic)(ModelSettings.embedding(config))
    RuntimeModels(embedding, ModelSettings.synthesis(config))

  /** Builds each client at most once and only when a selected provider needs it. The factories
    * register the clients they build for closing.
    */
  def build(
      models: RuntimeModels,
      bedrock: () => BedrockRuntimeClient,
      invoker: () => ModelFunctionInvoker
  ): (Option[BatchEmbedder], CollaborationSynthesizer) =
    val bedrockClient = Option.when(models.needsBedrock)(bedrock())
    val lambda = Option.when(models.needsLambda)(invoker())
    val embedder = models.embedding.map {
      case EmbeddingSetting.Titan(config) => TitanV2Embedder(bedrockClient.get, config)
      case EmbeddingSetting.Voyage(arn, config) =>
        ModelProviders.voyageEmbedder(lambda.get, arn, EmbeddingInputType.Query, config)
    }
    val synthesizer = models.synthesis match
      case SynthesisSetting.Bedrock(model) =>
        BedrockCollaborationSynthesizer(bedrockClient.get, model)
      case SynthesisSetting.Anthropic(arn, model) =>
        ModelProviders.anthropicSynthesizer(lambda.get, arn, model)
    (embedder, synthesizer)
