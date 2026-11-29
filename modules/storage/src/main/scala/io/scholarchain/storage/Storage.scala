package io.scholarchain.storage

import io.scholarchain.core.{Codec, IdKinds, RunManifest}

import java.nio.charset.StandardCharsets.UTF_8
import java.security.MessageDigest

enum FailureKind:
  case Invalid, Conflict, Missing, Transient, Rejected

final case class StorageFailure(kind: FailureKind, operation: String, detail: String)
type StorageResult[A] = Either[StorageFailure, A]

enum WriteOutcome:
  case Inserted, AlreadyPresent

private[storage] object Storage:
  def bytes(text: String): Array[Byte] = text.getBytes(UTF_8)

  def sha256(bytes: Array[Byte]): String =
    java.util.HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(bytes))

  def sha256(text: String): String = sha256(bytes(text))

  /** A byte bound for messages: whole MiB when exact, otherwise bytes. */
  def byteBound(bytes: Int): String =
    if bytes > 0 && bytes % (1024 * 1024) == 0 then s"${bytes / (1024 * 1024)} MiB"
    else s"$bytes bytes"

  def invalid[A](operation: String, detail: String): StorageResult[A] =
    Left(StorageFailure(FailureKind.Invalid, operation, detail))

  def fold[A, B](items: Iterable[A], zero: B)(step: (B, A) => StorageResult[B]): StorageResult[B] =
    val it = items.iterator
    var state: StorageResult[B] = Right(zero)
    while it.hasNext && state.isRight do
      val item = it.next()
      state = state.flatMap(value => step(value, item))
    state

enum ObjectZone(val prefix: String):
  case Raw extends ObjectZone("raw")
  case Curated extends ObjectZone("curated")
  case Graph extends ObjectZone("graph")
  case SemanticContext extends ObjectZone("semantic-context")
  case Reports extends ObjectZone("reports")
  case Logs extends ObjectZone("logs")

final case class ObjectKey private (value: String)

object ObjectKey:
  private val segment = "[A-Za-z0-9][A-Za-z0-9_.:-]{0,159}".r

  def versioned(zone: ObjectZone, runId: String, path: String*): StorageResult[ObjectKey] =
    if !IdKinds.Run.isValid(runId) || path.isEmpty || !path.forall(segment.matches) then
      Storage.invalid("object-key", "expected a canonical run ID and safe path segments")
    else parse((Seq(zone.prefix, "v1", runId) ++ path).mkString("/"))

  def parse(value: String): StorageResult[ObjectKey] =
    val parts = value.split("/", -1)
    if parts.length < 4 || Storage.bytes(value).length > 1024 ||
      !ObjectZone.values.exists(_.prefix == parts(0)) || parts(1) != "v1" ||
      !IdKinds.Run.isValid(parts(2)) || !parts.drop(3).forall(segment.matches)
    then Storage.invalid("object-key", "invalid versioned object key")
    else Right(ObjectKey(value))

final case class ObjectSource(dataset: String, snapshot: String, recordId: String):
  private[storage] def encoded: String =
    val json = ujson.write(ujson.Arr(dataset, snapshot, recordId))
    java.util.Base64.getUrlEncoder.withoutPadding().encodeToString(Storage.bytes(json))

final case class StoredObject(key: ObjectKey, sha256: String, byteCount: Int, source: ObjectSource)

/** An immutable object interface. Success confirms either insertion or an identical prior object.
  */
trait ObjectStore:
  def put(
      key: ObjectKey,
      payload: Array[Byte],
      source: ObjectSource,
      contentType: String
  ): StorageResult[WriteOutcome]

  def get(key: ObjectKey, maxBytes: Int): StorageResult[Option[Array[Byte]]]

