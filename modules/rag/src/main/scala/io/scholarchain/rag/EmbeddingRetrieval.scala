package io.scholarchain.rag

import io.scholarchain.storage.*
import software.amazon.awssdk.awscore.exception.AwsServiceException
import software.amazon.awssdk.core.SdkBytes
import software.amazon.awssdk.core.exception.SdkClientException
import software.amazon.awssdk.services.bedrockruntime.BedrockRuntimeClient
import software.amazon.awssdk.services.bedrockruntime.model.InvokeModelRequest

import java.nio.ByteBuffer
import java.nio.charset.StandardCharsets.UTF_8
import scala.util.Try

final case class TitanEmbeddingConfig(modelId: String, revision: String, dimension: Int):
  require(modelId.matches("[A-Za-z0-9][A-Za-z0-9._:/@+-]{0,255}"), "invalid model ID")
  require(revision.matches("[A-Za-z0-9][A-Za-z0-9._-]{0,63}"), "invalid model revision")
  require(Set(256, 512, 1024)(dimension), "unsupported Titan V2 dimension")

  val model: EmbeddingModelSpec = EmbeddingModelSpec(
    "bedrock-titan-v2:" + SemanticText.hash(
      ujson.write(ujson.Arr(modelId, revision, dimension, true))
    ),
    dimension
  )

/** Supply the least-privilege client and runtime configuration from the deployment environment. */
final class TitanV2Embedder(client: BedrockRuntimeClient, config: TitanEmbeddingConfig)
    extends BatchEmbedder:
  val model: EmbeddingModelSpec = config.model

  def embed(texts: Vector[String]): StorageResult[Vector[Vector[Float]]] =
    embedMeasured(texts).map(_.values)

  override def embedMeasured(texts: Vector[String]): StorageResult[MeasuredEmbeddings] =
    if texts.isEmpty || texts.size > 100 || texts.exists(text =>
        text.isBlank || text.length > 8192 || !UTF_8.newEncoder().canEncode(text) ||
          text.getBytes(UTF_8).length > 8192
      )
    then
      Left(
        StorageFailure(FailureKind.Invalid, "bedrock-embedding", "embedding input bound exceeded")
      )
    else
      texts.foldLeft[StorageResult[MeasuredEmbeddings]](Right(MeasuredEmbeddings(Vector.empty))) {
        (acc, text) =>
          for
            current <- acc
            item <- invoke(text)
          yield MeasuredEmbeddings(
            current.values :+ item._1,
            Some(current.reportedInputTokens.getOrElse(0L) + item._2)
          )
      }

  private def invoke(text: String): StorageResult[(Vector[Float], Int)] =
    val body = ujson.write(
      ujson.Obj(
        "inputText" -> text,
        "dimensions" -> model.dimension,
        "normalize" -> true,
        "embeddingTypes" -> ujson.Arr("float")
      )
    )
    val request = InvokeModelRequest
      .builder()
      .modelId(config.modelId)
      .contentType("application/json")
      .accept("application/json")
      .body(SdkBytes.fromUtf8String(body))
      .build()
    try
      val response = Option(client.invokeModel(request)).flatMap(r => Option(r.body()))
      response match
        case None => rejected("missing embedding response")
        case Some(payload) if payload.asByteBuffer().remaining() > 256 * 1024 =>
          rejected("embedding response bound exceeded")
        case Some(payload) =>
          Try {
            val value = ujson.read(UTF_8.newDecoder().decode(payload.asByteBuffer()).toString)
            val coordinates = value("embedding").arr.iterator.map(_.num.toFloat).toVector
            val tokens = value("inputTextTokenCount").num
            require(
              coordinates.size == model.dimension && coordinates.forall(_.isFinite) &&
                coordinates.exists(_ != 0f) && tokens.isValidInt && tokens > 0 && tokens <= 8192
            )
            (coordinates, tokens.toInt)
          }.toEither.left.map(_ =>
            StorageFailure(
              FailureKind.Rejected,
              "bedrock-embedding",
              "malformed embedding response"
            )
          )
    catch
      case error: AwsServiceException =>
        val code = Option(error.awsErrorDetails()).map(_.errorCode()).getOrElse("")
        val status = error.statusCode()
        if Set(408, 424, 429, 503)(status) || status >= 500 || code == "ModelNotReadyException"
        then
          Left(
            StorageFailure(FailureKind.Transient, "bedrock-embedding", "temporary service failure")
          )
        else rejected("embedding request rejected by service")
      case _: SdkClientException =>
        Left(StorageFailure(FailureKind.Transient, "bedrock-embedding", "temporary SDK failure"))

  private def rejected[A](detail: String): StorageResult[A] =
    Left(StorageFailure(FailureKind.Rejected, "bedrock-embedding", detail))

