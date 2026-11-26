package io.scholarchain.services

import io.scholarchain.core.{
  AnswerResponse,
  Codec,
  EvidenceBundle,
  EvidenceItem,
  EvidenceType,
  ResearcherMetrics
}
import io.scholarchain.rag.{CollaborationRequest, CollaborationResult, RuntimeAuditKeys}
import io.scholarchain.storage.*

import java.nio.ByteBuffer
import java.nio.channels.FileChannel
import java.nio.charset.StandardCharsets.UTF_8
import java.nio.file.{Files, Path, StandardCopyOption, StandardOpenOption}
import java.time.Instant
import scala.jdk.CollectionConverters.*
import scala.util.{Try, Using}
import scala.util.control.NonFatal
import upickle.default.{ReadWriter, macroRW, read, write}

private[services] enum JobStage(val wire: String):
  case Queued extends JobStage("QUEUED")
  case Running extends JobStage("RUNNING")
  case Succeeded extends JobStage("SUCCEEDED")
  case Failed extends JobStage("FAILED")

private[services] object JobStage:
  given ReadWriter[JobStage] = upickle.default
    .readwriter[String]
    .bimap(
      _.wire,
      raw =>
        JobStage.values
          .find(_.wire == raw)
          .getOrElse(throw IllegalArgumentException("invalid job state"))
    )

private[services] final case class Finished(answer: AnswerResponse, evidenceIds: Vector[String])

private[services] object Finished:
  given ReadWriter[Finished] = upickle.default
    .readwriter[ujson.Value]
    .bimap(
      value =>
        ujson.Obj(
          "answer" -> ujson.read(Codec.write(value.answer)),
          "evidenceIds" -> ujson.Arr.from(value.evidenceIds)
        ),
      value =>
        val answer = Codec
          .parse[AnswerResponse](ujson.write(value("answer")))
          .fold(_ => throw IllegalArgumentException("invalid stored answer"), identity)
        Finished(answer, value("evidenceIds").arr.toVector.map(_.str))
    )

private[services] final case class Job(
    queryId: String,
    owner: String,
    fingerprint: String,
    question: String,
    asynchronous: Boolean,
    stage: JobStage,
    createdAt: String,
    updatedAt: String,
    attempt: Int,
    finished: Option[Finished] = None,
    failure: Option[ApiError] = None
):
  def jobId: String = "job-" + queryId.drop(4)
  def attemptId: String = s"service-$attempt"
  def request: CollaborationRequest = CollaborationRequest(queryId, attemptId, question, createdAt)

private[services] object Job:
  given ReadWriter[Job] = macroRW

private[services] final case class StoredJob(row: ServiceStateRow, job: Job)

