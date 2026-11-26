import scala.sys.process._

// ---------------------------------------------------------------------------------------------
// ScholarChain build. Every version comes from the ledger, project/Versions.scala.
// Environment variables read by this build (all optional):
//   SCHOLARCHAIN_IMAGE_TAG  tag for the local image built by `sbt dockerLocal` (default "local")
// sbt and the JVM themselves read the usual JAVA_HOME and SBT_OPTS. Nothing else is read.
// ---------------------------------------------------------------------------------------------

val jdkRelease = "17"

ThisBuild / scalaVersion := Versions.scala3
ThisBuild / organization := "io.scholarchain"
ThisBuild / version := "0.1.0-SNAPSHOT"
ThisBuild / scalacOptions ++= Seq(
  "-release",
  jdkRelease,
  "-deprecation",
  "-feature",
  "-unchecked",
  "-Wunused:all"
)
ThisBuild / javacOptions ++= Seq("--release", jdkRelease)
ThisBuild / Test / testOptions += Tests.Argument(TestFrameworks.MUnit, "--no-color")

// ---- Keys -----------------------------------------------------------------------------------

lazy val moduleFacts = taskKey[ModuleFacts]("Internal dependencies and policy-relevant libraries")
lazy val checkModuleGraph =
  taskKey[Unit]("Fail unless the project graph and classpaths match the accepted architecture")
lazy val checkLedger =
  taskKey[Unit]("Fail unless the version ledger has no floating values and its mirrors agree")
lazy val markTestRun =
  taskKey[Unit]("Run every test, then write .claude/.last-test-run (only when all tests passed)")
lazy val dockerBuildLocal = taskKey[Unit]("Build the local services image with the docker CLI")

// ---- Shared settings ------------------------------------------------------------------------

lazy val commonSettings = Seq(
  libraryDependencies += "org.scalameta" %% "munit" % Versions.munit % Test,
  moduleFacts := {
    def classify(modules: Seq[ModuleID]): Set[String] = modules.flatMap { m =>
      val org = m.organization
      // Entries are "family:name:resolvedRevision", for example "hadoop:hadoop-client-api:3.4.2".
      if (org.startsWith("org.apache.spark")) Some(s"spark:${m.name}:${m.revision}")
      else if (org == "org.apache.hadoop" || org.startsWith("org.apache.hadoop."))
        Some(s"hadoop:${m.name}:${m.revision}")
      else if (org.startsWith("software.amazon.awssdk") || org == "com.amazonaws")
        Some(s"aws:${m.name}:${m.revision}")
      else None
    }.toSet
    val report = (Test / update).value
    // `update` is one task per project, so it is split by the configurations of its report.
    // Main scope = compile, runtime, provided, optional. Everything else (test) is Test scope.
    val mainConfigs = Set("compile", "runtime", "provided", "optional")
    val mainModules = report.configurations
      .filter(c => mainConfigs(c.configuration.name))
      .flatMap(_.modules.map(_.module))
    val project = thisProject.value
    ModuleFacts(
      project.id,
      project.dependencies.map(_.project.project).toSet,
      classify(report.allModules),
      classify(mainModules)
    )
  }
)

// Spark on Java 17 needs these module opens. Shared by every project that runs Spark in a test JVM.
lazy val sparkTestJavaOptions = Seq(
  "--add-opens=java.base/java.lang=ALL-UNNAMED",
  "--add-opens=java.base/java.lang.invoke=ALL-UNNAMED",
  "--add-opens=java.base/java.lang.reflect=ALL-UNNAMED",
  "--add-opens=java.base/java.io=ALL-UNNAMED",
  "--add-opens=java.base/java.net=ALL-UNNAMED",
  "--add-opens=java.base/java.nio=ALL-UNNAMED",
  "--add-opens=java.base/java.util=ALL-UNNAMED",
  "--add-opens=java.base/java.util.concurrent=ALL-UNNAMED",
  "--add-opens=java.base/java.util.concurrent.atomic=ALL-UNNAMED",
  "--add-opens=java.base/sun.nio.ch=ALL-UNNAMED",
  "--add-opens=java.base/sun.nio.cs=ALL-UNNAMED",
  "--add-opens=java.base/sun.security.action=ALL-UNNAMED",
  "--add-opens=java.base/sun.util.calendar=ALL-UNNAMED"
)

// Fat-jar settings for the artifacts that run outside sbt. Provided dependencies are excluded.
lazy val assemblySettings = Seq(
  assembly / test := {},
  assembly / assemblyMergeStrategy := {
    case "reference.conf" => MergeStrategy.concat
    case "application.conf" => MergeStrategy.concat
    case PathList("META-INF", "services", _*) => MergeStrategy.concat
    case PathList("META-INF", _*) => MergeStrategy.discard
    case "module-info.class" => MergeStrategy.discard
    case _ => MergeStrategy.first
  }
)

// ---- Modules (accepted dependency graph, CLAUDE.md decision 2) ------------------------------

