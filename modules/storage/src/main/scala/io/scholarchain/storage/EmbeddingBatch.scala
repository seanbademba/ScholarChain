package io.scholarchain.storage

import io.scholarchain.core.{GraphWindow, IdKinds}

import java.nio.ByteBuffer
import java.nio.charset.StandardCharsets.UTF_8
import scala.concurrent.duration.*
import scala.util.Try
import upickle.default.{ReadWriter, macroRW, read, write}

final case class EmbeddingModelSpec(version: String, dimension: Int):
  require(version.matches("[A-Za-z0-9][A-Za-z0-9._:/@+-]{0,159}"), "invalid model version")
  require(dimension >= 1 && dimension <= 4096, "embedding dimension must be 1–4096")

object EmbeddingModelSpec:
  private[storage] given ReadWriter[EmbeddingModelSpec] = macroRW

/** Implementations return one vector per input in the same order. */
trait BatchEmbedder:
  def model: EmbeddingModelSpec
  def embed(texts: Vector[String]): StorageResult[Vector[Vector[Float]]]
  def embedMeasured(texts: Vector[String]): StorageResult[MeasuredEmbeddings] =
    embed(texts).map(MeasuredEmbeddings(_))

final case class MeasuredEmbeddings(
    values: Vector[Vector[Float]],
    reportedInputTokens: Option[Long] = None
)

final case class SemanticDocument(
    index: VectorIndex,
    documentId: String,
    text: String,
    source: ObjectSource,
    researcherId: Option[String] = None,
    window: Option[GraphWindow] = None,
    topicId: Option[String] = None,
    institutionId: Option[String] = None,
    communityId: Option[String] = None
)

final case class EmbeddingStageReport(
    manifestKey: ObjectKey,
    textObjects: Int,
    insertedTextObjects: Int,
    manifestInserted: Boolean
)

final case class EmbeddingBatchReport(
    entries: Int,
    duplicates: Int,
    stagedObjects: Int,
    model: EmbeddingModelSpec,
    uploadedByIndex: Map[VectorIndex, Int],
    skippedByIndex: Map[VectorIndex, Int],
    rejected: Vector[RejectedVector],
    providerBatchAttempts: Int,
    providerTextsRequested: Int,
    reportedInputTokens: Option[Long],
    vectorBatchAttempts: Int,
    insertedCheckpointObjects: Int,
    elapsedNanos: Long
):
  def uploaded: Int = uploadedByIndex.values.sum
  def skipped: Int = skippedByIndex.values.sum

/** A bounded, durable work order. The vector reservation fixes the original text pointer added to
  * the vector. A separate completion record is written only after the vector API succeeds.
  */
