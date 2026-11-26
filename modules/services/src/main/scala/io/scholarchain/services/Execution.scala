package io.scholarchain.services

import io.scholarchain.core.{Codec, IdKinds}
import io.scholarchain.rag.{CollaborationRequest, CollaborationResult}
import io.scholarchain.storage.{ServiceGraphRead, ServiceStateRow, StorageResult}
import java.time.Clock
import java.util.concurrent.{
  ArrayBlockingQueue,
  Callable,
  ExecutionException,
  RejectedExecutionException,
  ScheduledThreadPoolExecutor,
  ThreadPoolExecutor,
  TimeUnit,
  TimeoutException
}
import java.util.concurrent.atomic.LongAdder
import scala.util.control.NonFatal

private[services] final class Counters:
  val requests = LongAdder()
  val failures = LongAdder()
  val retries = LongAdder()
  val deadlines = LongAdder()
  val circuitsOpen = LongAdder()
  val jobsCompleted = LongAdder()
  val jobsFailed = LongAdder()

  def metrics: String = Vector(
    "requests_total" -> requests,
    "failures_total" -> failures,
    "retries_total" -> retries,
    "deadlines_total" -> deadlines,
    "circuit_rejections_total" -> circuitsOpen,
    "jobs_completed_total" -> jobsCompleted,
    "jobs_failed_total" -> jobsFailed
  ).map((name, value) => s"scholarchain_$name ${value.sum()}\n").mkString

/** Circuit state is separate per dependency. Only retryable read calls receive a second attempt. */
private[services] final class CallPolicy(timeoutMillis: Long, workers: Int, counters: Counters)
    extends AutoCloseable:
  require(timeoutMillis >= 10 && timeoutMillis <= 60000)
  require(workers >= 1 && workers <= 32)
  private val pool = ThreadPoolExecutor(
    workers,
    workers,
    0L,
    TimeUnit.MILLISECONDS,
    ArrayBlockingQueue[Runnable](workers),
    ThreadPoolExecutor.AbortPolicy()
  )
  private var failures = 0
  private var closedUntil = 0L
  private var testing = false

  private def admitted(): Boolean = synchronized {
    if closedUntil == 0L then true
    else if System.nanoTime() < closedUntil || testing then false
    else
      testing = true
      true
  }

  private def record(result: ApiResult[?]): Unit = synchronized {
    testing = false
    result match
      case Left(error) if error == ApiError.timeout || error == ApiError.downstream =>
        failures += 1
        if failures >= 3 then closedUntil = System.nanoTime() + TimeUnit.SECONDS.toNanos(10)
      case Left(error) if error == ApiError.busy =>
        if closedUntil != 0L then closedUntil = System.nanoTime() + TimeUnit.SECONDS.toNanos(1)
      case _ =>
        failures = 0
        closedUntil = 0L
  }

  def run[A](retryRead: Boolean = false)(operation: => ApiResult[A]): ApiResult[A] =
    if !admitted() then
      counters.circuitsOpen.increment()
      Left(ApiError.unavailable)
    else
      val deadline = System.nanoTime() + TimeUnit.MILLISECONDS.toNanos(timeoutMillis)
      def attempt(): ApiResult[A] =
        val remaining = deadline - System.nanoTime()
        if remaining <= 0 then Left(ApiError.timeout)
        else
          try
            val task = pool.submit(new Callable[ApiResult[A]]:
              def call(): ApiResult[A] = operation)
            try task.get(remaining, TimeUnit.NANOSECONDS)
            catch
              case _: TimeoutException =>
                task.cancel(true)
                Left(ApiError.timeout)
              case _: InterruptedException =>
                task.cancel(true)
                Thread.currentThread().interrupt()
                Left(ApiError.unavailable)
              case _: ExecutionException => Left(ApiError.downstream)
          catch case _: RejectedExecutionException => Left(ApiError.busy)

      val first = attempt()
      val result =
        if retryRead && first == Left(ApiError.downstream) && System.nanoTime() < deadline then
          counters.retries.increment()
          attempt()
        else first
      if result == Left(ApiError.timeout) then counters.deadlines.increment()
      record(result)
      result

  def close(): Unit =
    pool.shutdownNow()
    ()