final class ObjectLoader(store: ObjectStore):
  def put(
      key: ObjectKey,
      payload: Array[Byte],
      source: ObjectSource,
      contentType: String
  ): StorageResult[StoredObject] =
    putWithOutcome(key, payload, source, contentType).map(_._1)

  private[storage] def putWithOutcome(
      key: ObjectKey,
      payload: Array[Byte],
      source: ObjectSource,
      contentType: String
  ): StorageResult[(StoredObject, WriteOutcome)] =
    if source.dataset.isBlank || source.snapshot.isBlank || source.recordId.isBlank ||
      source.encoded.length > 1024 || contentType.isBlank
    then Storage.invalid("object-put", "invalid or oversized source reference or content type")
    else
      store
        .put(key, payload, source, contentType)
        .map(outcome =>
          (StoredObject(key, Storage.sha256(payload), payload.length, source), outcome)
        )

  def putRunManifest(zone: ObjectZone, manifest: RunManifest): StorageResult[StoredObject] =
    val json = Codec.write(manifest)
    for
      validated <- Codec
        .parse[RunManifest](json)
        .left
        .map(_ => StorageFailure(FailureKind.Invalid, "run-manifest", "invalid core run manifest"))
      key <- ObjectKey.versioned(zone, validated.runId, "run-manifest.json")
      stored <- put(
        key,
        Storage.bytes(json),
        ObjectSource("pipeline-runs", validated.runId, validated.runId),
        "application/json"
      )
    yield stored

enum OperationalTable(val configName: String, val allowsTtl: Boolean):
  case RunLedger extends OperationalTable("RunLedger", false)
  case EntityLinkCache extends OperationalTable("EntityLinkCache", true)
  case QuerySession extends OperationalTable("QuerySession", false)
  case EvidenceBundle extends OperationalTable("EvidenceBundle", false)
  case ArtifactRegistry extends OperationalTable("ArtifactRegistry", false)

final case class TableKey(partition: String, sort: String)

object TableKey:
  def run(runId: String): TableKey = TableKey(runId, "manifest")
  def event(runId: String, eventId: String): TableKey = TableKey(runId, s"event#$eventId")
  def entityLink(policyVersion: String, candidateId: String): TableKey =
    TableKey(candidateId, policyVersion)
  def querySession(sessionId: String, recordId: String): TableKey = TableKey(sessionId, recordId)
  def evidenceBundle(bundleId: String): TableKey = TableKey(bundleId, "bundle")
  def artifact(namespace: String, artifactId: String): TableKey = TableKey(namespace, artifactId)

final case class OperationalRecord(
    key: TableKey,
    json: String,
    expiresAtEpochSeconds: Option[Long] = None
)

trait OperationalStore:
  def put(table: OperationalTable, record: OperationalRecord): StorageResult[WriteOutcome]
  def get(table: OperationalTable, key: TableKey): StorageResult[Option[OperationalRecord]]

final class OperationalLoader(store: OperationalStore):
  def put(table: OperationalTable, record: OperationalRecord): StorageResult[WriteOutcome] =
    val key = record.key
    if !validKey(key) then Storage.invalid("operational-put", "invalid partition or sort key")
    else if record.expiresAtEpochSeconds.exists(at => at <= 0 || !table.allowsTtl) then
      Storage.invalid("operational-put", "TTL is only allowed for disposable cache records")
    else if Storage.bytes(record.json).length > 380 * 1024 then
      Storage.invalid("operational-put", "record exceeds the local 380 KiB payload limit")
    else
      scala.util.Try(ujson.read(record.json)).toOption match
        case Some(_: ujson.Obj) => store.put(table, record)
        case _ => Storage.invalid("operational-put", "expected a JSON object")

  def get(table: OperationalTable, key: TableKey): StorageResult[Option[OperationalRecord]] =
    if validKey(key) then store.get(table, key)
    else Storage.invalid("operational-get", "invalid partition or sort key")

  private def validKey(key: TableKey): Boolean =
    key.partition.nonEmpty && Storage.bytes(key.partition).length <= 2048 &&
      key.sort.nonEmpty && Storage.bytes(key.sort).length <= 1024

/** Audit keys are reproducible across identical retries. No service error payloads enter the
  * ledger.
  */
final class LoadLedger(store: OperationalLoader, runId: String):
  def event(
      operation: String,
      subject: String,
      attempt: Int,
      kind: FailureKind
  ): StorageResult[Unit] =
    if !IdKinds.Run.isValid(runId) then Storage.invalid("load-ledger", "invalid run ID")
    else
      val json = ujson.write(
        ujson.Obj(
          "operation" -> operation,
          "subject" -> subject,
          "attempt" -> attempt,
          "kind" -> kind.toString
        )
      )
      store
        .put(
          OperationalTable.RunLedger,
          OperationalRecord(TableKey.event(runId, Storage.sha256(json)), json)
        )
        .map(_ => ())

  def audited[A](operation: String, subject: String)(
      action: => StorageResult[A]
  ): StorageResult[A] =
    action.left.flatMap(error => event(operation, subject, 1, error.kind).flatMap(_ => Left(error)))
