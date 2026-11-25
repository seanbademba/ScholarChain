/** The single version ledger. Every pinned version in the build lives here.
  *
  * Rules:
  *   - No floating versions: no "latest", "+", ranges or SNAPSHOT values. `checkLedger` enforces
  *     this.
  *   - build-engineer owns the structure (names, entries, scopes). dependency-updater may change
  *     only the quoted values.
  *   - Three values are mirrored in files that cannot read this object. `checkLedger` fails when a
  *     mirror drifts: `sbt` (project/build.properties) and `scalafmt` (.scalafmt.conf). The plugin
  *     versions are read from this file by project/plugins.sbt with a regular expression, so keep
  *     each entry on one line in the form `val name = "value"`.
  */
object Versions {
  // Build tooling
  val sbt = "1.13.1" // mirror: project/build.properties
  val scala3 = "3.3.9" // Scala 3.3 LTS line
  val scalafmt = "3.11.5" // mirror: .scalafmt.conf
  val sbtScalafmt = "2.6.2" // sbt plugin, read by project/plugins.sbt
  val sbtAssembly = "2.5.0" // sbt plugin, read by project/plugins.sbt

  // Runtime and test libraries
  val upickle = "4.4.3" // the one JSON library for the whole codebase
  val munit = "1.3.6" // the one test framework for the whole codebase
  val slf4j = "2.0.20" // logging API (Compile, core only)
  val logback = "1.5.38" // logging implementation (Runtime, services only)
  val typesafeConfig = "1.4.10" // HOCON config loader (core)
  val awsSdk = "2.55.6" // AWS SDK for Java v2 (storage adapters)

  // Provided by the cluster runtime (Scala 2.13 artifacts used through CrossVersion.for3Use2_13)
  val spark = "3.5.8" // EMR 7.14.0 ships Spark 3.5.8
  val hadoop = "3.4.2" // EMR 7.14.0 ships Hadoop 3.4.2-amzn-2
  // Hadoop bundled with Spark 3.5.8 (spark-parent hadoop.version). Asserted by checkModuleGraph.
  // Update together with spark.
  val sparkHadoop = "3.3.4"

  // Packaging
  val temurinJreTag = "17.0.21.1_2-jre-jammy" // Docker Hub eclipse-temurin tag (Java 17 JRE)
  // Full image digest of that tag (Docker Hub tags API, 2026-11-23); mirror: packaging/Dockerfile
  val temurinJreDigest = "sha256:0197d17ef5317724fda570ba2263b5e011fa32663339a880414fdb186884a611"
}
