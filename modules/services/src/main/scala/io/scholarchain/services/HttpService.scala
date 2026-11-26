package io.scholarchain.services

import com.sun.net.httpserver.{HttpExchange, HttpServer}
import io.scholarchain.core.Codec
import java.net.{InetSocketAddress, URLDecoder}
import java.nio.ByteBuffer
import java.nio.charset.StandardCharsets.UTF_8
import java.util.concurrent.{ArrayBlockingQueue, Semaphore, ThreadPoolExecutor, TimeUnit}
import scala.util.Try
import scala.util.control.NonFatal

private[services] final case class Reply(
    status: Int,
    body: ujson.Value,
    location: Option[String] = None
)

private[services] final class Routes(
    role: Role,
    auth: Authorizer,
    engine: JobEngine,
    commandPolicy: CallPolicy,
    reads: ReadService,
    readiness: () => ApiResult[Unit],
    counters: Counters
):
  private val maxBody = 8192

  def dispatch(exchange: HttpExchange): ApiResult[Reply] =
    for
      path <- segments(exchange.getRequestURI.getRawPath)
      reply <- handle(exchange, path)
    yield reply

  private def handle(exchange: HttpExchange, path: Vector[String]): ApiResult[Reply] =
    val method = exchange.getRequestMethod
    (method, path) match
      case ("GET", Vector("healthz")) => Right(Reply(200, ujson.Obj("status" -> "live")))
      case ("GET", Vector("readyz")) =>
        readiness().left
          .map(_ => ApiError.unavailable)
          .map(_ => Reply(200, ujson.Obj("status" -> "ready")))
      case ("POST", Vector("v1", "query")) if role == Role.Query =>
        for
          caller <- authenticate(exchange, Access.Submit)
          value <- json(exchange)
          input <- QueryInput.read(value, header(exchange, "Prefer").contains("respond-async"))
          key <- idempotency(exchange)
          reply <- commandPolicy.run() {
            engine.submit(caller, key, input).flatMap { job =>
              if input.asynchronous then Right(accepted(job))
              else engine.runSynchronously(caller, job).map(answer)
            }
          }
        yield reply
      case ("GET", Vector("v1", "jobs", id)) if role == Role.Jobs =>
        for
          caller <- authenticate(exchange, Access.Jobs)
          key <- queryFromJob(id)
          status <- commandPolicy.run(true)(engine.status(caller, key))
        yield Reply(200, jobStatus(status))
      case ("GET", Vector("v1", "jobs", id, "result")) if role == Role.Jobs =>
        for
          caller <- authenticate(exchange, Access.Jobs)
          key <- queryFromJob(id)
          job <- commandPolicy.run(true)(engine.status(caller, key))
          reply <- job.stage match
            case JobStage.Succeeded => Right(answer(job))
            case JobStage.Failed => Left(job.failure.getOrElse(ApiError.downstream))
            case _ => Right(Reply(202, jobStatus(job), Some("/v1/jobs/" + job.jobId)))
        yield reply
      case ("GET", Vector("v1", "evidence", id)) if role == Role.Read =>
        authenticate(exchange, Access.Read).flatMap(reads.evidence(_, id)).map(Reply(200, _))
      case ("GET", Vector("v1", "explain", id)) if role == Role.Read =>
        for
          caller <- authenticate(exchange, Access.Read)
          _ <- Either.cond(Identifiers.query(id), (), ApiError.invalid)
          audit <- reads.explain(caller, id)
        yield Reply(200, audit)
      case ("GET", Vector("v1", "graph", "nodes", id)) if role == Role.Read =>
        authenticate(exchange, Access.Read).flatMap(_ => reads.node(id)).map(Reply(200, _))
      case ("GET", Vector("v1", "graph", "nodes", id, "neighbors")) if role == Role.Read =>
        for
          caller <- authenticate(exchange, Access.Read)
          params <- parameters(exchange.getRequestURI.getRawQuery)
          input <- Neighborhood.read(params)
          result <- reads.neighbors(caller, id, input)
        yield Reply(200, result)
      case _ => Left(ApiError.missing)

  def metrics(exchange: HttpExchange): ApiResult[String] =
    authenticate(exchange, Access.Read).map(_ => counters.metrics)

  private def authenticate(exchange: HttpExchange, access: Access): ApiResult[Principal] =
    auth.check(header(exchange, "Authorization"), access)

  private def idempotency(exchange: HttpExchange): ApiResult[Option[String]] =
    Option(exchange.getRequestHeaders.get("Idempotency-Key")) match
      case None => Right(None)
      case Some(values) =>
        val key = header(exchange, "Idempotency-Key")
        if values.size() != 1 || !key.exists(_.matches("[A-Za-z0-9][A-Za-z0-9._:-]{0,95}")) then
          Left(ApiError.invalid)
        else Right(key)

  private def queryFromJob(id: String): ApiResult[String] =
    Either.cond(Identifiers.job(id), "qry-" + id.drop(4), ApiError.invalid)

  private def header(exchange: HttpExchange, key: String): Option[String] =
    val items = exchange.getRequestHeaders.get(key)
    if items != null && items.size() == 1 then Some(items.get(0)) else None

  private def json(exchange: HttpExchange): ApiResult[ujson.Value] =
    Try {
      require(
        header(exchange, "Content-Type").exists(
          _.takeWhile(_ != ';').trim.equalsIgnoreCase("application/json")
        )
      )
      val in = exchange.getRequestBody
      val bytes = in.readNBytes(maxBody + 1)
      require(bytes.length <= maxBody)
      ujson.read(UTF_8.newDecoder().decode(ByteBuffer.wrap(bytes)).toString)
    }.toEither.left.map(_ => ApiError.invalid)

  private def decode(raw: String): String =
    URLDecoder.decode(raw.replace("+", "%2B"), UTF_8)

  private def segments(raw: String): ApiResult[Vector[String]] =
    Try {
      require(raw.startsWith("/") && raw.length <= 3072)
      val values = raw.drop(1).split("/", -1).toVector.map(decode)
      require(
        values.size <= 6 && values.forall(v =>
          v.nonEmpty && v.length <= 512 && !v.exists(Character.isISOControl)
        )
      )
      values
    }.toEither.left.map(_ => ApiError.invalid)

  private def parameters(raw: String): ApiResult[Map[String, String]] =
    Try {
      if raw == null then Map.empty
      else
        require(raw.length <= 2048)
        val pairs = raw.split("&", -1).toVector.map { part =>
          val values = part.split("=", 2)
          require(values.length == 2)
          decode(values(0)) -> decode(values(1))
        }
        require(pairs.size <= 5 && pairs.map(_._1).distinct.size == pairs.size)
        pairs.toMap
    }.toEither.left.map(_ => ApiError.invalid)

  private def accepted(job: Job): Reply =
    val statusUrl = "/v1/jobs/" + job.jobId
    Reply(
      202,
      ujson.Obj(
        "queryId" -> job.queryId,
        "jobId" -> job.jobId,
        "mode" -> "asynchronous",
        "status" -> job.stage.wire,
        "statusUrl" -> statusUrl
      ),
      Some(statusUrl)
    )

  private def answer(job: Job): Reply =
    val result = job.finished.get
    val value = ujson.read(Codec.write(result.answer))
    Reply(
      200,
      ujson.Obj(
        "queryId" -> job.queryId,
        "mode" -> (if job.asynchronous then "asynchronous" else "synchronous"),
        "answer" -> value,
        "claims" -> value("claims"),
        "links" -> ujson.Obj(
          "evidence" -> ujson.Arr.from(result.evidenceIds.map("/v1/evidence/" + _)),
          "explain" -> ("/v1/explain/" + job.queryId)
        )
      )
    )

  private def jobStatus(job: Job): ujson.Value =
    ujson.Obj(
      "jobId" -> job.jobId,
      "queryId" -> job.queryId,
      "state" -> job.stage.wire,
      "stage" -> (if job.stage == JobStage.Running then "COLLABORATION_WORKFLOW"
                  else job.stage.wire),
      "createdAt" -> job.createdAt,
      "updatedAt" -> job.updatedAt,
      "resultUrl" -> job.finished.fold[ujson.Value](ujson.Null)(_ =>
        ujson.Str(s"/v1/jobs/${job.jobId}/result")
      ),
      "error" -> job.failure.fold[ujson.Value](ujson.Null)(error =>
        ujson.Obj("error" -> error.code, "message" -> error.message, "retryable" -> error.retryable)
      )
    )