lazy val core = (project in file("modules/core"))
  .settings(commonSettings)
  .settings(
    libraryDependencies ++= Seq(
      "com.lihaoyi" %% "upickle" % Versions.upickle,
      "org.slf4j" % "slf4j-api" % Versions.slf4j,
      "com.typesafe" % "config" % Versions.typesafeConfig
    )
  )

lazy val hadoop = (project in file("modules/hadoop"))
  .dependsOn(core)
  .settings(commonSettings, assemblySettings)
  .settings(
    libraryDependencies ++= Seq(
      "org.apache.hadoop" % "hadoop-client-api" % Versions.hadoop % Provided,
      "org.apache.hadoop" % "hadoop-client-runtime" % Versions.hadoop % Provided
    )
  )

lazy val entityResolution = (project in file("modules/entity-resolution"))
  .dependsOn(core)
  .settings(commonSettings, assemblySettings)

lazy val sparkAnalytics = (project in file("modules/spark"))
  .dependsOn(core)
  .settings(commonSettings, assemblySettings)
  .settings(
    libraryDependencies ++= Seq(
      ("org.apache.spark" %% "spark-core" % Versions.spark % Provided)
        .cross(CrossVersion.for3Use2_13),
      ("org.apache.spark" %% "spark-sql" % Versions.spark % Provided)
        .cross(CrossVersion.for3Use2_13)
      // No explicit Hadoop client here: Spark brings its own (3.3.4) and the cluster supplies the rest.
    ),
    // Spark on Java 17 needs these module opens; tests run in a forked JVM so they apply.
    Test / fork := true,
    Test / javaOptions ++= sparkTestJavaOptions
  )

lazy val storage = (project in file("modules/storage"))
  .dependsOn(core)
  .settings(commonSettings)
  .settings(
    libraryDependencies ++= Seq("s3", "dynamodb", "neptunedata", "s3vectors").map { service =>
      "software.amazon.awssdk" % service % Versions.awsSdk
    }
  )

lazy val rag = (project in file("modules/rag"))
  .dependsOn(core, storage)
  .settings(commonSettings)
  .settings(libraryDependencies += "software.amazon.awssdk" % "bedrockruntime" % Versions.awsSdk)

lazy val services = (project in file("modules/services"))
  .dependsOn(core, storage, rag)
  .settings(commonSettings, assemblySettings)
  .settings(
    assembly / mainClass := Some("io.scholarchain.services.ServiceMain"),
    libraryDependencies += "ch.qos.logback" % "logback-classic" % Versions.logback % Runtime
  )

// Cross-module tests (test-engineer owns the sources). It is not a module: it may use every module
// except sparkAnalytics, and nothing may depend on it. Only one Hadoop client version can be on a
// classpath, so this project runs against the Hadoop MapReduce runtime (Versions.hadoop, 3.4.2) and
// has no Spark at all. Spark tests live in sparkTests, against the Hadoop that Spark bundles.
// The two test projects must not share sources: tests uses tests/{contracts,...} and sparkTests
// uses tests/spark/{contracts,...}. tests/spark is not one of the directories listed below.
lazy val tests = (project in file("tests"))
  .dependsOn(core, hadoop, entityResolution, storage, rag, services)
  .settings(commonSettings)
  .settings(
    publish / skip := true,
    // Hadoop in Test scope only. checkModuleGraph fails on any Hadoop or Spark in Compile scope.
    libraryDependencies ++= Seq(
      "org.apache.hadoop" % "hadoop-client-api" % Versions.hadoop % Test,
      "org.apache.hadoop" % "hadoop-client-runtime" % Versions.hadoop % Test
    ),
    Test / unmanagedSourceDirectories ++=
      Seq("contracts", "integration", "end-to-end", "adversarial").map(baseDirectory.value / _)
  )

// Cross-module tests that run Spark in-process (test-engineer owns the sources). It matches the
// Spark runtime: Hadoop comes only from Spark (Versions.sparkHadoop, 3.3.4), so there is NO
// explicit Hadoop dependency here and it must not depend on the hadoop module. It must not share
// sources with `tests`.
lazy val sparkTests = (project in file("tests/spark"))
  .dependsOn(core, sparkAnalytics)
  .settings(commonSettings)
  .settings(
    publish / skip := true,
    libraryDependencies ++= Seq(
      ("org.apache.spark" %% "spark-core" % Versions.spark % Test)
        .cross(CrossVersion.for3Use2_13),
      ("org.apache.spark" %% "spark-sql" % Versions.spark % Test)
        .cross(CrossVersion.for3Use2_13)
    ),
    Test / fork := true,
    Test / javaOptions ++= sparkTestJavaOptions,
    Test / unmanagedSourceDirectories ++=
      Seq("contracts", "integration", "end-to-end", "adversarial").map(baseDirectory.value / _)
  )

// ---- Root: aggregation, policy checks, test marker ------------------------------------------

// One list feeds both the aggregate and the scope filter, so they cannot drift apart.
lazy val projectRefs: Seq[ProjectReference] = Seq(
  core,
  hadoop,
  entityResolution,
  sparkAnalytics,
  storage,
  rag,
  services,
  tests,
  sparkTests
)

