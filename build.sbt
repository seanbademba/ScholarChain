import scala.sys.process._

// ---------------------------------------------------------------------------------------------
// ScholarChain build. Every version comes from the ledger, project/Versions.scala.
// Environment variables read by this build (all optional):
//   SCHOLARCHAIN_IMAGE_TAG       tag for the local image built by `sbt dockerLocal`: "local"
//                                (default) or a full 40-character lowercase hex git SHA
//   SCHOLARCHAIN_IMAGE_PLATFORM  image platform: "linux/amd64" (default, the ECS target) or
//                                "linux/arm64" (local only; does not match the ECS target)
// Both are validated against fixed allowlists; anything else fails the build.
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
lazy val dockerBuildLocal =
  taskKey[Unit]("Build the services image for the target platform and load it locally (no push)")
lazy val checkBaseImagePlatform =
  taskKey[Unit]("Fail unless the pinned base digest is an image index with the target platform")
lazy val packageManifest =
  taskKey[File]("Write target/package-manifest.json and .sha256 for the jars (and built image)")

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
// Reproducibility: sbt-assembly's repeatable mode writes entries sequentially in a stable order,
// and every entry gets the fixed 2010-01-01 timestamp, so equal inputs give byte-identical jars.
lazy val assemblySettings = Seq(
  assembly / test := {},
  assembly / assemblyRepeatableBuild := true,
  // Keep the other options (for example Main-Class); replace only the timestamp option.
  assembly / packageOptions ~= { opts =>
    opts.filterNot(_.isInstanceOf[Package.FixedTimestamp]) :+
      Package.FixedTimestamp(Package.fixed2010Timestamp)
  },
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
  .settings(
    libraryDependencies ++= Seq("bedrockruntime", "lambda", "apache5-client").map { service =>
      "software.amazon.awssdk" % service % Versions.awsSdk
    }
  )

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
    // Read-only check of the pinned base image index (reads the registry manifest; pulls nothing).
    checkBaseImagePlatform := {
      val log = streams.value.log
      val platform = Packaging
        .validatePlatform(sys.env.get("SCHOLARCHAIN_IMAGE_PLATFORM"))
        .fold(sys.error, identity)
      val ref = s"eclipse-temurin:${Versions.temurinJreTag}@${Versions.temurinJreDigest}"
      val cmd = Seq("docker", "buildx", "imagetools", "inspect", "--raw", ref)
      log.info(cmd.mkString(" "))
      val out = new StringBuilder
      val code = Process(cmd).!(ProcessLogger(l => out.append(l).append('\n'), l => log.warn(l)))
      if (code != 0) sys.error(s"base image index inspect failed with exit code $code")
      Packaging.indexHasPlatform(out.toString, platform).fold(e => sys.error(s"$ref: $e"), identity)
      log.info(s"checkBaseImagePlatform: $ref is an image index with a $platform manifest")
    },
    // Image build for the target platform. Needs docker with buildx. It loads the image into the
    // local daemon only (--load): the build never pushes and holds no registry or endpoint.
    dockerBuildLocal := {
      val log = streams.value.log
      val platform = Packaging
        .validatePlatform(sys.env.get("SCHOLARCHAIN_IMAGE_PLATFORM"))
        .fold(sys.error, identity)
      val tag =
        Packaging.validateTag(sys.env.get("SCHOLARCHAIN_IMAGE_TAG")).fold(sys.error, identity)
      checkBaseImagePlatform.value
      val base = (ThisBuild / baseDirectory).value
      val jar = (services / assembly).value
      val stage = base / "target" / "docker"
      IO.delete(stage)
      IO.createDirectory(stage)
      IO.copyFile(jar, stage / "app.jar")
      IO.copyFile(base / "packaging" / "Dockerfile", stage / "Dockerfile")
      val reference = s"${Packaging.imageRepository}:$tag"
      val baseRef = s"eclipse-temurin:${Versions.temurinJreTag}@${Versions.temurinJreDigest}"
      val iidFile = base / "target" / "docker-image-id.txt"
      IO.delete(iidFile)
      val revisionLabel =
        if (tag == Packaging.defaultTag) Nil
        else Seq("--label", s"org.opencontainers.image.revision=$tag")
      val cmd = Seq(
        "docker",
        "buildx",
        "build",
        "--platform",
        platform,
        "--load",
        "--provenance=false",
        "--sbom=false",
        "--iidfile",
        iidFile.getAbsolutePath,
        "--build-arg",
        s"BASE_TAG=${Versions.temurinJreTag}",
        "--build-arg",
        s"BASE_DIGEST=${Versions.temurinJreDigest}",
        // Fixed image-config timestamps (BuildKit), the same instant the jars use.
        "--build-arg",
        "SOURCE_DATE_EPOCH=1262304000",
        "--label",
        s"org.opencontainers.image.base.name=$baseRef"
      ) ++ revisionLabel ++ Seq("-t", reference, stage.getAbsolutePath)
      log.info(cmd.mkString(" "))
      val code = Process(cmd).!
      if (code != 0) sys.error(s"docker buildx build failed with exit code $code")
      // Verify what the daemon actually holds under that reference.
      val inspect =
        Seq(
          "docker",
          "image",
          "inspect",
          "--format",
          "{{.Id}}|{{.Os}}|{{.Architecture}}",
          reference
        )
      log.info(inspect.mkString(" "))
      val fields = Process(inspect).!!.trim.split('|')
      if (fields.length != 3)
        sys.error(s"unexpected docker image inspect output: ${fields.mkString("|")}")
      val Array(imageId, os, arch) = fields
      val observed = s"$os/$arch"
      if (observed != platform)
        sys.error(s"built image $reference is $observed, expected $platform; refusing it")
      log.info(s"dockerBuildLocal: $reference id=$imageId os=$os architecture=$arch")
      val built = BuiltImage(
        reference,
        tag,
        imageId,
        platform,
        os,
        arch,
        baseRef,
        Packaging.sha256(jar)
      )
      IO.write(base / "target" / "docker-image.properties", Packaging.renderImageProperties(built))
    },
    // Machine-readable artifact listing, written under target/ only. Deterministic content.
    packageManifest := {
      val log = streams.value.log
      val base = (ThisBuild / baseDirectory).value
      val jars = Seq(
        "hadoop" -> (hadoop / assembly).value,
        "entityResolution" -> (entityResolution / assembly).value,
        "sparkAnalytics" -> (sparkAnalytics / assembly).value,
        "services" -> (services / assembly).value
      ).map { case (id, f) =>
        PackagedJar(id, Packaging.relativePath(base, f), Packaging.sha256(f), f.length)
      }
      require(jars.map(_.project) == Packaging.manifestProjects)
      val servicesSha = jars.find(_.project == "services").map(_.sha256)
      val imageFile = base / "target" / "docker-image.properties"
      val image =
        if (!imageFile.exists) {
          log.warn("packageManifest: no image built (run dockerLocal first); image is null")
          None
        } else {
          val i = Packaging.parseImageProperties(IO.read(imageFile)).fold(sys.error, identity)
          if (Some(i.servicesJarSha256) != servicesSha) {
            log.warn(
              "packageManifest: the built image holds a different services jar; image is null"
            )
            None
          } else {
            // The image must still be in the daemon under the same ID.
            val cmd = Seq("docker", "image", "inspect", "--format", "{{.Id}}", i.reference)
            val current = scala.util.Try(Process(cmd).!!.trim).getOrElse("")
            if (current != i.imageId)
              sys.error(s"packageManifest: ${i.reference} is now '$current', recorded ${i.imageId}")
            Some(i)
          }
        }
      val manifest = base / "target" / "package-manifest.json"
      IO.write(manifest, Packaging.renderManifest(jars, image))
      IO.write(base / "target" / "package-manifest.sha256", Packaging.renderChecksums(jars))
      jars.foreach(j => log.info(s"packageManifest: ${j.sha256}  ${j.path}"))
      image
        .foreach(i => log.info(s"packageManifest: image ${i.reference} ${i.imageId} ${i.platform}"))
      log.info(s"packageManifest: wrote $manifest")
      manifest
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
// Everything scripts/package.sh needs: all four jars, the image, then the listing.
addCommandAlias("packageAll", "packageJobs; services/assembly; dockerBuildLocal; packageManifest")
