package io.scholarchain.er

import java.nio.file.{Files, Paths}

import io.scholarchain.core.*

/** Parsed command line of the entity-resolution stage. */
final case class CliOptions(
    run: ErArgs,
    evaluationOut: Option[String] = None,
    reviewQueueOut: Option[String] = None,
    goldLabels: Option[String] = None
)

/** Command line entry point of the entity-resolution stage.
  *
  * {{{
  * --input-root <dir> --input-run <v1-token> --output-root <dir>
  *   [--nonce <text>] [--created-at <instant>] [--policy-file <file>]
  *   [--evaluation-out <file>] [--review-queue-out <file>] [--gold-labels <file>]
  * }}}
  *
  * Configuration comes from `ConfigLoader`; the policy numbers come from the policy file (the
  * bundled `er-policy-v1.conf` by default). No network is used and no model is called: the
  * adjudicator is the offline, always-abstaining one.
  */
object Main:

  def parse(args: List[String]): Either[String, CliOptions] =
    @annotation.tailrec
    def go(
        rest: List[String],
        in: Option[String],
        run: Option[String],
        out: Option[String],
        o: CliOptions
    ): Either[String, CliOptions] = rest match
      case Nil =>
        (in, run, out) match
          case (Some(i), Some(r), Some(p)) =>
            Right(o.copy(run = o.run.copy(inputRoot = i, inputRunToken = r, outputRoot = p)))
          case _ => Left("required: --input-root, --input-run and --output-root")
      case "--input-root" :: x :: t => go(t, Some(x), run, out, o)
      case "--input-run" :: x :: t => go(t, in, Some(x), out, o)
      case "--output-root" :: x :: t => go(t, in, run, Some(x), o)
      case "--nonce" :: x :: t => go(t, in, run, out, o.copy(run = o.run.copy(nonce = x)))
      case "--created-at" :: x :: t =>
        go(t, in, run, out, o.copy(run = o.run.copy(createdAt = Some(x))))
      case "--policy-file" :: x :: t =>
        go(t, in, run, out, o.copy(run = o.run.copy(policyFile = Some(x))))
      case "--evaluation-out" :: x :: t => go(t, in, run, out, o.copy(evaluationOut = Some(x)))
      case "--review-queue-out" :: x :: t => go(t, in, run, out, o.copy(reviewQueueOut = Some(x)))
      case "--gold-labels" :: x :: t => go(t, in, run, out, o.copy(goldLabels = Some(x)))
      case other :: _ => Left(s"unknown or incomplete argument: $other")
    go(args, None, None, None, CliOptions(ErArgs("", "", "")))

  def main(args: Array[String]): Unit =
    System.exit(execute(args.toList))

  def execute(args: List[String]): Int =
    parse(args) match
      case Left(msg) =>
        System.err.println(msg)
        64
      case Right(o) =>
        ConfigLoader.loadFromProcess() match
          case Left(errors) =>
            System.err.println(s"configuration error: ${errors.mkString("; ")}")
            65
          case Right(cfg) =>
            EntityResolution.run(o.run, cfg) match
              case Left(msg) =>
                System.err.println(s"entity resolution failed: $msg")
                1
              case Right(r) =>
                try
                  if o.evaluationOut.isDefined || o.reviewQueueOut.isDefined then
                    val gold = o.goldLabels.map(f => Files.readString(Paths.get(f)))
                    val res =
                      Evaluation.evaluate(r.inputs, r.policy, OfflineAbstainAdjudicator, gold)
                    o.evaluationOut.foreach(f =>
                      ErIo.writeLines(Paths.get(f), res.report.linesIterator.toVector)
                    )
                    o.reviewQueueOut.foreach(f =>
                      ErIo.writeLines(Paths.get(f), res.queueCsv.linesIterator.toVector)
                    )
                  println(s"run ${r.manifest.runId} complete; ${r.decisions.size} decisions")
                  0
                catch
                  case e: Evaluation.InvalidGoldLabels =>
                    System.err.println(s"invalid gold labels: ${e.getMessage}")
                    65
