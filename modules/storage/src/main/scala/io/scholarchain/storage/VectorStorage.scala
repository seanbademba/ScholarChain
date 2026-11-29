package io.scholarchain.storage

import io.scholarchain.core.{GraphWindow, IdKinds}

import scala.collection.immutable.SortedMap
import scala.concurrent.duration.*

enum VectorIndex(val indexName: String, val documentType: String):
  case ResearcherProfile extends VectorIndex("researcher-profile-v1", "researcher-profile")
  case CollaborationCommunity
      extends VectorIndex("collaboration-community-v1", "collaboration-community")
  case PaperAbstract extends VectorIndex("paper-abstract-v1", "paper-abstract")
  case CollaborationPath extends VectorIndex("collaboration-path-v1", "collaboration-path")
  case TopicInstitutionSummary
      extends VectorIndex("topic-institution-summary-v1", "topic-institution-summary")

final case class VectorIndexConfig(index: VectorIndex, dimension: Int):
  require(dimension >= 1 && dimension <= 4096, "vector dimension must be 1–4096")

enum VectorFilterField(val field: String):
  case Researcher extends VectorFilterField("researcherId")
  case Source extends VectorFilterField("source")
  case Topic extends VectorFilterField("topicId")
  case Institution extends VectorFilterField("institutionId")
  case Community extends VectorFilterField("communityId")
  case DocumentType extends VectorFilterField("documentType")
  case ModelVersion extends VectorFilterField("modelVersion")
  case StartYear extends VectorFilterField("windowStartYear")
  case EndYear extends VectorFilterField("windowEndYear")

final case class VectorMetadata(
    documentId: String,
    documentType: String,
    source: String,
    textKey: ObjectKey,
    textSha256: String,
    modelVersion: String,
    runId: String,
    researcherId: Option[String] = None,
    window: Option[GraphWindow] = None,
    topicId: Option[String] = None,
    institutionId: Option[String] = None,
    communityId: Option[String] = None
):
  def fields: SortedMap[String, String] =
    SortedMap.from(
      Seq(
        "documentId" -> documentId,
        "documentType" -> documentType,
        "source" -> source,
        "textKey" -> textKey.value,
        "textSha256" -> textSha256,
        "modelVersion" -> modelVersion,
        "runId" -> runId
      ) ++ researcherId.map("researcherId" -> _) ++ topicId.map("topicId" -> _) ++
        institutionId.map("institutionId" -> _) ++ communityId.map("communityId" -> _) ++
        window.toSeq.flatMap(w =>
          Seq("windowStartYear" -> w.startYear.toString, "windowEndYear" -> w.endYear.toString)
        )
    )

object VectorMetadata:
  private val required = Set(
    "documentId",
    "documentType",
    "source",
    "textKey",
    "textSha256",
    "modelVersion",
    "runId"
  )
  private val optional = VectorFilterField.values.map(_.field).toSet -- required

  def parse(fields: Map[String, String]): StorageResult[VectorMetadata] =
    if !required.subsetOf(fields.keySet) || fields.keySet.exists(k => !required(k) && !optional(k))
    then Storage.invalid("vector-metadata", "missing or unexpected metadata fields")
    else
      val window = (fields.get("windowStartYear"), fields.get("windowEndYear")) match
        case (None, None) => Right(None)
        case (Some(start), Some(end)) =>
          (start.toIntOption, end.toIntOption) match
            case (Some(a), Some(b)) => Right(Some(GraphWindow(a, b)))
            case _ => Storage.invalid("vector-metadata", "invalid year window")
        case _ => Storage.invalid("vector-metadata", "partial year window")
      for
        key <- ObjectKey.parse(fields("textKey"))
        w <- window
        result = VectorMetadata(
          fields("documentId"),
          fields("documentType"),
          fields("source"),
          key,
          fields("textSha256"),
          fields("modelVersion"),
          fields("runId"),
          fields.get("researcherId"),
          w,
          fields.get("topicId"),
          fields.get("institutionId"),
          fields.get("communityId")
        )
        index <- VectorIndex.values
          .find(_.documentType == result.documentType)
          .toRight(
            StorageFailure(FailureKind.Invalid, "vector-metadata", "unsupported document type")
          )
        _ <- validate(index, result)
      yield result

  private[storage] def validate(index: VectorIndex, data: VectorMetadata): StorageResult[Unit] =
    if data.documentType != index.documentType || !IdKinds.Run.isValid(data.runId) ||
      !data.textKey.value.startsWith(s"semantic-context/v1/${data.runId}/") ||
      !data.textSha256.matches("[0-9a-f]{64}") ||
      !data.researcherId.forall(IdKinds.Researcher.isValid) ||
      !data.topicId.forall(IdKinds.Topic.isValid) ||
      !data.institutionId.forall(IdKinds.Institution.isValid) ||
      !data.window.forall(w => GraphWindow.validate("window", w).isEmpty) ||
      data.fields.valuesIterator.exists(v => v.isBlank || v.length > 1024)
    then Storage.invalid("vector-metadata", "invalid metadata or semantic context reference")
    else if Storage.bytes(json(data)).length > 2048 then
      Storage.invalid("vector-metadata", "filterable metadata exceeds 2 KiB")
    else Right(())

  private[storage] def json(data: VectorMetadata): String =
    ujson.write(ujson.Obj.from(data.fields.iterator.map((k, v) => k -> ujson.Str(v))))