private[services] final class JobRepository(
    store: ServiceStateStore,
    operational: OperationalLoader
):
  private def jobKey(id: String): String = "j-" + id.drop(4)
  private def evidenceKey(owner: String, id: String): String =
    "e-" + Identifiers.hash(owner + ":" + id)

  def readiness(): ApiResult[Unit] =
    store.get("ready").left.map(ApiError.backend).map(_ => ())

  def submit(owner: String, key: Option[String], input: QueryInput, now: Long): ApiResult[Job] =
    val externalKey = key.getOrElse(Identifiers.fresh())
    val id = "qry-" + Identifiers.hash(ujson.write(ujson.Arr(owner, externalKey)))
    val fingerprint = Identifiers.hash(ujson.write(ujson.Arr(input.question, input.asynchronous)))
    val when = Instant.ofEpochMilli(now).toString
    val newJob = Job(
      id,
      owner,
      fingerprint,
      input.question,
      input.asynchronous,
      JobStage.Queued,
      when,
      when,
      0
    )
    store
      .compareAndSet(None, ServiceStateRow(jobKey(id), 0L, write(newJob), Some(now)))
      .left
      .map(ApiError.backend)
      .flatMap {
        case true => Right(newJob)
        case false =>
          owned(owner, id).flatMap { existing =>
            Either.cond(existing.job.fingerprint == fingerprint, existing.job, ApiError.conflict)
          }
      }

  def status(owner: String, id: String): ApiResult[Job] =
    owned(owner, id).map(_.job)

  def find(id: String): ApiResult[StoredJob] =
    store
      .get(jobKey(id))
      .left
      .map(ApiError.backend)
      .flatMap(_.toRight(ApiError.missing))
      .flatMap(decode)

  private def owned(owner: String, id: String): ApiResult[StoredJob] =
    find(id).flatMap(value => Either.cond(value.job.owner == owner, value, ApiError.missing))

  def pending(now: Long, limit: Int): ApiResult[Vector[String]] =
    store.due(now, limit).left.map(ApiError.backend).flatMap { rows =>
      rows.foldLeft[ApiResult[Vector[String]]](Right(Vector.empty))((all, row) =>
        for
          queries <- all
          stored <- decode(row)
        yield queries :+ stored.job.queryId
      )
    }

  def update(expected: StoredJob, job: Job, dueAt: Option[Long]): ApiResult[Boolean] =
    store
      .compareAndSet(
        Some(expected.row.revision),
        ServiceStateRow(expected.row.id, expected.row.revision + 1, write(job), dueAt)
      )
      .left
      .map(ApiError.backend)

  def persistEvidence(owner: String, result: CollaborationResult): ApiResult[Finished] =
    result.evidence.items
      .foldLeft[ApiResult[Unit]](Right(())) { (previous, item) =>
        previous.flatMap { _ =>
          val key = evidenceKey(owner, item.evidenceId)
          store
            .compareAndSet(None, ServiceStateRow(key, 0L, canonicalEvidence(item), None))
            .left
            .map(ApiError.backend)
            .flatMap {
              case true => Right(())
              case false =>
                evidence(owner, item.evidenceId).flatMap(stored =>
                  Either.cond(
                    canonicalEvidence(stored) == canonicalEvidence(item),
                    (),
                    ApiError.conflict
                  )
                )
            }
        }
      }
      .map(_ => Finished(result.answer, result.evidence.items.map(_.evidenceId)))

  def evidence(owner: String, id: String): ApiResult[EvidenceItem] =
    store
      .get(evidenceKey(owner, id))
      .left
      .map(ApiError.backend)
      .flatMap(_.toRight(ApiError.missing))
      .flatMap(row =>
        Try {
          val stable = ujson.read(row.json)
          // The Phase 9 wire record requires a number; this is never sent as a public score.
          stable("score") = ujson.Num(0.0)
          ujson.write(stable)
        }.toOption
          .flatMap(json => Codec.parse[EvidenceItem](json).toOption)
          .filter(_.evidenceId == id)
          .toRight(ApiError.downstream)
      )

  def explain(owner: String, id: String): ApiResult[ujson.Value] =
    for
      found <- owned(owner, id)
      _ <- Either.cond(found.job.stage == JobStage.Succeeded, (), ApiError.conflict)
      record <- operational
        .get(
          OperationalTable.QuerySession,
          TableKey.querySession(id, "runtime-v1-" + found.job.attemptId)
        )
        .left
        .map(ApiError.backend)
        .flatMap(_.toRight(ApiError.missing))
      audit <- Try(ujson.read(record.json)).toEither.left.map(_ => ApiError.downstream)
      finished <- found.job.finished.toRight(ApiError.downstream)
      bundleKey <- explainBundleKey(audit, finished.answer.evidenceBundleId, found.job.attemptId)
      bundleRecord <- operational
        .get(
          OperationalTable.EvidenceBundle,
          bundleKey
        )
        .left
        .map(ApiError.backend)
        .flatMap(_.toRight(ApiError.downstream))
      bundle <- Codec.parse[EvidenceBundle](bundleRecord.json).left.map(_ => ApiError.downstream)
      explained <- Try {
        require(
          bundle.queryId == id && bundle.bundleId == finished.answer.evidenceBundleId &&
            bundle.bundleId == audit("bundleId").str &&
            bundle.items.map(_.evidenceId) == finished.evidenceIds &&
            AnswerResponse.validateAgainst(finished.answer, bundle).isEmpty
        )
        require(audit("stages").arr.nonEmpty && audit("stages").arr.forall(_.str.nonEmpty))
        val keys = Vector(
          "schemaVersion",
          "plan",
          "stages",
          "resolvedResearcherIds",
          "graphRunId",
          "bundleId",
          "evidenceIds",
          "metricVersions",
          "modelId",
          "promptVersion",
          "inputTokens",
          "outputTokens",
          "synthesisAttempts",
          "latencyMillis",
          "verification",
          "outcome",
          "answerHash"
        )
        val result = ujson.Obj.from(keys.flatMap(key => audit.obj.get(key).map(key -> _)))
        result("queryId") = ujson.Str(id)
        result("scoreComponents") = ujson.Arr.from(bundle.items.flatMap(components))
        result
      }.toEither.left.map(_ => ApiError.downstream)
    yield explained

  private def explainBundleKey(
      audit: ujson.Value,
      bundleId: String,
      attemptId: String
  ): ApiResult[TableKey] =
    audit.objOpt.toRight(ApiError.downstream).flatMap { fields =>
      fields.get("bundleKeyVersion") match
        case None => Right(TableKey.evidenceBundle(bundleId))
        case Some(ujson.Num(version)) if version == RuntimeAuditKeys.bundleKeyVersion =>
          Right(RuntimeAuditKeys.evidenceBundle(bundleId, attemptId))
        case _ => Left(ApiError.downstream)
    }

  private def canonicalEvidence(item: EvidenceItem): String =
    val value = ujson.read(Codec.write(item))
    value.obj.remove("score")
    ujson.write(value)

  private def components(item: EvidenceItem): Option[ujson.Value] = item.evidenceType match
    case EvidenceType.TextChunk if item.sourceUri.startsWith("s3-object:") =>
      Some(ujson.Obj("evidenceId" -> item.evidenceId, "vectorDistance" -> item.score))
    case EvidenceType.ResearcherMetric =>
      item.text.flatMap(Codec.parse[ResearcherMetrics](_).toOption).map { metric =>
        val fields = ujson.Obj(
          "evidenceId" -> item.evidenceId,
          "publicationCount" -> metric.publicationCount.toString,
          "distinctCoauthorCount" -> metric.distinctCoauthorCount.toString,
          "totalCoauthorOccurrences" -> metric.totalCoauthorOccurrences.toString,
          "averageCoauthorsPerPaper" -> metric.averageCoauthorsPerPaper,
          "maximumCoauthorsOnOnePaper" -> metric.maximumCoauthorsOnOnePaper.toString,
          "weightedDegree" -> metric.weightedDegree,
          "bridgeScore" -> metric.bridgeScore.fold[ujson.Value](ujson.Null)(n => ujson.Num(n)),
          "bridgeMethod" -> metric.bridgeMethod
            .fold[ujson.Value](ujson.Null)(name => ujson.Str(name))
        )
        fields
      }
    case _ => None

  private def decode(row: ServiceStateRow): ApiResult[StoredJob] =
    Try(read[Job](row.json)).toOption
      .filter(job => Identifiers.query(job.queryId) && jobKey(job.queryId) == row.id)
      .map(StoredJob(row, _))
      .toRight(ApiError.downstream)