private[services] final class JobEngine(
    repository: JobRepository,
    runWorkflow: CollaborationRequest => StorageResult[CollaborationResult],
    policy: CallPolicy,
    timeoutMillis: Long,
    counters: Counters,
    clock: Clock = Clock.systemUTC()
):
  private val maxAttempts = 3
  private val leaseMillis = timeoutMillis * 2 + 5000

  private def stamp: String = clock.instant().toString

  def submit(caller: Principal, key: Option[String], input: QueryInput): ApiResult[Job] =
    repository.submit(caller.id, key, input, clock.millis())

  def status(caller: Principal, queryId: String): ApiResult[Job] =
    repository.status(caller.id, queryId)

  def runSynchronously(caller: Principal, job: Job): ApiResult[Job] =
    val deadline = System.nanoTime() + TimeUnit.MILLISECONDS.toNanos(timeoutMillis)
    def await(): ApiResult[Job] =
      repository.status(caller.id, job.queryId).flatMap { current =>
        current.stage match
          case JobStage.Succeeded => Right(current)
          case JobStage.Failed => Left(current.failure.getOrElse(ApiError.downstream))
          case _ if System.nanoTime() >= deadline => Left(ApiError.timeout)
          case _ =>
            try
              Thread.sleep(10)
              await()
            catch
              case _: InterruptedException =>
                Thread.currentThread().interrupt()
                Left(ApiError.unavailable)
      }
    execute(job.queryId).flatMap(_ => await())

  def execute(queryId: String): ApiResult[Unit] =
    repository.find(queryId).flatMap { current =>
      if !current.row.dueEpochMillis.exists(_ <= clock.millis()) then Right(())
      else if current.job.attempt >= maxAttempts then finish(current, Left(ApiError.timeout))
      else
        val acceptedUntil = clock.millis() + leaseMillis
        val claimed = current.job.copy(
          stage = JobStage.Running,
          updatedAt = stamp,
          attempt = current.job.attempt + 1
        )
        repository.update(current, claimed, Some(acceptedUntil)).flatMap {
          case false => Right(())
          case true =>
            val lease = StoredJob(
              ServiceStateRow(current.row.id, current.row.revision + 1, "", Some(acceptedUntil)),
              claimed
            )
            val result = policy.run() {
              runWorkflow(claimed.request).left.map(ApiError.backend)
            }
            // Fenced before publishing. If a process crashed, a future worker owns the next revision.
            if Thread.currentThread().isInterrupted then Left(ApiError.timeout)
            else
              repository.find(queryId).flatMap { live =>
                if live.row.revision != lease.row.revision || clock.millis() >= acceptedUntil then
                  Right(())
                else
                  val stored = result.flatMap(r => repository.persistEvidence(claimed.owner, r))
                  if Thread.currentThread().isInterrupted then Left(ApiError.timeout)
                  else finish(lease, stored)
              }
        }
    }

  def poll(commands: CallPolicy): Unit =
    commands
      .run(true)(repository.pending(clock.millis(), 8))
      .foreach(_.foreach(id => commands.run()(execute(id))))

  private def finish(current: StoredJob, result: ApiResult[Finished]): ApiResult[Unit] =
    val job = current.job
    val done = result match
      case Right(value) =>
        job.copy(
          question = "",
          stage = JobStage.Succeeded,
          updatedAt = stamp,
          finished = Some(value)
        )
      case Left(error) =>
        job.copy(question = "", stage = JobStage.Failed, updatedAt = stamp, failure = Some(error))
    repository.update(current, done, None).map { committed =>
      if committed then
        if result.isRight then counters.jobsCompleted.increment()
        else counters.jobsFailed.increment()
    }

private[services] final class JobPoller(engine: JobEngine, commands: CallPolicy)
    extends AutoCloseable:
  private val scheduler = ScheduledThreadPoolExecutor(1)
  scheduler.scheduleWithFixedDelay(
    new Runnable:
      def run(): Unit = try engine.poll(commands)
      catch case NonFatal(_) => (),
    0L,
    100L,
    TimeUnit.MILLISECONDS
  )
  def ready: Boolean = !scheduler.isShutdown
  def close(): Unit =
    scheduler.shutdownNow()
    ()

private[services] final class ReadService(
    repository: JobRepository,
    graph: ServiceGraphRead,
    signer: CursorSigner,
    policy: CallPolicy
):
  def evidence(caller: Principal, evidenceId: String): ApiResult[ujson.Value] =
    if !IdKinds.Evidence.isValid(evidenceId) then Left(ApiError.invalid)
    else
      policy.run(true)(repository.evidence(caller.id, evidenceId).map { item =>
        val value = ujson.read(Codec.write(item))
        value("sourceRecordId") = ujson.Str(item.provenance.sourceRecordId)
        value("sourceDataset") = ujson.Str(item.provenance.sourceDataset)
        value("snapshot") = ujson.Str(item.provenance.sourceSnapshot)
        value("score") = ujson.Null
        value
      })

  def explain(caller: Principal, queryId: String): ApiResult[ujson.Value] =
    policy.run(true)(repository.explain(caller.id, queryId))

  def node(nodeId: String): ApiResult[ujson.Value] =
    policy.run(true) {
      graph
        .node(nodeId)
        .left
        .map(ApiError.backend)
        .flatMap(_.toRight(ApiError.missing))
        .map(node => ujson.read(Codec.write(node)))
    }

  def neighbors(caller: Principal, nodeId: String, request: Neighborhood): ApiResult[ujson.Value] =
    val scope = request.scope(caller.id, nodeId)
    for
      after <- signer.decode(scope, request.cursor)
      rows <- policy.run(true) {
        graph
          .neighbors(nodeId, request.direction, request.depth, request.edges, request.limit, after)
          .left
          .map(ApiError.backend)
      }
      _ <- Either.cond(
        rows.size <= request.limit && rows.map(_.edgeId) == rows.map(_.edgeId).distinct.sorted &&
          rows.forall(r =>
            after.forall(_ < r.edgeId) && r.distance >= 1 && r.distance <= request.depth &&
              request.edges.contains(r.edgeType)
          ),
        (),
        ApiError.downstream
      )
    yield ujson.Obj(
      "nodeId" -> nodeId,
      "neighbors" -> ujson.Arr.from(
        rows.map(row =>
          ujson.Obj(
            "edgeId" -> row.edgeId,
            "nodeId" -> row.nodeId,
            "edgeType" -> row.edgeType.label,
            "distance" -> row.distance
          )
        )
      ),
      "nextCursor" -> rows.lastOption
        .filter(_ => rows.size == request.limit)
        .fold[ujson.Value](ujson.Null)(row => ujson.Str(signer.encode(scope, row.edgeId)))
    )