final case class Embedding(metadata: VectorMetadata, values: Vector[Float]):
  def key: String = "vec-v1-" + Storage.sha256(
    ujson.write(ujson.Arr(metadata.documentType, metadata.documentId, metadata.modelVersion))
  )

  private[storage] def fingerprint: String =
    val data = java.nio.ByteBuffer.allocate(values.size * java.lang.Float.BYTES)
    values.foreach(value => { data.putFloat(value); () })
    Storage.sha256(VectorMetadata.json(metadata) + ":" + Storage.sha256(data.array()))

final case class VectorSearch(
    values: Vector[Float],
    topK: Int,
    equalsFilters: Map[VectorFilterField, String] = Map.empty
)

final case class VectorHit(key: String, distance: Double, metadata: VectorMetadata)

trait VectorIngestion:
  def bucketName: String
  def createBucket(): StorageResult[WriteOutcome]
  def createIndex(config: VectorIndexConfig): StorageResult[WriteOutcome]
  def put(index: VectorIndex, vectors: Vector[Embedding]): StorageResult[Unit]

trait VectorRead:
  def query(config: VectorIndexConfig, search: VectorSearch): StorageResult[Vector[VectorHit]]

final case class RejectedVector(key: String, reason: FailureKind)
final case class VectorLoadReport(accepted: Int, rejected: Vector[RejectedVector])

final case class VectorLoadPolicy(
    batchSize: Int = 100,
    maxAttempts: Int = 3,
    baseDelay: FiniteDuration = 100.millis,
    maxTextBytes: Int = 1024 * 1024
):
  require(batchSize >= 1 && batchSize <= 100, "local batch size must be 1–100")
  require(maxAttempts >= 1 && maxAttempts <= 5, "max attempts must be 1–5")
  require(baseDelay >= Duration.Zero && baseDelay <= 1.second, "delay must be 0–1 second")
  require(maxTextBytes >= 1 && maxTextBytes <= 8 * 1024 * 1024, "invalid text size bound")

/** DynamoDB claims fence S3 Vectors' overwrite semantics. An identical claim can safely replay its
  * immutable payload after an ambiguous or partial write.
  */
