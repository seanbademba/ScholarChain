import java.io.File

/** What the build learned about one sbt project.
  *
  * `external` holds the policy-relevant libraries of every configuration (Compile, Provided,
  * Runtime and Test). `compileExternal` holds only those of the main configurations (compile,
  * runtime, provided, optional), so a Test-only library is in `external` but not in
  * `compileExternal`. Entries are "family:name:resolvedRevision", for example
  * "hadoop:hadoop-client-api:3.4.2".
  */
final case class ModuleFacts(
    id: String,
    internal: Set[String],
    external: Set[String],
    compileExternal: Set[String]
)

/** Build-level policy checks. Pure functions: build.sbt gathers the facts, these judge them. */
object BuildChecks {

  /** The accepted module dependency graph (CLAUDE.md, decision 2). */
  val expectedGraph: Map[String, Set[String]] = Map(
    "core" -> Set.empty,
    "hadoop" -> Set("core"),
    "entityResolution" -> Set("core"),
    "sparkAnalytics" -> Set("core"),
    "storage" -> Set("core"),
    "rag" -> Set("core", "storage"),
    "services" -> Set("core", "storage", "rag")
  )

  /** The cross-module test project for Hadoop MapReduce. No Spark at all, never sparkAnalytics. */
  val testsProject = "tests"

  /** The cross-module test project for Spark. Hadoop only from Spark, never the hadoop module. */
  val sparkTestsProject = "sparkTests"

  /** The test projects. They are not modules: nothing may depend on them, nor on each other. */
  val testProjects: Set[String] = Set(testsProject, sparkTestsProject)

  private val sparkOwners = Set("sparkAnalytics")
  private val hadoopOwners = Set("hadoop", "sparkAnalytics")

  // Projects that must see Hadoop / Spark in `external`. Zero entries means the check is vacuous.
  private val hadoopRequired = Set("hadoop", "sparkAnalytics", testsProject, sparkTestsProject)
  private val sparkRequired = Set("sparkAnalytics", sparkTestsProject)

  private def revisionOf(entry: String): String = entry.split(":", 3).lift(2).getOrElse("")

  /** Judge the facts. `hadoopVersion` is the Hadoop MapReduce runtime version (Versions.hadoop) and
    * `sparkHadoopVersion` the one bundled with Spark (Versions.sparkHadoop); both are passed in so
    * that this object stays pure.
    */
  def graphViolations(
      facts: Seq[ModuleFacts],
      hadoopVersion: String,
      sparkHadoopVersion: String
  ): Seq[String] = {
    val byId = facts.map(f => f.id -> f).toMap
    val known = expectedGraph.keySet ++ testProjects
    val out = Seq.newBuilder[String]

    (known -- byId.keySet).toSeq.sorted.foreach(i => out += s"missing project '$i'")
    (byId.keySet -- known).toSeq.sorted.foreach(i => out += s"unexpected project '$i'")

    expectedGraph.foreach { case (id, expected) =>
      byId.get(id).foreach { f =>
        if (f.internal != expected)
          out += s"$id depends on ${fmt(f.internal)} but the accepted graph says ${fmt(expected)}"
      }
    }
    // Test projects may depend only on production modules, never on each other.
    testProjects.toSeq.sorted.foreach { t =>
      byId.get(t).foreach { f =>
        val extra = f.internal -- expectedGraph.keySet
        if (extra.nonEmpty) out += s"$t depends on non-module projects ${fmt(extra)}"
      }
    }
    byId.get(testsProject).foreach { f =>
      if (f.internal.contains("sparkAnalytics"))
        out += s"$testsProject depends on sparkAnalytics; Spark tests belong in $sparkTestsProject"
    }
    byId.get(sparkTestsProject).foreach { f =>
      if (f.internal.contains("hadoop"))
        out += s"$sparkTestsProject depends on hadoop; Hadoop must come only from Spark"
      val extra = f.internal -- Set("core", "sparkAnalytics", "hadoop") -- testProjects
      if (extra.nonEmpty)
        out += s"$sparkTestsProject may depend only on {core, sparkAnalytics}, not ${fmt(extra)}"
    }
    facts.filterNot(f => testProjects(f.id)).filter(_.internal.exists(testProjects)).foreach { f =>
      out += s"${f.id} depends on a test project ${fmt(f.internal.filter(testProjects))}"
    }

    facts.foreach { f =>
      val spark = f.external.filter(_.startsWith("spark:"))
      val hadoop = f.external.filter(_.startsWith("hadoop:"))
      val aws = f.external.filter(_.startsWith("aws:"))
      val isTest = testProjects(f.id)
      // Production modules keep the strict rules. The test projects are the exception: Spark and
      // Hadoop may be on their Test classpath so cross-module and end-to-end tests can run the jobs
      // in-process (`tests`: Hadoop only; `sparkTests`: Spark, with the Hadoop that Spark brings).
      // The exception stops at Test scope: `compileExternal` must hold no Spark or Hadoop, so
      // nothing leaks into main code. The AWS SDK is not restricted in test projects (human
      // decision: storage will bring it in transitively).
      if (spark.nonEmpty && !sparkOwners(f.id) && !isTest)
        out += s"${f.id} has Spark on its classpath: ${fmt(spark)}"
      if (hadoop.nonEmpty && !hadoopOwners(f.id) && !isTest)
        out += s"${f.id} has Hadoop on its classpath: ${fmt(hadoop)}"
      if (aws.nonEmpty && f.id == "core")
        out += s"core has an AWS SDK on its classpath: ${fmt(aws)}"
      if (isTest) {
        val leaked =
          f.compileExternal.filter(e => e.startsWith("spark:") || e.startsWith("hadoop:"))
        if (leaked.nonEmpty)
          out += s"${f.id} has Spark or Hadoop outside Test scope: ${fmt(leaked)}"
      }
      if (f.id == testsProject && spark.nonEmpty)
        out += s"$testsProject has Spark on its classpath, in some scope: ${fmt(spark)}"

      // Non-vacuity: an empty classifier or report must never pass silently.
      if (hadoopRequired(f.id) && hadoop.isEmpty)
        out += s"${f.id} has no hadoop: entry in its classpath; the classifier or report is empty"
      if (sparkRequired(f.id) && spark.isEmpty)
        out += s"${f.id} has no spark: entry in its classpath; the classifier or report is empty"

      // Hadoop version alignment: catches a silent eviction to another version.
      val expectedHadoop =
        if (f.id == "hadoop" || f.id == testsProject) Some(hadoopVersion)
        else if (f.id == "sparkAnalytics" || f.id == sparkTestsProject) Some(sparkHadoopVersion)
        else None
      expectedHadoop.foreach { v =>
        hadoop.filter(revisionOf(_) != v).toSeq.sorted.foreach { e =>
          out += s"${f.id} has $e but its Hadoop version must be $v"
        }
      }
    }

    // Acyclic: depth-first search over the declared edges.
    val edges = byId.map { case (k, v) => k -> v.internal }
    def cyclic(node: String, path: List[String]): Boolean =
      path.contains(node) || edges.getOrElse(node, Set.empty).exists(cyclic(_, node :: path))
    edges.keys.toSeq.sorted.filter(cyclic(_, Nil)).foreach(i => out += s"cycle through '$i'")

    out.result().distinct
  }