final case class SemanticHit(
    key: String,
    distance: Double,
    metadata: VectorMetadata,
    context: SemanticContext
)

/** Vector distances rank context. Graph APIs remain authoritative for quantitative graph facts. */
final class SemanticRetrieval(vectors: VectorRead, objects: ObjectStore, embedder: BatchEmbedder)
    extends RuntimeSemantic:
  private val maxObjectBytes = 16 * 1024
  private val queryEmbedder: BatchEmbedder = embedder match
    case typed: InputTypedEmbedder => typed.forInput(EmbeddingInputType.Query)
    case other => other

  def search(
      index: VectorIndex,
      question: String,
      limit: Int,
      filters: Map[VectorFilterField, String] = Map.empty
  ): StorageResult[Vector[SemanticHit]] =
    val model = embedder.model
    val fields = filters.updated(VectorFilterField.ModelVersion, model.version)
    if question.isBlank || !UTF_8.newEncoder().canEncode(question) ||
      question.length > 8192 || question.getBytes(UTF_8).length > 8192 ||
      limit < 1 || limit > 100 ||
      filters.get(VectorFilterField.ModelVersion).exists(_ != model.version) ||
      fields.valuesIterator.exists(v =>
        v.isBlank || v.length > 1024 || v.getBytes(UTF_8).length > 1024
      )
    then invalid("invalid question, result limit, or filter")
    else
      for
        embeddings <- queryEmbedder.embed(Vector(question))
        values <- embeddings match
          case Vector(values)
              if values.size == model.dimension &&
                values.forall(_.isFinite) && values.exists(_ != 0f) =>
            Right(values)
          case _ => invalid("query model returned an invalid embedding")
        hits <- vectors.query(
          VectorIndexConfig(index, model.dimension),
          VectorSearch(values, limit, fields)
        )
        result <-
          if hits.size > limit || hits.map(_.key).distinct.size != hits.size then
            invalid("vector backend exceeded its result contract")
          else
            hits.foldLeft[StorageResult[Vector[SemanticHit]]](Right(Vector.empty)) { (acc, hit) =>
              acc.flatMap(found => retrieve(index, hit, fields).map(found :+ _))
            }
      yield result

  private def retrieve(
      index: VectorIndex,
      hit: VectorHit,
      fields: Map[VectorFilterField, String]
  ): StorageResult[SemanticHit] =
    for
      metadata <- VectorMetadata.parse(hit.metadata.fields)
      _ <-
        if metadata.documentType == index.documentType && hit.distance.isFinite &&
          hit.key == Embedding(metadata, Vector.empty).key &&
          fields.forall((field, value) => metadata.fields.get(field.field).contains(value))
        then Right(())
        else invalid("vector hit violates the query contract")
      bytes <- objects
        .get(metadata.textKey, maxObjectBytes)
        .flatMap(
          _.toRight(
            StorageFailure(
              FailureKind.Missing,
              "semantic-retrieval",
              "semantic context object missing"
            )
          )
        )
      context <-
        if bytes.length > maxObjectBytes || SemanticText.hash(bytes) != metadata.textSha256 then
          invalid("semantic context object size or checksum mismatch")
        else
          Try {
            val text = UTF_8.newDecoder().decode(ByteBuffer.wrap(bytes)).toString
            val decoded = upickle.default.read[SemanticContext](text)
            require(
              decoded.schemaVersion == 1 && decoded.kind == index.documentType &&
                decoded.title.nonEmpty && decoded.references.nonEmpty && decoded.references.size <= 9
            )
            val primary = decoded.references.head
            require(
              primary.dataset == metadata.source && decoded.references.forall(ref =>
                ref.dataset.nonEmpty && ref.snapshot.nonEmpty && ref.recordId.nonEmpty
              )
            )
            decoded
          }.toEither.left.map(_ =>
            StorageFailure(
              FailureKind.Invalid,
              "semantic-retrieval",
              "invalid semantic context object"
            )
          )
    yield SemanticHit(hit.key, hit.distance, metadata, context)

  private def invalid[A](detail: String): StorageResult[A] =
    Left(StorageFailure(FailureKind.Invalid, "semantic-retrieval", detail))
