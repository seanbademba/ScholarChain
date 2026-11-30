package io.scholarchain.spark

import java.io.File
import java.nio.charset.StandardCharsets
import java.nio.file.{Files, Path}
import java.util.concurrent.TimeUnit

import scala.jdk.CollectionConverters.*

import org.apache.spark.{SparkConf, SparkContext}

class CheckpointDirSuite extends munit.FunSuite:

  override val munitTimeout = scala.concurrent.duration.Duration(240, "s")

  private val hdfsDir = "hdfs://ip-10-0-0-1.ec2.internal:8020/tmp/scholarchain-ckpt"

  test("yarn master: missing --checkpoint-dir is rejected") {
    val r = Main.checkpointDirFor("yarn", None)
    assert(r.isLeft, r)
    assert(r.left.toOption.get.contains("--checkpoint-dir"))
    assert(Main.checkpointDirFor(" YARN ", None).isLeft)
  }

  test("yarn master: non-hdfs or incomplete --checkpoint-dir is rejected") {
    List(
      "file:///tmp/ckpt",
      "/tmp/ckpt",
      "s3://bucket/ckpt",
      "hdfs:///tmp/ckpt", // no host: fs.defaultFS is file:/// on the EMR submit
      "hdfs://namenode:8020",
      "hdfs://namenode:8020/",
      "hdfs ://bad uri",
      ""
    ).foreach(d => assert(Main.checkpointDirFor("yarn", Some(d)).isLeft, d))
  }

  test("yarn master: hdfs://host[:port]/path is accepted") {
    assertEquals(Main.checkpointDirFor("yarn", Some(hdfsDir)), Right(Some(hdfsDir)))
    assertEquals(
      Main.checkpointDirFor("yarn", Some("hdfs://namenode/ckpt")),
      Right(Some("hdfs://namenode/ckpt"))
    )
  }

  test("local masters keep the temp-dir fallback and accept any given dir") {
    assertEquals(Main.checkpointDirFor("local[*]", None), Right(None))
    assertEquals(Main.checkpointDirFor("local[2]", None), Right(None))
    assertEquals(Main.checkpointDirFor("local[2]", Some("file:/tmp/x")), Right(Some("file:/tmp/x")))
  }

  test("parseArgs: --checkpoint-dir is parsed; stray, missing and repeated words are errors") {
    val ok = Main.parseArgs(Array("--master", "yarn", "--checkpoint-dir", hdfsDir, "--out", "o"))
    assertEquals(
      ok,
      Right(Map("master" -> "yarn", "checkpoint-dir" -> hdfsDir, "out" -> "o"))
    )
    // the old sliding(2, 2) pairing silently shifted here and dropped --checkpoint-dir
    assert(Main.parseArgs(Array("stray", "--checkpoint-dir", hdfsDir)).isLeft)
    assert(Main.parseArgs(Array("--master", "yarn", "stray", "--checkpoint-dir", hdfsDir)).isLeft)
    assert(Main.parseArgs(Array("--checkpoint-dir")).isLeft)
    assert(Main.parseArgs(Array("--checkpoint-dir", "--master", "yarn")).isLeft)
    assert(Main.parseArgs(Array("--out", "a", "--out", "b")).isLeft)
    assertEquals(Main.parseArgs(Array.empty), Right(Map.empty[String, String]))
  }

  test("isYarnMaster classifies yarn, local and local-cluster masters") {
    assert(Main.isYarnMaster("yarn"))
    assert(!Main.isYarnMaster("local-cluster[2,1,1024]"))
    assert(!Main.isYarnMaster("local[*]"))
  }

  test(
    "local-cluster[2,1,1024]: 4 reliable checkpoint partitions written by executor JVMs, read back"
  ) {
    val work = Files.createTempDirectory("scholarchain-ckpt-cluster")
    val ckpt = work.resolve("ckpt")
    val home = work.resolve("spark-home")
    Files.createDirectories(home.resolve("jars")) // Worker requires a Spark home with jars/
    val result = work.resolve("result.txt")
    val javaBin = Path.of(System.getProperty("java.home"), "bin", "java").toString
    val jvmOpts = CheckpointClusterProbe.opens
    val cmd = (javaBin :: "-Xmx1g" :: "-Dspark.testing=true" :: s"-Dspark.test.home=$home" ::
      jvmOpts) ++ List(
      "-cp",
      System.getProperty("java.class.path"),
      "io.scholarchain.spark.CheckpointClusterProbe",
      ckpt.toUri.toString,
      result.toString
    )
    val pb = new ProcessBuilder(cmd.asJava).redirectErrorStream(true)
    pb.environment().put("SPARK_TESTING", "1")
    pb.environment().put("SPARK_SCALA_VERSION", "2.13")
    pb.redirectOutput(work.resolve("probe.log").toFile)
    val p = pb.start()
    val done = p.waitFor(200, TimeUnit.SECONDS)
    if !done then p.destroyForcibly()
    def log = new String(Files.readAllBytes(work.resolve("probe.log")), StandardCharsets.UTF_8)
    assert(done, s"probe timed out\n${log.takeRight(4000)}")
    assertEquals(p.exitValue(), 0, log.takeRight(4000))
    val lines = Files.readAllLines(result, StandardCharsets.UTF_8).asScala.toList
    val kv = lines.map(_.split('=')).collect { case Array(k, v) => k -> v }.toMap
    assertEquals(kv("checkpointed"), "true")
    assertEquals(kv("readBackSum"), (1 to 400).map(_.toLong).sum.toString)
    assertEquals(kv("readBackCount"), "400")
    assertEquals(kv("partitionFiles"), "part-00000,part-00001,part-00002,part-00003")
    // the partitions were written by executor JVMs, never by the driver JVM
    assert(kv("writerPids").split(',').forall(_.nonEmpty), kv)
    assertEquals(kv("executors"), "2")
    assert(!kv("writerPids").split(',').contains(kv("driverPid")), kv)
    // the checkpoint files exist on disk under the shared directory
    val files = Files
      .walk(ckpt)
      .iterator()
      .asScala
      .filter(f => f.getFileName.toString.matches("part-0000[0-3]"))
      .toList
    assertEquals(files.size, 4)
  }

