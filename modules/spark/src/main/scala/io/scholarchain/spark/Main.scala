package io.scholarchain.spark

import java.nio.file.Paths

import io.scholarchain.core.*

/** Entry point. Local run or `spark-submit`:
  *
  * {{{
  * --hadoop-root DIR --hadoop-run TOKEN --er-root DIR --er-run TOKEN --out DIR
  * [--windows 2015-2019,2020-2024] [--nonce N] [--created-at ISO] [--code-version V]
  * [--master local[*]] [--partitions 8]
  * }}}
  *
  * Windows, policy version and community iterations default to the configuration (`graph.*`,
  * `bridge.*`, loaded from the process environment); `--windows` overrides. With no window at all
  * the run uses one window over all years of the input. `createdAt` is never the clock: it comes
  * from `--created-at` or from the entity-resolution run manifest.
  */
object Main:

  private def parseArgs(args: Array[String]): Map[String, String] =
    args.toList
      .sliding(2, 2)
      .collect { case List(k, v) if k.startsWith("--") => k.drop(2) -> v }
      .toMap

  private def parseWindows(s: String): Either[String, List[GraphWindow]] =
    val parsed = s.split(',').toList.filter(_.nonEmpty).map { t =>
      t.split('-') match
        case Array(a, b) => a.toIntOption.zip(b.toIntOption).map((x, y) => GraphWindow(x, y))
        case _ => None
    }
    if parsed.exists(_.isEmpty) then Left(s"bad --windows '$s' (expected 2015-2019,2020-2024)")
    else Right(parsed.flatten)

  def main(args: Array[String]): Unit =
    val a = parseArgs(args)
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
    val spark = Pipeline.newSession(a.getOrElse("master", "local[*]"), partitions)
    try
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