final class VectorLoader(
    vectors: VectorIngestion,
    objects: ObjectStore,
    registry: OperationalLoader,
    ledger: LoadLedger,
    policy: VectorLoadPolicy = VectorLoadPolicy(),
    pause: FiniteDuration => Unit = delay => Thread.sleep(delay.toMillis)
):
  def load(config: VectorIndexConfig, entries: Vector[Embedding]): StorageResult[VectorLoadReport] =
    if entries.size > VectorLoader.maxRunVectors then
      Storage.invalid("vector-load", s"run exceeds ${VectorLoader.maxRunVectorsText} local vectors")
    else
      val grouped = entries.groupBy(_.key).toVector.sortBy(_._1)
      grouped
        .grouped(policy.batchSize)
        .foldLeft[StorageResult[VectorLoadReport]](
          Right(VectorLoadReport(0, Vector.empty))
        ) { (soFar, batch) =>
          soFar.flatMap { report =>
            for
              selected <- Storage.fold(batch, (Vector.empty[Embedding], report.rejected)) {
                case ((ready, rejected), (key, duplicates)) =>
                  val first = duplicates.head
                  val checked =
                    if duplicates
                        .exists(e => e.metadata != first.metadata || e.values != first.values)
                    then Left(StorageFailure(FailureKind.Conflict, "vector-load", "duplicate key"))
                    else verify(config, first)
                  checked match
                    case Right(()) => Right((ready :+ first, rejected))
                    case Left(error) if error.kind == FailureKind.Transient => Left(error)
                    case Left(error) =>
                      ledger
                        .event("vector-reject", key, 1, error.kind)
                        .map(_ => (ready, rejected :+ RejectedVector(key, error.kind)))
              }
              (ready, rejected) = selected
              result <- write(config.index, ready, attempt = 1)
            yield result match
              case Right(()) => VectorLoadReport(report.accepted + ready.size, rejected)
              case Left(error) =>
                VectorLoadReport(
                  report.accepted,
                  rejected ++ ready.map(e => RejectedVector(e.key, error.kind))
                )
          }
        }

  private def verify(config: VectorIndexConfig, embedding: Embedding): StorageResult[Unit] =
    val metadata = embedding.metadata
    for
      _ <- VectorMetadata.validate(config.index, metadata)
      _ <- VectorBounds.values(config, embedding.values)
      text <- ledger.audited("vector-read-text", embedding.key)(
        objects.get(metadata.textKey, policy.maxTextBytes)
      )
      _ <- text match
        case Some(bytes) if bytes.nonEmpty && Storage.sha256(bytes) == metadata.textSha256 =>
          Right(())
        case _ => Storage.invalid("vector-load", "semantic context is missing or hash mismatched")
      _ <- registry.put(
        OperationalTable.ArtifactRegistry,
        OperationalRecord(
          TableKey.artifact(s"${vectors.bucketName}/${config.index.indexName}", embedding.key),
          ujson.write(ujson.Obj("fingerprint" -> embedding.fingerprint))
        )
      )
    yield ()

  private def write(
      index: VectorIndex,
      ready: Vector[Embedding],
      attempt: Int
  ): StorageResult[Either[StorageFailure, Unit]] =
    if ready.isEmpty then Right(Right(()))
    else
      vectors.put(index, ready) match
        case Right(()) => Right(Right(()))
        case Left(error) =>
          val subject = Storage.sha256(index.indexName + ":" + ready.map(_.key).mkString(","))
          ledger.event("vector-put", subject, attempt, error.kind).flatMap { _ =>
            if error.kind == FailureKind.Transient && attempt < policy.maxAttempts then
              pause(policy.baseDelay * (1L << (attempt - 1)))
              write(index, ready, attempt + 1)
            else
              Storage
                .fold(ready, ()) { (_, embedding) =>
                  ledger.event("vector-reject", embedding.key, attempt, error.kind)
                }
                .map(_ => Left(error))
          }

object VectorLoader:
  /** Per-run vector cap, counted before deduplication. Well within the documented S3 Vectors limits
    * (vectors per index and PutVectors batch size); writes stay at `VectorLoadPolicy` batches of at
    * most 100.
    */
  private[storage] val maxRunVectors = 15000
  private val maxRunVectorsText = "%,d".formatLocal(java.util.Locale.ROOT, maxRunVectors)

private[storage] object VectorBounds:
  def values(config: VectorIndexConfig, values: Vector[Float]): StorageResult[Unit] =
    if values.size != config.dimension || values.exists(!_.isFinite) || values.forall(_ == 0f)
    then Storage.invalid("vector-values", "dimension mismatch or invalid cosine vector")
    else Right(())

  def search(config: VectorIndexConfig, search: VectorSearch): StorageResult[Unit] =
    if search.topK < 1 || search.topK > 100 ||
      search.equalsFilters.valuesIterator.exists(v => v.isBlank || Storage.bytes(v).length > 1024)
    then Storage.invalid("vector-query", "topK must be 1–100 and filters must be bounded")
    else values(config, search.values)