lazy val allProjects = ScopeFilter(inProjects(projectRefs: _*))

lazy val root = (project in file("."))
  .aggregate(projectRefs: _*)
  .settings(
    name := "scholarchain",
    publish / skip := true,
    checkModuleGraph := {
      val facts = moduleFacts.all(allProjects).value
      val problems = BuildChecks.graphViolations(facts, Versions.hadoop, Versions.sparkHadoop)
      val log = streams.value.log
      facts.sortBy(_.id).foreach { f =>
        log.info(s"graph: ${f.id} -> ${f.internal.toSeq.sorted.mkString("[", ", ", "]")}")
        def n(set: Set[String], prefix: String): Int = set.count(_.startsWith(prefix))
        log.info(
          s"counts: ${f.id} external spark=${n(f.external, "spark:")} " +
            s"hadoop=${n(f.external, "hadoop:")}; compileExternal " +
            s"spark=${n(f.compileExternal, "spark:")} hadoop=${n(f.compileExternal, "hadoop:")}"
        )
      }
      if (problems.nonEmpty) {
        problems.foreach(p => log.error(s"module graph violation: $p"))
        sys.error(s"checkModuleGraph failed with ${problems.size} violation(s)")
      }
      log.info("checkModuleGraph: the project graph matches the accepted architecture")
    },
    checkLedger := {
      val problems = BuildChecks.ledgerViolations(
        (ThisBuild / baseDirectory).value,
        (ThisBuild / sbtVersion).value,
        (ThisBuild / scalaVersion).value
      )
      val log = streams.value.log
      if (problems.nonEmpty) {
        problems.foreach(p => log.error(s"ledger violation: $p"))
        sys.error(s"checkLedger failed with ${problems.size} violation(s)")
      }
      log.info("checkLedger: no floating versions, mirrors agree")
    },
    // The only writer of .claude/.last-test-run. The task depends on every project's tests, so the
    // marker cannot be written unless they all passed, even when this task is run on its own.
    // `Test / test` fails the task first when any test fails. `Test / executeTests` yields the raw
    // results for the count. Both read the same executeTests task, which sbt evaluates once per
    // project in one task graph, so the tests run once. The marker is written only when every
    // overall result is Passed AND at least one test actually executed. It is never deleted or
    // modified in any other case.
    markTestRun := {
      val _ = (Test / test).all(allProjects).value
      val outputs = (Test / executeTests).all(allProjects).value
      val notPassed = outputs.filter(_.overall != TestResult.Passed)
      if (notPassed.nonEmpty)
        sys.error(s"markTestRun: ${notPassed.size} project(s) did not pass; marker not written")
      // Executed = passed + failed + errored. Skipped, ignored, pending and canceled do not count.
      val executed = outputs
        .flatMap(_.events.values)
        .map { s =>
          s.passedCount + s.failureCount + s.errorCount
        }
        .sum
      if (executed == 0)
        sys.error("markTestRun: zero tests executed; marker not written")
      val marker = (ThisBuild / baseDirectory).value / ".claude" / ".last-test-run"
      IO.createDirectory(marker.getParentFile)
      IO.write(marker, s"${java.time.Instant.now.toString} tests=$executed\n")
      streams.value.log.info(s"markTestRun: $executed tests passed, wrote $marker")
    },
    // Image build. Needs the docker CLI; the build never pushes and holds no registry or endpoint.
    dockerBuildLocal := {
      val base = (ThisBuild / baseDirectory).value
      val jar = (services / assembly).value
      val stage = base / "target" / "docker"
      IO.delete(stage)
      IO.createDirectory(stage)
      IO.copyFile(jar, stage / "app.jar")
      IO.copyFile(base / "packaging" / "Dockerfile", stage / "Dockerfile")
      val tag = sys.env.getOrElse("SCHOLARCHAIN_IMAGE_TAG", "local")
      val cmd = Seq(
        "docker",
        "build",
        "--build-arg",
        s"BASE_TAG=${Versions.temurinJreTag}",
        "--build-arg",
        s"BASE_DIGEST=${Versions.temurinJreDigest}",
        "-t",
        s"scholarchain-services:$tag",
        stage.getAbsolutePath
      )
      streams.value.log.info(cmd.mkString(" "))
      val code = Process(cmd).!
      if (code != 0) sys.error(s"docker build failed with exit code $code")
    }
  )

// ---- Aliases --------------------------------------------------------------------------------

addCommandAlias("fmt", "scalafmtAll; scalafmtSbt")
// markTestRun runs every project's tests itself and writes the marker only if they all passed.
addCommandAlias(
  "check",
  "scalafmtCheckAll; scalafmtSbtCheck; Test/compile; checkLedger; checkModuleGraph; markTestRun"
)
addCommandAlias(
  "packageJobs",
  "hadoop/assembly; entityResolution/assembly; sparkAnalytics/assembly"
)
addCommandAlias("dockerLocal", "dockerBuildLocal")
