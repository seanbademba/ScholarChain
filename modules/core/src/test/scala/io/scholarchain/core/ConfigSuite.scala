package io.scholarchain.core

import java.nio.charset.StandardCharsets
import java.nio.file.Files

import scala.jdk.CollectionConverters.*

import com.typesafe.config.ConfigFactory

/** All environments and properties are injected maps: the real process environment is never
  * touched.
  */
class ConfigSuite extends munit.FunSuite:

  private def tempConf(text: String): String =
    val f = Files.createTempFile("scholarchain-test", ".conf")
    Files.write(f, text.getBytes(StandardCharsets.UTF_8))
    f.toFile.deleteOnExit()
    f.toString

  private def load(env: Map[String, String] = Map.empty, props: Map[String, String] = Map.empty) =
    ConfigLoader.load(env, props)

  private def cfg(
      env: Map[String, String] = Map.empty,
      props: Map[String, String] = Map.empty
  ): ScholarChainConfig =
    load(env, props) match
      case Right(l) => l.config
      case Left(e) => fail(s"load failed: $e")

  private def errorsOf(r: Validated[?]): List[ValidationError] = r.left.toOption.toList.flatten

  // ---- defaults ------------------------------------------------------------------------------------

  test("the default load uses the local profile on top of reference.conf") {
    val c = cfg()
    assertEquals(c.environment, "local")
    assertEquals(c.configSchemaVersion, 1)
    assertEquals(c.graph.windows, List(GraphWindow(2015, 2024))) // from application-local.conf
    assertEquals(c.er.acceptThreshold, 0.92) // from reference.conf
    assertEquals(
      c.pipeline.dataRoot,
      "./target/scholarchain-data"
    ) // local profile overrides the empty default
  }

  test("values with no safe default are the UNSET placeholder, never a real-looking value") {
    val c = cfg()
    List(
      c.aws.region,
      c.s3.bucket,
      c.neptune.endpoint,
      c.dynamodb.metricsTable,
      c.dynamodb.matchCacheTable,
      c.dynamodb.sessionTable,
      c.dynamodb.auditTable,
      c.vectors.bucket,
      c.vectors.index,
      c.bedrock.region,
      c.bedrock.embeddingModelId,
      c.bedrock.generationModelId
    ).foreach(v => assertEquals(v, "UNSET"))
    assertEquals(c.vectors.dimension, 0)
  }

  // ---- precedence -----------------------------------------------------------------------------------

  test("precedence: environment variable over system property over file over reference") {
    val file = tempConf(
      """scholarchain {
        |  er.accept-threshold = 0.80
        |  er.reject-threshold = 0.20
        |  bridge.sample-pivots = 8
        |}""".stripMargin
    )
    val fileOnly = Map(ConfigLoader.FileName -> file)
    // reference only (the key is absent from the file): the reference default
    assertEquals(cfg(fileOnly).er.maxCandidatesPerRecord, 50)
    // file beats reference
    assertEquals(cfg(fileOnly).er.acceptThreshold, 0.80)
    assertEquals(cfg(fileOnly).bridge.samplePivots, 8)
    // system property beats file
    val props = Map("scholarchain.er.accept-threshold" -> "0.85")
    assertEquals(cfg(fileOnly, props).er.acceptThreshold, 0.85)
    assertEquals(cfg(fileOnly, props).bridge.samplePivots, 8) // other keys still from the file
    // environment variable beats system property
    val env = fileOnly + ("SCHOLARCHAIN_ER__ACCEPT_THRESHOLD" -> "0.90")
    assertEquals(cfg(env, props).er.acceptThreshold, 0.90)
    // and the lower layers are still visible for keys the higher ones do not set
    assertEquals(cfg(env, props).er.rejectThreshold, 0.20)
    assertEquals(cfg(env, props).er.policyVersion, "er-policy-v1")
  }

  test("an explicit file replaces the environment profile (the local profile is not mixed in)") {
    val file = tempConf("scholarchain { config-schema-version = 1 }")
    val c = cfg(Map(ConfigLoader.FileName -> file))
    assertEquals(c.graph.windows, Nil) // the reference default; application-local.conf was not read
    assertEquals(c.pipeline.dataRoot, "")
  }

  test("SCHOLARCHAIN_ENV selects application-<env>.conf; a missing resource is an error") {
    val missing = load(Map(ConfigLoader.EnvName -> "nosuchenv"))
    assert(errorsOf(missing).exists(_.code == "config.parse"), missing.toString)
    assertEquals(
      cfg(Map(ConfigLoader.EnvName -> "unittest")).graph.windows,
      List(GraphWindow(2000, 2005), GraphWindow(2006, 2010))
    )
    assertEquals(cfg(Map(ConfigLoader.EnvName -> "unittest")).environment, "unittest")
    // the system property can choose the environment too
    assertEquals(cfg(props = Map("scholarchain.env" -> "unittest")).environment, "unittest")
  }

  test("a missing explicit file is an error, not a silent fallback") {
    val r = load(Map(ConfigLoader.FileName -> "/nonexistent/dir/scholarchain.conf"))
    assert(errorsOf(r).exists(_.code == "config.parse"), r.toString)
  }

  test("environment names are validated") {
    val r = load(Map(ConfigLoader.EnvName -> "Prod/../x"))
    assertEquals(errorsOf(r).map(_.code), List("config.env"))
  }

  // ---- env var mapping ------------------------------------------------------------------------------------

  test("environment variable names map to config paths") {
    assertEquals(
      ConfigLoader.envNameToPath("SCHOLARCHAIN_ER__ACCEPT_THRESHOLD"),
      Some("er.accept-threshold")
    )
    assertEquals(ConfigLoader.envNameToPath("SCHOLARCHAIN_S3__BUCKET"), Some("s3.bucket"))
    assertEquals(
      ConfigLoader.envNameToPath("SCHOLARCHAIN_DYNAMODB__MATCH_CACHE_TABLE"),
      Some("dynamodb.match-cache-table")
    )
    assertEquals(ConfigLoader.envNameToPath("SCHOLARCHAIN_ENV"), None)
    assertEquals(ConfigLoader.envNameToPath("SCHOLARCHAIN_CONFIG_FILE"), None)
    assertEquals(
      ConfigLoader.envNameToPath("SCHOLARCHAIN_IMAGE_TAG"),
      None
    ) // the build's own variable
    assertEquals(ConfigLoader.envNameToPath("HOME"), None)
    assertEquals(ConfigLoader.envNameToPath("SCHOLARCHAIN_ER____X"), None)
    assertEquals(ConfigLoader.envNameToPath("SCHOLARCHAIN_ER__"), None)
  }

  test("single-segment SCHOLARCHAIN_ variables are ignored, a misspelt key is an error") {
    assertEquals(
      cfg(Map("SCHOLARCHAIN_IMAGE_TAG" -> "local", "PATH" -> "/bin")).environment,
      "local"
    )
    val r = load(Map("SCHOLARCHAIN_ER__ACCEPT_TRESHOLD" -> "0.9"))
    assertEquals(errorsOf(r).map(_.code), List("config.unknown-key"))
    assert(errorsOf(r).head.path.contains("accept-treshold"))
    val rp = load(props = Map("scholarchain.nope.key" -> "1"))
    assertEquals(errorsOf(rp).map(_.code), List("config.unknown-key"))
  }

  test("a list value is comma separated in an environment variable") {
    val c = cfg(Map("SCHOLARCHAIN_GRAPH__WINDOWS" -> "2000-2005, 2006-2010,2011-2015"))
    assertEquals(
      c.graph.windows,
      List(GraphWindow(2000, 2005), GraphWindow(2006, 2010), GraphWindow(2011, 2015))
    )
  }

  // ---- every key comes from configuration (nothing is hardcoded in code) -----------------------------------------------

  test(
    "every key can be overridden and the typed value follows (no hardcoded value is left in code)"
  ) {
    val overrides: List[(String, String, ScholarChainConfig => Any, Any)] = List(
      ("AWS__REGION", "eu-west-2", _.aws.region, "eu-west-2"),
      ("S3__BUCKET", "my-test-bucket", _.s3.bucket, "my-test-bucket"),
      ("S3__BASE_PREFIX", "proj/x", _.s3.basePrefix, "proj/x"),
      ("S3__RAW_PREFIX", "r", _.s3.rawPrefix, "r"),
      ("S3__TEXT_PREFIX", "t", _.s3.textPrefix, "t"),
      ("S3__ARTIFACTS_PREFIX", "a", _.s3.artifactsPrefix, "a"),
      ("NEPTUNE__ENDPOINT", "db.example.internal", _.neptune.endpoint, "db.example.internal"),
      ("NEPTUNE__PORT", "9182", _.neptune.port, 9182),
      ("NEPTUNE__IAM_AUTH", "false", _.neptune.iamAuth, false),
      ("NEPTUNE__MAX_PATH_HOPS", "6", _.neptune.maxPathHops, 6),
      ("DYNAMODB__METRICS_TABLE", "t-metrics", _.dynamodb.metricsTable, "t-metrics"),
      ("DYNAMODB__MATCH_CACHE_TABLE", "t-cache", _.dynamodb.matchCacheTable, "t-cache"),
      ("DYNAMODB__SESSION_TABLE", "t-session", _.dynamodb.sessionTable, "t-session"),
      ("DYNAMODB__AUDIT_TABLE", "t-audit", _.dynamodb.auditTable, "t-audit"),
      ("VECTORS__BUCKET", "vec-bucket", _.vectors.bucket, "vec-bucket"),
      ("VECTORS__INDEX", "vec-index", _.vectors.index, "vec-index"),
      ("VECTORS__DIMENSION", "1024", _.vectors.dimension, 1024),
      ("VECTORS__DISTANCE_METRIC", "euclidean", _.vectors.distanceMetric, "euclidean"),
      ("BEDROCK__REGION", "us-west-2", _.bedrock.region, "us-west-2"),
      (
        "BEDROCK__EMBEDDING_MODEL_ID",
        "embed.model-v1",
        _.bedrock.embeddingModelId,
        "embed.model-v1"
      ),
      (
        "BEDROCK__GENERATION_MODEL_ID",
        "gen.model-v1:0",
        _.bedrock.generationModelId,
        "gen.model-v1:0"
      ),
      ("BEDROCK__MAX_OUTPUT_TOKENS", "256", _.bedrock.maxOutputTokens, 256),
      ("BEDROCK__TEMPERATURE", "0.5", _.bedrock.temperature, 0.5),
      ("ER__POLICY_VERSION", "er-x", _.er.policyVersion, "er-x"),
      ("ER__ACCEPT_THRESHOLD", "0.95", _.er.acceptThreshold, 0.95),
      ("ER__REJECT_THRESHOLD", "0.10", _.er.rejectThreshold, 0.10),
      ("ER__MAX_CANDIDATES_PER_RECORD", "7", _.er.maxCandidatesPerRecord, 7),
      ("GRAPH__POLICY_VERSION", "g-x", _.graph.policyVersion, "g-x"),
      ("GRAPH__WINDOWS", "1990-1999", _.graph.windows, List(GraphWindow(1990, 1999))),
      ("BRIDGE__METHOD", "cross-community-degree", _.bridge.method, "cross-community-degree"),
      ("BRIDGE__SAMPLE_PIVOTS", "9", _.bridge.samplePivots, 9),
      ("BRIDGE__MAX_ITERATIONS", "11", _.bridge.maxIterations, 11),
      ("BRIDGE__SEED", "123456789012", _.bridge.seed, 123456789012L),
      ("BRIDGE__COMMUNITY_METHOD", "louvain", _.bridge.communityMethod, "louvain"),
      ("BRIDGE__COMMUNITY_MAX_ITERATIONS", "3", _.bridge.communityMaxIterations, 3),
      ("PIPELINE__DATA_ROOT", "/tmp/x", _.pipeline.dataRoot, "/tmp/x"),
      ("PIPELINE__MAX_INPUT_RECORDS", "5000000000", _.pipeline.maxInputRecords, 5000000000L),
      ("PIPELINE__MAX_TEAM_SIZE", "33", _.pipeline.maxTeamSize, 33),
      ("PIPELINE__MAX_BLOCK_SIZE", "44", _.pipeline.maxBlockSize, 44),
      ("PIPELINE__PARALLELISM", "5", _.pipeline.parallelism, 5),
      ("PIPELINE__SHUFFLE_PARTITIONS", "6", _.pipeline.shufflePartitions, 6)
    )
    overrides.foreach { (name, value, get, expected) =>
      val c = cfg(Map(s"SCHOLARCHAIN_$name" -> value))
      assertEquals(get(c), expected, s"SCHOLARCHAIN_$name")
    }
    // the table covers every leaf key of reference.conf (except the schema version, which is not overridable)
    val referenceKeys = ConfigFactory
      .parseResources("reference.conf")
      .getConfig("scholarchain")
      .entrySet
      .asScala
      .map(_.getKey)
      .toSet
    val covered = overrides.map(o => ConfigLoader.envNameToPath("SCHOLARCHAIN_" + o._1).get).toSet
    assertEquals(referenceKeys -- covered, Set("config-schema-version"))
  }

  test(
    "neither reference.conf nor application-local.conf contains anything that looks like a secret"
  ) {
    val keys = List("reference.conf", "application-local.conf").flatMap { n =>
      ConfigFactory.parseResources(n).entrySet.asScala.map(_.getKey).toList
    }
    assert(keys.nonEmpty)
    keys.foreach(k =>
      assert(
        !k.toLowerCase.matches(
          ".*(^|[.-])(secret|password|passwd|credentials?|token|access-?key|private-?key|api-?key)($|[.-]).*"
        ),
        k
      )
    )
  }

  // ---- validation ---------------------------------------------------------------------------------------------------

  private def invalid(env: Map[String, String], code: String, path: String): Unit =
    val errs = errorsOf(load(env))
    assert(
      errs.exists(e => e.code == code && e.path.contains(path)),
      s"expected [$code] at $path in $errs"
    )

  test("invalid values are rejected with the offending key in the message") {
    invalid(
      Map("SCHOLARCHAIN_ER__ACCEPT_THRESHOLD" -> "1.5"),
      "confidence.range",
      "er.accept-threshold"
    )
    invalid(
      Map("SCHOLARCHAIN_ER__REJECT_THRESHOLD" -> "0.95"),
      "config.range",
      "er.reject-threshold"
    ) // not below accept
    invalid(Map("SCHOLARCHAIN_NEPTUNE__PORT" -> "0"), "config.range", "neptune.port")
    invalid(Map("SCHOLARCHAIN_NEPTUNE__PORT" -> "70000"), "config.range", "neptune.port")
    invalid(
      Map("SCHOLARCHAIN_PIPELINE__MAX_TEAM_SIZE" -> "0"),
      "config.range",
      "pipeline.max-team-size"
    )
    invalid(
      Map("SCHOLARCHAIN_VECTORS__DISTANCE_METRIC" -> "manhattan"),
      "config.enum",
      "vectors.distance-metric"
    )
    invalid(Map("SCHOLARCHAIN_BEDROCK__TEMPERATURE" -> "3"), "config.range", "bedrock.temperature")
    invalid(Map("SCHOLARCHAIN_S3__BUCKET" -> "Bad_Bucket"), "config.format", "s3.bucket")
    invalid(Map("SCHOLARCHAIN_S3__BASE_PREFIX" -> "a//b"), "config.format", "s3.base-prefix")
    invalid(Map("SCHOLARCHAIN_AWS__REGION" -> "mars"), "config.format", "aws.region")
    invalid(
      Map("SCHOLARCHAIN_NEPTUNE__ENDPOINT" -> "https://db:8182"),
      "config.format",
      "neptune.endpoint"
    )
  }

  test("windows: start after end, a malformed window and duplicates are rejected") {
    invalid(Map("SCHOLARCHAIN_GRAPH__WINDOWS" -> "2024-2015"), "window.order", "graph.windows[0]")
    invalid(Map("SCHOLARCHAIN_GRAPH__WINDOWS" -> "2015"), "config.window", "graph.windows[0]")
    invalid(
      Map("SCHOLARCHAIN_GRAPH__WINDOWS" -> "2015-2020,2015-2020"),
      "config.duplicate",
      "graph.windows"
    )
  }

  test("a value of the wrong type is a clear error") {
    invalid(Map("SCHOLARCHAIN_NEPTUNE__PORT" -> "eighty"), "config.type", "neptune")
    invalid(Map("SCHOLARCHAIN_NEPTUNE__IAM_AUTH" -> "maybe"), "config.type", "neptune")
  }

  test("an unsupported config schema version is rejected") {
    val file = tempConf("scholarchain { config-schema-version = 2 }")
    val errs = errorsOf(load(Map(ConfigLoader.FileName -> file)))
    assert(errs.exists(_.code == "schema.unsupported"), errs.toString)
  }

  test("reference placeholders pass loading but fail require() for the sections a program uses") {
    val c = cfg()
    val r = c.require(ConfigSection.S3, ConfigSection.Neptune)
    val errs = errorsOf(r)
    assertEquals(errs.map(_.path), List("s3.bucket", "neptune.endpoint"))
    assert(errs.forall(_.code == "config.unset"))
    assert(
      errs.head.message.contains("UNSET") && errs.head.message.contains("environment variable")
    )
  }

  test("require() passes once real values are set, per section") {
    val env = Map(
      "SCHOLARCHAIN_AWS__REGION" -> "us-east-1",
      "SCHOLARCHAIN_S3__BUCKET" -> "scholarchain-test-data",
      "SCHOLARCHAIN_NEPTUNE__ENDPOINT" -> "graph.cluster-abc.us-east-1.neptune.amazonaws.com",
      "SCHOLARCHAIN_DYNAMODB__METRICS_TABLE" -> "metrics",
      "SCHOLARCHAIN_DYNAMODB__MATCH_CACHE_TABLE" -> "match-cache",
      "SCHOLARCHAIN_DYNAMODB__SESSION_TABLE" -> "sessions",
      "SCHOLARCHAIN_DYNAMODB__AUDIT_TABLE" -> "audit",
      "SCHOLARCHAIN_VECTORS__BUCKET" -> "vectors-bucket",
      "SCHOLARCHAIN_VECTORS__INDEX" -> "profiles",
      "SCHOLARCHAIN_VECTORS__DIMENSION" -> "1024",
      "SCHOLARCHAIN_BEDROCK__REGION" -> "us-east-1",
      "SCHOLARCHAIN_BEDROCK__EMBEDDING_MODEL_ID" -> "embed-model",
      "SCHOLARCHAIN_BEDROCK__GENERATION_MODEL_ID" -> "generate-model"
    )
    val all = ConfigSection.values.toSeq
    assert(cfg(env).require(all*).isRight, cfg(env).require(all*).toString)
    // a single missing value is named exactly
    val missingIndex =
      errorsOf(cfg(env - "SCHOLARCHAIN_VECTORS__INDEX").require(ConfigSection.Vectors))
    assertEquals(missingIndex.map(_.path), List("vectors.index"))
    val zeroDim =
      errorsOf(cfg(env - "SCHOLARCHAIN_VECTORS__DIMENSION").require(ConfigSection.Vectors))
    assertEquals(zeroDim.map(_.path), List("vectors.dimension"))
  }

  test("require(Graph) fails when no window is configured") {
    val file = tempConf("scholarchain { config-schema-version = 1 }")
    val errs = errorsOf(cfg(Map(ConfigLoader.FileName -> file)).require(ConfigSection.Graph))
    assertEquals(errs.map(_.path), List("graph.windows"))
  }

  test("the data root is pipeline.data-root, else s3://bucket/prefix, else an error") {
    assertEquals(cfg().dataRoot, Right("./target/scholarchain-data"))
    val s3 = Map(
      "SCHOLARCHAIN_PIPELINE__DATA_ROOT" -> "",
      "SCHOLARCHAIN_S3__BUCKET" -> "my-bucket",
      "SCHOLARCHAIN_S3__BASE_PREFIX" -> "proj/"
    )
    assertEquals(cfg(s3).dataRoot, Right("s3://my-bucket/proj"))
    assertEquals(cfg(s3 + ("SCHOLARCHAIN_S3__BASE_PREFIX" -> "")).dataRoot, Right("s3://my-bucket"))
    val none = Map("SCHOLARCHAIN_PIPELINE__DATA_ROOT" -> "")
    assertEquals(errorsOf(cfg(none).dataRoot).map(_.code), List("config.unset"))
  }

  // ---- hash and sources ----------------------------------------------------------------------------------------------------

  test("the config hash is stable for equal content and changes with any value") {
    val a = load().toOption.get
    val b = load().toOption.get
    assertEquals(a.configHash, b.configHash)
    assertEquals(a.configHash.length, 64)
    val c = load(Map("SCHOLARCHAIN_ER__ACCEPT_THRESHOLD" -> "0.93")).toOption.get
    assertNotEquals(a.configHash, c.configHash)
  }

  test("the loader reports its sources by name and never by value") {
    val l = load(Map("SCHOLARCHAIN_S3__BUCKET" -> "my-bucket")).toOption.get
    assertEquals(l.sources.head, "reference.conf")
    assert(l.sources.exists(_.contains("application-local.conf")))
    assert(l.sources.exists(_.contains("environment variables (1 keys)")))
    assert(!l.sources.exists(_.contains("my-bucket")))
  }

  test("the loader returns errors instead of throwing, even for hostile input") {
    val r = load(Map(ConfigLoader.FileName -> tempConf("scholarchain { this is not hocon ::: ")))
    assert(r.isLeft)
  }
