package io.scholarchain.spark

import java.nio.file.Paths

import io.scholarchain.core.*

/** Entry point. Local run or `spark-submit`:
  *
  * {{{
  * --hadoop-root DIR --hadoop-run TOKEN --er-root DIR --er-run TOKEN --out DIR
  * [--windows 2015-2019,2020-2024] [--nonce N] [--created-at ISO] [--code-version V]
  * [--master local[*]] [--partitions 8] [--checkpoint-dir hdfs://namenode:8020/path]
  * }}}
  *
  * `--checkpoint-dir` is the reliable checkpoint directory (`SparkContext.setCheckpointDir`). It is
  * required for a `yarn` master and must then be an `hdfs://host[:port]/path` URI: executors on
  * other nodes write the checkpoint files and the driver reads them back, so a driver-local
  * directory is not shared. With any other master it is optional; without it the stage uses a
  * driver-local temporary directory.
  *
  * Windows, policy version and community iterations default to the configuration (`graph.*`,
  * `bridge.*`, loaded from the process environment); `--windows` overrides. With no window at all
  * the run uses one window over all years of the input. `createdAt` is never the clock: it comes
  * from `--created-at` or from the entity-resolution run manifest.
  */
object Main:

  /** Strict `--key value` pairs. A word that is not `--key`, a key without a value, or a repeated
    * key is a usage error (the old `sliding(2, 2)` pairing silently shifted on a stray word).
    */
  private[spark] def parseArgs(args: Array[String]): Either[String, Map[String, String]] =
    @annotation.tailrec
    def go(rest: List[String], acc: Map[String, String]): Either[String, Map[String, String]] =
      rest match
        case Nil => Right(acc)
        case k :: _ if !k.startsWith("--") || k.length <= 2 => Left(s"unexpected argument '$k'")
        case k :: Nil => Left(s"missing value for $k")
        case k :: v :: _ if v.startsWith("--") => Left(s"missing value for $k")
        case k :: _ if acc.contains(k.drop(2)) => Left(s"repeated option $k")
        case k :: v :: tail => go(tail, acc.updated(k.drop(2), v))
    go(args.toList, Map.empty)

  private[spark] def isYarnMaster(master: String): Boolean =
    master.trim.toLowerCase(java.util.Locale.ROOT).startsWith("yarn")

  /** The checkpoint directory to set, if any. A `yarn` master requires an `hdfs://host[:port]/path`
    * URI; any other master accepts a given value and otherwise falls back to a driver-local temp
    * directory (see `Pipeline`).
    */
  private[spark] def checkpointDirFor(
      master: String,
      requested: Option[String]
  ): Either[String, Option[String]] =
    if !isYarnMaster(master) then Right(requested)
    else
      requested match
        case None =>
          Left("--checkpoint-dir hdfs://host[:port]/path is required with a yarn master")
        case Some(d) =>
          val uri = scala.util.Try(new java.net.URI(d)).toOption
          def part(f: java.net.URI => String) = uri.flatMap(u => Option(f(u))).filter(_.nonEmpty)
          val scheme = part(_.getScheme).map(_.toLowerCase(java.util.Locale.ROOT))
          val ok = scheme.contains("hdfs") && part(_.getHost).nonEmpty &&
            part(_.getPath).exists(_ != "/")
          if ok then Right(Some(d))
          else
            Left(s"--checkpoint-dir '$d' must be an hdfs://host[:port]/path URI with a yarn master")

  private def usageError(msg: String): Nothing =
    System.err.println(s"usage error: $msg")
    sys.exit(64)

  private def parseWindows(s: String): Either[String, List[GraphWindow]] =
    val parsed = s.split(',').toList.filter(_.nonEmpty).map { t =>
      t.split('-') match
        case Array(a, b) => a.toIntOption.zip(b.toIntOption).map((x, y) => GraphWindow(x, y))
        case _ => None
    }
    if parsed.exists(_.isEmpty) then Left(s"bad --windows '$s' (expected 2015-2019,2020-2024)")
    else Right(parsed.flatten)

  def main(args: Array[String]): Unit =
    val a = parseArgs(args).fold(usageError, identity)
    val master = a.getOrElse("master", "local[*]")
    val checkpointDir =
      checkpointDirFor(master, a.get("checkpoint-dir")).fold(usageError, identity)
    def need(k: String): String = a.getOrElse(k, sys.error(s"missing --$k"))
    val loaded = ConfigLoader.loadFromProcess()
    val cfg = loaded.toOption
    val windows = a.get("windows") match
      case Some(s) => parseWindows(s).fold(e => sys.error(e), identity)
      case None => cfg.map(_.config.graph.windows).getOrElse(Nil)
    val policy = cfg.map(_.config.graph.policyVersion).getOrElse("graph-policy-v1")
    val iters = cfg.map(_.config.bridge.communityMaxIterations).getOrElse(10)
    val partitions = a.get("partitions").flatMap(_.toIntOption).getOrElse(8)
    val params = Params(windows, policy, iters, partitions = partitions)
    val configHash = Hashing.sha256Hex(
      s"${cfg.map(_.configHash).getOrElse("noconfig")}|$policy|$iters|${windows.mkString(",")}|${params.maxHops}|${params.repWorks}|${params.maxPathPairs}|$BridgeNote"
        .getBytes("UTF-8")
    )
    val spark = Pipeline.newSession(master, partitions)
    try
      checkpointDir.foreach(spark.sparkContext.setCheckpointDir)
      val in = InputRuns(
        Paths.get(need("hadoop-root")),
        need("hadoop-run"),
        Paths.get(need("er-root")),
        need("er-run")
      )
      Pipeline.run(
        spark,
        in,
        Paths.get(need("out")),
        params,
        a.getOrElse("nonce", "phase6"),
        configHash,
        a.get("created-at"),
        a.getOrElse("code-version", Pipeline.CodeVersion)
      ) match
        case Left(e) =>
          System.err.println(s"FAILED: $e")
          sys.exit(2)
        case Right(r) =>
          println(
            ujson.write(
              ujson.Obj(
                "runId" -> r.runId,
                "counters" -> ujson.Obj.from(
                  r.counters.toList.map((k, v) => k -> ujson.Num(v.toDouble))
                ),
                "windows" -> ujson.Arr.from(r.windows),
                "temporal" -> ujson.Arr.from(r.temporal),
                "topBridges" -> ujson.Arr.from(r.topBridges),
                "invariantFailures" -> ujson.Arr.from(r.invariantFailures.map(ujson.Str(_)))
              ),
              indent = 2
            )
          )
    finally spark.stop()

  private val BridgeNote = Pipeline.BridgeMethod