/** Shared bounded fixture persistence. Independent JVMs coordinate through an OS file lock. */
private[services] final class FileStateStore(root: Path) extends ServiceStateStore:
  Files.createDirectories(root)
  private val path = root.toRealPath()
  private val lock = FileStateStore.jvmLocks.computeIfAbsent(path, _ => Object())
  private val maxBytes = 390 * 1024
  private val maxRows = 8192

  def get(id: String): StorageResult[Option[ServiceStateRow]] =
    locked(readRow(file(id)))

  def compareAndSet(expectedRevision: Option[Long], row: ServiceStateRow): StorageResult[Boolean] =
    locked {
      val target = file(row.id)
      require(row.revision == expectedRevision.fold(0L)(_ + 1))
      if readRow(target).map(_.revision) != expectedRevision then false
      else
        if expectedRevision.isEmpty then
          require(
            Using.resource(Files.list(path))(
              _.iterator().asScala.count(_.getFileName.toString.endsWith(".json"))
            ) < maxRows
          )
        val bytes = ujson
          .write(
            ujson.Obj(
              "id" -> row.id,
              "revision" -> row.revision.toString,
              "json" -> row.json,
              "due" -> row.dueEpochMillis.fold[ujson.Value](ujson.Null)(n => ujson.Str(n.toString))
            )
          )
          .getBytes(UTF_8)
        require(bytes.length <= maxBytes)
        val temporary = Files.createTempFile(path, "row-", ".tmp")
        try
          Using.resource(FileChannel.open(temporary, StandardOpenOption.WRITE)) { channel =>
            val buffer = ByteBuffer.wrap(bytes)
            while buffer.hasRemaining do channel.write(buffer)
            channel.force(true)
          }
          Files.move(
            temporary,
            target,
            StandardCopyOption.ATOMIC_MOVE,
            StandardCopyOption.REPLACE_EXISTING
          )
        finally Files.deleteIfExists(temporary)
        true
    }

  def due(nowEpochMillis: Long, limit: Int): StorageResult[Vector[ServiceStateRow]] =
    locked {
      require(limit > 0 && limit <= 100)
      val order =
        Ordering.by[ServiceStateRow, (Long, String)](row => (row.dueEpochMillis.get, row.id))
      val candidates = scala.collection.mutable.PriorityQueue.empty[ServiceStateRow](order)
      Using.resource(Files.list(path)) { listed =>
        val rows = listed.iterator().asScala.filter(_.getFileName.toString.endsWith(".json"))
        var seen = 0
        rows.foreach { file =>
          seen += 1
          require(seen <= maxRows)
          readRow(file).filter(_.dueEpochMillis.exists(_ <= nowEpochMillis)).foreach { row =>
            candidates.enqueue(row)
            if candidates.size > limit then candidates.dequeue()
          }
        }
      }
      candidates.dequeueAll.reverse.toVector
    }

  private def file(id: String): Path =
    require(id.matches("[a-z0-9-]{1,96}"))
    path.resolve(id + ".json")

  private def readRow(file: Path): Option[ServiceStateRow] =
    if !Files.exists(file) then None
    else
      require(Files.size(file) <= maxBytes)
      val value = ujson.read(Files.readString(file, UTF_8))
      val due = value("due") match
        case ujson.Null => None
        case n => Some(n.str.toLong)
      Some(ServiceStateRow(value("id").str, value("revision").str.toLong, value("json").str, due))

  private def locked[A](operation: => A): StorageResult[A] =
    try
      lock.synchronized {
        Using.resource(
          FileChannel
            .open(path.resolve(".lock"), StandardOpenOption.CREATE, StandardOpenOption.WRITE)
        ) { channel =>
          Using.resource(channel.lock())(_ => Right(operation))
        }
      }
    catch
      case NonFatal(_) =>
        Left(
          StorageFailure(
            FailureKind.Transient,
            "service-local-state",
            "fixture state is unavailable"
          )
        )

private object FileStateStore:
  val jvmLocks = java.util.concurrent.ConcurrentHashMap[Path, Object]()

private[services] final class FileOperationalStore(state: ServiceStateStore)
    extends OperationalStore:
  def put(table: OperationalTable, record: OperationalRecord): StorageResult[WriteOutcome] =
    val id = key(table, record.key)
    state.compareAndSet(None, ServiceStateRow(id, 0L, record.json, None)).flatMap {
      case true => Right(WriteOutcome.Inserted)
      case false =>
        state.get(id).flatMap {
          case Some(row) if row.json == record.json => Right(WriteOutcome.AlreadyPresent)
          case _ =>
            Left(
              StorageFailure(FailureKind.Conflict, "service-local-operational", "record conflicts")
            )
        }
    }

  def get(table: OperationalTable, record: TableKey): StorageResult[Option[OperationalRecord]] =
    state.get(key(table, record)).map(_.map(row => OperationalRecord(record, row.json)))

  private def key(table: OperationalTable, record: TableKey): String =
    "o-" + Identifiers.hash(write(ujson.Arr(table.configName, record.partition, record.sort)))