final class EmbeddingBatchQueue(
    objects: ObjectStore,
    vectors: VectorIngestion,
    registry: OperationalLoader,
    policy: VectorLoadPolicy = VectorLoadPolicy(),
    pause: FiniteDuration => Unit = delay => Thread.sleep(delay.toMillis)
):
  import EmbeddingBatchQueue.*

  private val objectLoader = new ObjectLoader(objects)
  private val artifacts = OperationalTable.ArtifactRegistry

  def stage(
      runId: String,
      model: EmbeddingModelSpec,
      documents: Vector[SemanticDocument]
  ): StorageResult[ObjectKey] =
    stageWithReport(runId, model, documents).map(_.manifestKey)

  def stageWithReport(
      runId: String,
      model: EmbeddingModelSpec,
      documents: Vector[SemanticDocument]
  ): StorageResult[EmbeddingStageReport] =
    if !IdKinds.Run.isValid(runId) || documents.isEmpty || documents.size > maxEntries then
      Storage.invalid("embedding-stage", s"expected a valid run and 1–$maxEntriesText documents")
    else
      val ledger = new LoadLedger(registry, runId)
      ledger.audited("embedding-stage", runId) {
        for
          items <- Storage.fold(documents, Vector.empty[SourceDocument]) { (all, document) =>
            sourceDocument(runId, model, document).map(all :+ _)
          }
          grouped = items.groupBy(item => identity(item.metadata)).toVector.sortBy(_._1)
          unique <- Storage.fold(grouped, Vector.empty[SourceDocument]) { (all, group) =>
            val (key, candidates) = group
            val first = candidates.head
            if !candidates.forall(_ == first) then
              conflict("embedding-stage", s"conflicting source records for $key")
            else Right(all :+ first)
          }
          manifest = Manifest(runId, model, items.size - unique.size, unique.map(_.metadata.fields))
          body = Storage.bytes(write(manifest))
          _ <-
            if body.length <= maxManifestBytes then Right(())
            else Storage.invalid("embedding-stage", "manifest exceeds local byte limit")
          manifestKey <- ObjectKey.versioned(
            ObjectZone.SemanticContext,
            runId,
            "embedding-work",
            s"${Storage.sha256(body)}.json"
          )
          inserted <- Storage.fold(unique, 0) { (count, item) =>
            objectLoader
              .putWithOutcome(
                item.metadata.textKey,
                Storage.bytes(item.text),
                item.source,
                "text/plain; charset=utf-8"
              )
              .map { (_, outcome) =>
                count + (if outcome == WriteOutcome.Inserted then 1 else 0)
              }
          }
          stored <- objectLoader.putWithOutcome(
            manifestKey,
            body,
            ObjectSource("embedding-manifests", runId, runId),
            "application/json"
          )
        yield EmbeddingStageReport(
          manifestKey,
          unique.size,
          inserted,
          stored._2 == WriteOutcome.Inserted
        )
      }

  def run(key: ObjectKey, embedder: BatchEmbedder): StorageResult[EmbeddingBatchReport] =
    loadManifest(key, embedder.model).flatMap { (manifest, entries) =>
      val ledger = new LoadLedger(registry, manifest.runId)
      val started = System.nanoTime()
      val metrics = new BatchMetrics
      val loader =
        new VectorLoader(countingIngestion(metrics), objects, registry, ledger, policy, pause)
      val batches =
        entries.groupBy(_._1).toVector.sortBy(_._1.indexName).flatMap { (index, records) =>
          records.map(_._2).grouped(policy.batchSize).map(index -> _)
        }
      ledger.audited("embedding-run", key.value) {
        Storage
          .fold(batches, Vector.empty[RejectedVector]) { (rejected, batch) =>
            val (index, records) = batch
            val config = VectorIndexConfig(index, manifest.model.dimension)
            for
              pending <- Storage.fold(records, Vector.empty[Pending]) { (all, record) =>
                prepare(index, record, config).map {
                  case Some(item) => all :+ item
                  case None =>
                    metrics.skipped.update(index, metrics.skipped(index) + 1)
                    all
                }
              }
              vectors <- prepareVectors(config, pending, embedder, ledger, metrics)
              result <- loader.load(config, vectors)
              rejections = result.rejected.map(_.key).toSet
              _ <- Storage.fold(pending.filterNot(p => rejections(p.key)), ()) { (_, item) =>
                registry.put(artifacts, completion(index, item)).map(_ => ())
              }
            yield
              metrics.uploaded.update(index, metrics.uploaded(index) + result.accepted)
              rejected ++ result.rejected
          }
          .map { rejected =>
            EmbeddingBatchReport(
              entries.size,
              manifest.duplicates,
              entries.size + 1,
              manifest.model,
              metrics.uploaded.toMap,
              metrics.skipped.toMap,
              rejected,
              metrics.providerBatches,
              metrics.providerTexts,
              metrics.reportedInputTokens,
              metrics.vectorBatches,
              metrics.insertedCheckpointObjects,
              System.nanoTime() - started
            )
          }
      }
    }

  private def sourceDocument(
      runId: String,
      model: EmbeddingModelSpec,
      doc: SemanticDocument
  ): StorageResult[SourceDocument] =
    val bytes = Storage.bytes(doc.text)
    val hash = Storage.sha256(bytes)
    if bytes.isEmpty || bytes.length > policy.maxTextBytes || doc.text.isBlank ||
      !UTF_8.newEncoder().canEncode(doc.text) || doc.documentId.isBlank ||
      Storage.bytes(doc.documentId).length > 700
    then Storage.invalid("embedding-stage", "invalid document ID or bounded UTF-8 text")
    else
      val versionedId = s"semantic-v1:${doc.documentId}:$hash"
      val textId = Storage.sha256(ujson.write(ujson.Arr(doc.index.indexName, versionedId)))
      for
        key <- ObjectKey.versioned(ObjectZone.SemanticContext, runId, "text", s"$textId.txt")
        metadata = VectorMetadata(
          versionedId,
          doc.index.documentType,
          doc.source.dataset,
          key,
          hash,
          model.version,
          runId,
          doc.researcherId,
          doc.window,
          doc.topicId,
          doc.institutionId,
          doc.communityId
        )
        _ <- VectorMetadata.validate(doc.index, metadata)
      yield SourceDocument(metadata, doc.text, doc.source)

  private def loadManifest(
      key: ObjectKey,
      model: EmbeddingModelSpec
  ): StorageResult[(Manifest, Vector[(VectorIndex, VectorMetadata)])] =
    for
      bytes <- requiredObject(key, maxManifestBytes)
      manifest <- decoded[Manifest](bytes, "embedding-manifest")
      expected <- ObjectKey.versioned(
        ObjectZone.SemanticContext,
        manifest.runId,
        "embedding-work",
        s"${Storage.sha256(bytes)}.json"
      )
      _ <-
        if key == expected && model == manifest.model && manifest.documents.nonEmpty &&
          manifest.duplicates >= 0 && manifest.documents.size.toLong + manifest.duplicates <= maxEntries
        then Right(())
        else Storage.invalid("embedding-manifest", "manifest key, limits, or model mismatch")
      entries <- Storage.fold(manifest.documents, Vector.empty[(VectorIndex, VectorMetadata)]) {
        (all, fields) =>
          for
            data <- VectorMetadata.parse(fields)
            index <- VectorIndex.values
              .find(_.documentType == data.documentType)
              .toRight(StorageFailure(FailureKind.Invalid, "embedding-manifest", "unknown index"))
            _ <-
              if data.runId == manifest.runId && data.modelVersion == model.version &&
                data.documentId.startsWith("semantic-v1:") && data.documentId.endsWith(
                  s":${data.textSha256}"
                )
              then Right(())
              else Storage.invalid("embedding-manifest", "invalid work item provenance")
          yield all :+ (index -> data)
      }
      keys = entries.map(entry => identity(entry._2))
      _ <-
        if keys == keys.distinct.sorted then Right(())
        else Storage.invalid("embedding-manifest", "unordered or duplicate vector identities")
    yield (manifest, entries)

  private def prepare(
      index: VectorIndex,
      submitted: VectorMetadata,
      config: VectorIndexConfig
  ): StorageResult[Option[Pending]] =
    val key = identity(submitted)
    val reservation = TableKey.artifact(namespace(index) + "/reservation-v1", key)
    val candidate =
      OperationalRecord(reservation, write(Reservation(submitted.fields, config.dimension)))
    def existing: StorageResult[OperationalRecord] =
      registry
        .get(artifacts, reservation)
        .flatMap(
          _.toRight(
            StorageFailure(FailureKind.Missing, "embedding-reserve", "reservation unavailable")
          )
        )
    for
      found <- registry.get(artifacts, reservation)
      chosen <- found match
        case Some(record) => Right(record)
        case None =>
          registry.put(artifacts, candidate) match
            case Right(_) => Right(candidate)
            case Left(error) if error.kind == FailureKind.Conflict => existing
            case Left(error) => Left(error)
      value <- decoded[Reservation](Storage.bytes(chosen.json), "embedding-reserve")
      fixed <- VectorMetadata.parse(value.metadata)
      _ <-
        if identity(fixed) == key && fixed.textSha256 == submitted.textSha256 &&
          fixed.modelVersion == submitted.modelVersion && value.dimension == config.dimension &&
          immutableFilters(fixed) == immutableFilters(submitted)
        then Right(())
        else conflict("embedding-reserve", "vector identity or immutable filter metadata changed")
      cache <- ObjectKey.versioned(
        ObjectZone.SemanticContext,
        fixed.runId,
        "embedding-vectors",
        s"$key.json"
      )
      item = Pending(key, fixed, cache, Storage.sha256(chosen.json))
      expected = completion(index, item)
      completed <- registry.get(artifacts, expected.key)
      result <- completed match
        case Some(record) if record == expected => Right(None)
        case Some(_) => conflict("embedding-completion", "completion does not match reservation")
        case None => Right(Some(item))
    yield result

  private def prepareVectors(
      config: VectorIndexConfig,
      pending: Vector[Pending],
      embedder: BatchEmbedder,
      ledger: LoadLedger,
      metrics: BatchMetrics
  ): StorageResult[Vector[Embedding]] =
    for
      cached <- Storage.fold(pending, Vector.empty[(Pending, Option[Vector[Float]])]) {
        (all, item) =>
          objects.get(item.cache, maxVectorBytes).flatMap {
            case Some(bytes) => decodeVector(config, bytes).map(v => all :+ (item -> Some(v)))
            case None => Right(all :+ (item -> None))
          }
      }
      missing = cached.collect { case (item, None) => item }
      requested <- Storage.fold(missing, (Vector.empty[String], 0)) { (acc, item) =>
        val (all, total) = acc
        requiredObject(item.metadata.textKey, policy.maxTextBytes).flatMap { bytes =>
          if total + bytes.length > maxProviderInputBytes then
            Storage.invalid(
              "embedding-read-text",
              "provider input exceeds the 64 MiB run batch bound"
            )
          else if Storage.sha256(bytes) != item.metadata.textSha256 then
            conflict("embedding-read-text", "source content hash mismatch")
          else
            Try(UTF_8.newDecoder().decode(ByteBuffer.wrap(bytes)).toString).toEither.left
              .map(_ => StorageFailure(FailureKind.Invalid, "embedding-read-text", "invalid UTF-8"))
              .map(text => (all :+ text, total + bytes.length))
        }
      }
      texts = requested._1
      generated <-
        if texts.isEmpty then Right(Vector.empty)
        else request(embedder, texts, ledger, metrics, missing.map(_.key), 1)
      _ <-
        if generated.size == missing.size then Right(())
        else Storage.invalid("embedding-provider", "provider result count differs from request")
      _ <- Storage.fold(generated, ()) { (_, vector) => VectorBounds.values(config, vector) }
      written <- Storage.fold(missing.zip(generated), Map.empty[String, Vector[Float]]) {
        (all, pair) =>
          saveVector(config, pair._1, pair._2, metrics).map(v => all.updated(pair._1.key, v))
      }
    yield cached.map { (item, cachedValues) =>
      Embedding(item.metadata, cachedValues.getOrElse(written(item.key)))
    }

  private def saveVector(
      config: VectorIndexConfig,
      item: Pending,
      values: Vector[Float],
      metrics: BatchMetrics
  ): StorageResult[Vector[Float]] =
    val source = ObjectSource("embedding-vectors", item.metadata.runId, item.key)
    objectLoader.putWithOutcome(
      item.cache,
      Storage.bytes(write(values)),
      source,
      "application/json"
    ) match
      case Right((_, outcome)) =>
        if outcome == WriteOutcome.Inserted then metrics.insertedCheckpointObjects += 1
        Right(values)
      case Left(error) if error.kind == FailureKind.Conflict =>
        requiredObject(item.cache, maxVectorBytes).flatMap(decodeVector(config, _))
      case Left(error) => Left(error)

  private def request(
      embedder: BatchEmbedder,
      texts: Vector[String],
      ledger: LoadLedger,
      metrics: BatchMetrics,
      keys: Vector[String],
      attempt: Int
  ): StorageResult[Vector[Vector[Float]]] =
    metrics.providerBatches += 1
    metrics.providerTexts += texts.size
    embedder.embedMeasured(texts) match
      case Right(batch) =>
        batch.reportedInputTokens.foreach { value =>
          metrics.reportedInputTokens = Some(metrics.reportedInputTokens.getOrElse(0L) + value)
        }
        Right(batch.values)
      case Left(error) =>
        val subject = Storage.sha256(keys.mkString("\n"))
        ledger.event("embedding-provider", subject, attempt, error.kind).flatMap { _ =>
          if error.kind == FailureKind.Transient && attempt < policy.maxAttempts then
            pause(policy.baseDelay * (1L << (attempt - 1)))
            request(embedder, texts, ledger, metrics, keys, attempt + 1)
          else Left(error)
        }

  private def countingIngestion(metrics: BatchMetrics): VectorIngestion = new VectorIngestion:
    def bucketName: String = vectors.bucketName
    def createBucket(): StorageResult[WriteOutcome] = vectors.createBucket()
    def createIndex(config: VectorIndexConfig): StorageResult[WriteOutcome] =
      vectors.createIndex(config)
    def put(index: VectorIndex, rows: Vector[Embedding]): StorageResult[Unit] =
      metrics.vectorBatches += 1
      vectors.put(index, rows)

  private def completion(index: VectorIndex, item: Pending): OperationalRecord =
    OperationalRecord(
      TableKey.artifact(namespace(index) + "/complete-v1", item.key),
      ujson.write(ujson.Obj("reservationSha256" -> item.reservationHash))
    )

  private def requiredObject(key: ObjectKey, limit: Int): StorageResult[Array[Byte]] =
    objects
      .get(key, limit)
      .flatMap(
        _.toRight(
          StorageFailure(
            FailureKind.Missing,
            "embedding-object",
            "required immutable object missing"
          )
        )
      )

  private def namespace(index: VectorIndex): String =
    s"${vectors.bucketName}/${index.indexName}/embedding-batch"

