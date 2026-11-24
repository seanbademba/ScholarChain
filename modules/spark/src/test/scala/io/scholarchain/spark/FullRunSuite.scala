package io.scholarchain.spark

/** Runs [[Main]] over real persisted inputs, only when `SCHOLARCHAIN_SPARK_ARGS` holds the command
  * line (space separated). Skipped in `sbt check`.
  */
class FullRunSuite extends munit.FunSuite:
  override val munitTimeout: scala.concurrent.duration.Duration =
    scala.concurrent.duration.Duration(20, "min")

  test("full run over real inputs (opt-in)") {
    val args = sys.env.get("SCHOLARCHAIN_SPARK_ARGS")
    assume(args.isDefined, "SCHOLARCHAIN_SPARK_ARGS not set")
    Main.main(args.get.split(' ').filter(_.nonEmpty))
  }