  private def fmt(s: Set[String]): String = s.toSeq.sorted.mkString("{", ", ", "}")

  private val entry = """(?m)^\s*val\s+(\w+)\s*=\s*"([^"]*)"""".r
  private val floating = Seq("latest", "+", "snapshot", "[", "(", "release")

  /** Ledger policy: no floating values, and the mirrored values match their mirror files. */
  def ledgerViolations(root: File, sbtVersion: String, scalaVersion: String): Seq[String] = {
    import scala.io.Source
    def read(f: File): String = {
      val s = Source.fromFile(f, "UTF-8")
      try s.mkString
      finally s.close()
    }
    val ledger = read(new File(root, "project/Versions.scala"))
    val values = entry.findAllMatchIn(ledger).map(m => m.group(1) -> m.group(2)).toMap
    val out = Seq.newBuilder[String]

    values.toSeq.sortBy(_._1).foreach { case (k, v) =>
      if (v.trim.isEmpty || floating.exists(v.toLowerCase.contains))
        out += s"ledger entry $k = '$v' is empty or floating"
    }
    values
      .get("sbt")
      .foreach(v => if (v != sbtVersion) out += s"ledger sbt=$v but the running sbt is $sbtVersion")
    values
      .get("scala3")
      .foreach(v =>
        if (v != scalaVersion) out += s"ledger scala3=$v but scalaVersion is $scalaVersion"
      )

    val props = read(new File(root, "project/build.properties"))
    val propSbt = """(?m)^sbt\.version=(.+)$""".r.findFirstMatchIn(props).map(_.group(1).trim)
    if (propSbt != values.get("sbt"))
      out += s"project/build.properties sbt.version=$propSbt differs from the ledger ${values.get("sbt")}"

    val conf = read(new File(root, ".scalafmt.conf"))
    val confV = """(?m)^version\s*=\s*"?([^"\s]+)"?""".r.findFirstMatchIn(conf).map(_.group(1))
    if (confV != values.get("scalafmt"))
      out += s".scalafmt.conf version=$confV differs from the ledger ${values.get("scalafmt")}"

    val docker = read(new File(root, "packaging/Dockerfile"))
    val dockerTag = """(?m)^ARG BASE_TAG=(\S+)""".r.findFirstMatchIn(docker).map(_.group(1))
    if (dockerTag != values.get("temurinJreTag"))
      out += s"packaging/Dockerfile BASE_TAG=$dockerTag differs from the ledger ${values.get("temurinJreTag")}"
    val dockerDigest =
      """(?m)^ARG BASE_DIGEST=(\S+)""".r.findFirstMatchIn(docker).map(_.group(1))
    if (dockerDigest != values.get("temurinJreDigest"))
      out += s"packaging/Dockerfile BASE_DIGEST=$dockerDigest differs from the ledger ${values.get("temurinJreDigest")}"
    if (!values.get("temurinJreDigest").exists(_.matches("^sha256:[0-9a-f]{64}$")))
      out += s"ledger temurinJreDigest=${values.get("temurinJreDigest")} is not a full sha256 digest"
    if (!docker.contains("FROM eclipse-temurin:${BASE_TAG}@${BASE_DIGEST}"))
      out += "packaging/Dockerfile FROM line must be eclipse-temurin:${BASE_TAG}@${BASE_DIGEST}"

    out.result()
  }
}