object EmbeddingBatchQueue:
  /** Per-run document cap (staging and manifest replay). Each manifest entry is the metadata object
    * bounded to 2 KiB by `VectorMetadata.validate`, so 15,000 entries stay below the unchanged 32
    * MiB manifest bound (about 29.3 MiB worst case).
    */
  private[storage] val maxEntries = 15000
  private val maxEntriesText = "%,d".formatLocal(java.util.Locale.ROOT, maxEntries)
  private val maxManifestBytes = 32 * 1024 * 1024
  private val maxVectorBytes = 128 * 1024
  private val maxProviderInputBytes = 64 * 1024 * 1024

  private case class Manifest(
      runId: String,
      model: EmbeddingModelSpec,
      duplicates: Int,
      documents: Vector[Map[String, String]]
  )
  private object Manifest:
    given ReadWriter[Manifest] = macroRW

  private case class Reservation(metadata: Map[String, String], dimension: Int)
  private object Reservation:
    given ReadWriter[Reservation] = macroRW

  private case class SourceDocument(metadata: VectorMetadata, text: String, source: ObjectSource)
  private case class Pending(
      key: String,
      metadata: VectorMetadata,
      cache: ObjectKey,
      reservationHash: String
  )

  private class BatchMetrics:
    val uploaded = scala.collection.mutable.Map.empty[VectorIndex, Int].withDefaultValue(0)
    val skipped = scala.collection.mutable.Map.empty[VectorIndex, Int].withDefaultValue(0)
    var providerBatches = 0
    var providerTexts = 0
    var reportedInputTokens: Option[Long] = None
    var vectorBatches = 0
    var insertedCheckpointObjects = 0

  private def identity(metadata: VectorMetadata): String = Embedding(metadata, Vector.empty).key
  private def immutableFilters(metadata: VectorMetadata): Map[String, String] =
    metadata.fields -- Set("textKey", "runId")

  private def decoded[A: ReadWriter](bytes: Array[Byte], operation: String): StorageResult[A] =
    Try(read[A](UTF_8.newDecoder().decode(ByteBuffer.wrap(bytes)).toString)).toEither.left.map(_ =>
      StorageFailure(FailureKind.Invalid, operation, "invalid immutable JSON")
    )

  private def decodeVector(
      config: VectorIndexConfig,
      bytes: Array[Byte]
  ): StorageResult[Vector[Float]] =
    decoded[Vector[Float]](bytes, "embedding-cache").flatMap { values =>
      VectorBounds.values(config, values).map(_ => values)
    }

  private def conflict[A](operation: String, detail: String): StorageResult[A] =
    Left(StorageFailure(FailureKind.Conflict, operation, detail))