private object HttpConnectionLimits:
  // Corretto/OpenJDK 17 reads these once when initializing its HttpServer implementation.
  def install(): Unit = synchronized {
    bounded("sun.net.httpserver.maxReqTime", 2, 1, 10)
    bounded("sun.net.httpserver.maxRspTime", 65, 1, 90)
    bounded("sun.net.httpserver.timerMillis", 100, 100, 1000)
  }

  private def bounded(name: String, default: Int, min: Int, max: Int): Unit =
    val configured = Option(System.getProperty(name)).fold(default)(_.toInt)
    require(configured >= min && configured <= max, "invalid HTTP connection limit")
    System.setProperty(name, configured.toString)

private[services] final class HttpService(
    address: InetSocketAddress,
    routes: Routes,
    counters: Counters
) extends AutoCloseable:
  private val maxWorkers = 8
  private val logger = System.getLogger("scholarchain.http")
  private val slots = Semaphore(maxWorkers - 1)
  private val pool = ThreadPoolExecutor(
    maxWorkers,
    maxWorkers,
    0L,
    TimeUnit.MILLISECONDS,
    ArrayBlockingQueue[Runnable](maxWorkers),
    ThreadPoolExecutor.CallerRunsPolicy()
  )
  HttpConnectionLimits.install()
  private val server = HttpServer.create(address, 32)
  server.setExecutor(pool)
  server.createContext("/", exchange => handle(exchange))
  server.start()

  def port: Int = server.getAddress.getPort

  private def handle(exchange: HttpExchange): Unit =
    val traceId = "trace-" + Identifiers.fresh()
    val requestId = "req-" + Identifiers.fresh()
    exchange.getResponseHeaders.set("X-Trace-Id", traceId)
    exchange.getResponseHeaders.set("X-Request-Id", requestId)
    exchange.getResponseHeaders.set("Cache-Control", "no-store")
    exchange.getResponseHeaders.set("X-Content-Type-Options", "nosniff")
    counters.requests.increment()
    var status = 500
    val admitted = slots.tryAcquire()
    try
      val result =
        if !admitted then Left(ApiError.busy)
        else if exchange.getRequestMethod == "GET" && exchange.getRequestURI.getRawPath == "/metrics"
        then
          routes.metrics(exchange).map(metrics => (200, metrics, "text/plain; charset=utf-8", None))
        else
          routes
            .dispatch(exchange)
            .map(reply =>
              (reply.status, ujson.write(reply.body), "application/json", reply.location)
            )
      val (code, body, contentType, location) = result.fold(
        error =>
          (
            error.status,
            ujson.write(
              ujson.Obj(
                "error" -> error.code,
                "message" -> error.message,
                "traceId" -> traceId,
                "retryable" -> error.retryable
              )
            ),
            "application/json",
            None
          ),
        identity
      )
      status = code
      if code == 401 then exchange.getResponseHeaders.set("WWW-Authenticate", "Bearer")
      location.foreach(exchange.getResponseHeaders.set("Location", _))
      write(exchange, code, body, contentType)
    catch
      case NonFatal(_) if status == 500 =>
        try
          write(
            exchange,
            500,
            ujson.write(
              ujson.Obj(
                "error" -> ApiError.internal.code,
                "message" -> ApiError.internal.message,
                "traceId" -> traceId,
                "retryable" -> false
              )
            ),
            "application/json"
          )
        catch case NonFatal(_) => ()
      case NonFatal(_) => ()
    finally
      if admitted then slots.release()
      if status >= 400 then counters.failures.increment()
      logger.log(
        System.Logger.Level.INFO,
        s"""{"traceId":"$traceId","requestId":"$requestId","status":$status}"""
      )
      exchange.close()

  private def write(exchange: HttpExchange, code: Int, body: String, contentType: String): Unit =
    val bytes = body.getBytes(UTF_8)
    exchange.getResponseHeaders.set("Content-Type", contentType)
    exchange.sendResponseHeaders(code, bytes.length.toLong)
    exchange.getResponseBody.write(bytes)

  def close(): Unit =
    server.stop(0)
    pool.shutdownNow()
    ()