/** Driver process of the multi-process checkpoint test: a `local-cluster[2,1,1024]` master runs one
  * master, two workers and two executor JVMs. Args: checkpoint URI, result file.
  */
object CheckpointClusterProbe:

  val opens: List[String] = List(
    "java.lang",
    "java.lang.invoke",
    "java.lang.reflect",
    "java.io",
    "java.net",
    "java.nio",
    "java.util",
    "java.util.concurrent",
    "java.util.concurrent.atomic",
    "sun.nio.ch",
    "sun.nio.cs",
    "sun.security.action",
    "sun.util.calendar"
  ).map(p => s"--add-opens=java.base/$p=ALL-UNNAMED")

  def main(args: Array[String]): Unit =
    val Array(ckpt, resultFile) = args
    val conf = new SparkConf()
      .setMaster("local-cluster[2,1,1024]")
      .setAppName("scholarchain-ckpt-probe")
      .set("spark.ui.enabled", "false")
      .set("spark.executor.extraJavaOptions", opens.mkString(" "))
      .set("spark.driver.host", "127.0.0.1")
      .set("spark.driver.bindAddress", "127.0.0.1")
    val sc = new SparkContext(conf)
    try
      // wait for both executors before running work
      val deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(90)
      while sc.getExecutorMemoryStatus.size < 3 && System.nanoTime() < deadline do Thread.sleep(200)
      require(sc.getExecutorMemoryStatus.size >= 3, "executors did not register")
      sc.setCheckpointDir(ckpt)
      val driverPid = ProcessHandle.current().pid()
      val rdd = sc
        .parallelize(1 to 400, 4)
        .mapPartitionsWithIndex { (i, it) =>
          val pid = ProcessHandle.current().pid()
          it.map(x => (i, pid, x.toLong))
        }
      rdd.checkpoint()
      rdd.count() // action: writes the reliable checkpoint from the executors
      val writers = rdd.map(_._2).distinct().collect().sorted
      val checkpointFile = rdd.getCheckpointFile.getOrElse(sys.error("no checkpoint file"))
      // read back through the reliable checkpoint (the lineage is now the checkpoint RDD)
      val readBack = rdd.map(_._3).collect()
      val dir = new File(new java.net.URI(checkpointFile))
      val parts = Option(dir.listFiles())
        .getOrElse(Array.empty[File])
        .map(_.getName)
        .filter(_.startsWith("part-"))
        .sorted
      val out = List(
        s"checkpointed=${rdd.isCheckpointed}",
        s"readBackSum=${readBack.sum}",
        s"readBackCount=${readBack.length}",
        s"partitionFiles=${parts.mkString(",")}",
        s"writerPids=${writers.mkString(",")}",
        s"driverPid=$driverPid",
        s"executors=${sc.getExecutorMemoryStatus.size - 1}",
        s"lineage=${rdd.toDebugString.linesIterator.mkString(" | ").replace('=', ':')}"
      )
      Files.write(Path.of(resultFile), out.mkString("\n").getBytes(StandardCharsets.UTF_8))
    finally sc.stop()
