package io.scholarchain.core

import java.io.File
import java.util.Locale

import scala.jdk.CollectionConverters.*
import scala.util.control.NonFatal

import com.typesafe.config.{
  Config,
  ConfigException,
  ConfigFactory,
  ConfigParseOptions,
  ConfigRenderOptions,
  ConfigValueFactory,
  ConfigValueType
}

// =================================================================================================
// Typed configuration (config schema version 1). Defaults live in reference.conf, never in code.
// =================================================================================================

final case class AwsConfig(region: String)

final case class S3Config(
    bucket: String,
    basePrefix: String,
    rawPrefix: String,
    textPrefix: String,
    artifactsPrefix: String
)

final case class NeptuneConfig(endpoint: String, port: Int, iamAuth: Boolean, maxPathHops: Int)

final case class DynamoDbConfig(
    metricsTable: String,
    matchCacheTable: String,
    sessionTable: String,
    auditTable: String
)

final case class VectorsConfig(
    bucket: String,
    index: String,
    dimension: Int,
    distanceMetric: String
)

final case class BedrockConfig(
    region: String,
    embeddingModelId: String,
    generationModelId: String,
    maxOutputTokens: Int,
    temperature: Double
)

final case class ErConfig(
    policyVersion: String,
    acceptThreshold: Double,
    rejectThreshold: Double,
    maxCandidatesPerRecord: Int
)

final case class GraphConfig(policyVersion: String, windows: List[GraphWindow])

final case class BridgeConfig(
    method: String,
    samplePivots: Int,
    maxIterations: Int,
    seed: Long,
    communityMethod: String,
    communityMaxIterations: Int
)

final case class PipelineConfig(
    dataRoot: String,
    maxInputRecords: Long,
    maxTeamSize: Int,
    maxBlockSize: Int,
    parallelism: Int,
    shufflePartitions: Int
)

/** The whole configuration. It holds no secret: credentials come from the AWS default chain. */
final case class ScholarChainConfig(
    configSchemaVersion: Int,
    environment: String,
    aws: AwsConfig,
    s3: S3Config,
    neptune: NeptuneConfig,
    dynamodb: DynamoDbConfig,
    vectors: VectorsConfig,
    bedrock: BedrockConfig,
    er: ErConfig,
    graph: GraphConfig,
    bridge: BridgeConfig,
    pipeline: PipelineConfig
):

  /** The data root: `pipeline.dataRoot` when set, otherwise `s3://<bucket>/<basePrefix>`. */
  def dataRoot: Validated[String] =
    if pipeline.dataRoot.trim.nonEmpty then Right(pipeline.dataRoot.trim.stripSuffix("/"))
    else if s3.bucket != ConfigLoader.Unset then
      val p = s3.basePrefix.stripPrefix("/").stripSuffix("/")
      Right(if p.isEmpty then s"s3://${s3.bucket}" else s"s3://${s3.bucket}/$p")
    else
      Left(
        List(
          ValidationError(
            "pipeline.data-root",
            "config.unset",
            "set pipeline.data-root or s3.bucket"
          )
        )
      )

  /** Fail unless every value of the named sections is a real value (not `UNSET`) and well formed.
    * Each program names the sections it uses, so a Spark job does not need a Bedrock model ID.
    */
  def require(sections: ConfigSection*): Validated[ScholarChainConfig] =
    val errors = sections.toList.distinct.flatMap(ScholarChainConfig.checkSection(this, _))
    if errors.isEmpty then Right(this) else Left(errors)

enum ConfigSection:
  case Aws, S3, Neptune, DynamoDb, Vectors, Bedrock, Graph, DataRoot

object ScholarChainConfig:
  private val Region = "[a-z]{2}(-[a-z]+)+-[0-9]"
  private val BucketName = "[a-z0-9][a-z0-9.-]{1,61}[a-z0-9]"
  private val VectorName = "[a-z0-9][a-z0-9-]{1,61}[a-z0-9]"
  private val TableName = "[A-Za-z0-9_.-]{3,255}"
  private val Host = "[A-Za-z0-9]([A-Za-z0-9.-]*[A-Za-z0-9])?"
  private val KeyPrefix = "([A-Za-z0-9._-]+(/[A-Za-z0-9._-]+)*)?"
  private val ModelId = "[A-Za-z0-9][A-Za-z0-9._:/-]{0,199}"
  val DistanceMetrics: Set[String] = Set("cosine", "euclidean")

  private def isUnset(v: String): Boolean = v == null || v.trim.isEmpty || v == ConfigLoader.Unset

  private def real(path: String, v: String, pattern: String, what: String): List[ValidationError] =
    if isUnset(v) then
      List(
        ValidationError(
          path,
          "config.unset",
          s"$path is UNSET; set it (environment variable, system property or profile file)"
        )
      )
    else if !v.matches(pattern) then
      List(
        ValidationError(
          path,
          "config.format",
          s"'${Validation.abbreviate(v)}' is not a valid $what"
        )
      )
    else Nil

  def checkSection(c: ScholarChainConfig, s: ConfigSection): List[ValidationError] = s match
    case ConfigSection.Aws => real("aws.region", c.aws.region, Region, "AWS Region")
    case ConfigSection.S3 =>
      real("s3.bucket", c.s3.bucket, BucketName, "S3 bucket name")
    case ConfigSection.Neptune =>
      real("neptune.endpoint", c.neptune.endpoint, Host, "host name (no scheme, no port)")
    case ConfigSection.DynamoDb =>
      real("dynamodb.metrics-table", c.dynamodb.metricsTable, TableName, "DynamoDB table name") ++
        real(
          "dynamodb.match-cache-table",
          c.dynamodb.matchCacheTable,
          TableName,
          "DynamoDB table name"
        ) ++
        real("dynamodb.session-table", c.dynamodb.sessionTable, TableName, "DynamoDB table name") ++
        real("dynamodb.audit-table", c.dynamodb.auditTable, TableName, "DynamoDB table name")
    case ConfigSection.Vectors =>
      real("vectors.bucket", c.vectors.bucket, VectorName, "S3 Vectors bucket name") ++
        real("vectors.index", c.vectors.index, VectorName, "S3 Vectors index name") ++
        (if c.vectors.dimension < 1 then
           List(
             ValidationError(
               "vectors.dimension",
               "config.unset",
               "vectors.dimension is 0 (unset); set the embedding dimension"
             )
           )
         else Nil)
    case ConfigSection.Bedrock =>
      real("bedrock.region", c.bedrock.region, Region, "AWS Region") ++
        real("bedrock.embedding-model-id", c.bedrock.embeddingModelId, ModelId, "model ID") ++
        real("bedrock.generation-model-id", c.bedrock.generationModelId, ModelId, "model ID")
    case ConfigSection.Graph =>
      if c.graph.windows.isEmpty then
        List(
          ValidationError(
            "graph.windows",
            "config.unset",
            "no graph windows configured; set graph.windows, for example [\"2015-2024\"]"
          )
        )
      else Nil
    case ConfigSection.DataRoot => c.dataRoot.left.getOrElse(Nil)

  /** Rules that hold for every configuration, whatever sections a program uses. */
  def validate(c: ScholarChainConfig): List[ValidationError] =
    def pos(path: String, v: Long) =
      if v < 1 then List(ValidationError(path, "config.range", s"must be >= 1 but was $v")) else Nil
    def fmt(path: String, v: String, pattern: String, what: String) =
      if isUnset(v) then Nil else real(path, v, pattern, what)
    Validation.schemaVersion(
      "config-schema-version",
      SchemaVersions.Config,
      c.configSchemaVersion
    ) ++
      fmt("aws.region", c.aws.region, Region, "AWS Region") ++
      fmt("s3.bucket", c.s3.bucket, BucketName, "S3 bucket name") ++
      List(
        "s3.base-prefix" -> c.s3.basePrefix,
        "s3.raw-prefix" -> c.s3.rawPrefix,
        "s3.text-prefix" -> c.s3.textPrefix,
        "s3.artifacts-prefix" -> c.s3.artifactsPrefix
      ).flatMap { (p, v) =>
        val trimmed = v.stripPrefix("/").stripSuffix("/")
        if trimmed.isEmpty then Nil else real(p, trimmed, KeyPrefix, "key prefix")
      } ++
      fmt("neptune.endpoint", c.neptune.endpoint, Host, "host name (no scheme, no port)") ++
      (if c.neptune.port < 1 || c.neptune.port > 65535 then
         List(
           ValidationError(
             "neptune.port",
             "config.range",
             s"must be within [1,65535] but was ${c.neptune.port}"
           )
         )
       else Nil) ++
      pos("neptune.max-path-hops", c.neptune.maxPathHops) ++
      List(
        "dynamodb.metrics-table" -> c.dynamodb.metricsTable,
        "dynamodb.match-cache-table" -> c.dynamodb.matchCacheTable,
        "dynamodb.session-table" -> c.dynamodb.sessionTable,
        "dynamodb.audit-table" -> c.dynamodb.auditTable
      ).flatMap((p, v) => fmt(p, v, TableName, "DynamoDB table name")) ++
      fmt("vectors.bucket", c.vectors.bucket, VectorName, "S3 Vectors bucket name") ++
      fmt("vectors.index", c.vectors.index, VectorName, "S3 Vectors index name") ++
      (if c.vectors.dimension < 0 || c.vectors.dimension > 20000 then
         List(ValidationError("vectors.dimension", "config.range", "must be within [0,20000]"))
       else Nil) ++
      (if DistanceMetrics.contains(c.vectors.distanceMetric) then Nil
       else
         List(
           ValidationError(
             "vectors.distance-metric",
             "config.enum",
             s"must be one of ${DistanceMetrics.toList.sorted.mkString(",")}"
           )
         )) ++
      fmt("bedrock.region", c.bedrock.region, Region, "AWS Region") ++
      fmt("bedrock.embedding-model-id", c.bedrock.embeddingModelId, ModelId, "model ID") ++
      fmt("bedrock.generation-model-id", c.bedrock.generationModelId, ModelId, "model ID") ++
      pos("bedrock.max-output-tokens", c.bedrock.maxOutputTokens) ++
      (if c.bedrock.temperature >= 0.0 && c.bedrock.temperature <= 2.0 then Nil
       else List(ValidationError("bedrock.temperature", "config.range", "must be within [0,2]"))) ++
      Validation.nonBlank("er.policy-version", c.er.policyVersion) ++
      Validation.confidence("er.accept-threshold", c.er.acceptThreshold) ++
      Validation.confidence("er.reject-threshold", c.er.rejectThreshold) ++
      (if c.er.rejectThreshold >= c.er.acceptThreshold then
         List(
           ValidationError(
             "er.reject-threshold",
             "config.range",
             s"must be below er.accept-threshold (${c.er.acceptThreshold})"
           )
         )
       else Nil) ++
      pos("er.max-candidates-per-record", c.er.maxCandidatesPerRecord) ++
      Validation.nonBlank("graph.policy-version", c.graph.policyVersion) ++
      c.graph.windows.zipWithIndex.flatMap((w, i) =>
        GraphWindow.validate(s"graph.windows[$i]", w)
      ) ++
      (if c.graph.windows.distinct.size != c.graph.windows.size then
         List(ValidationError("graph.windows", "config.duplicate", "duplicate window"))
       else Nil) ++
      Validation.nonBlank("bridge.method", c.bridge.method) ++
      Validation.nonBlank("bridge.community-method", c.bridge.communityMethod) ++
      pos("bridge.sample-pivots", c.bridge.samplePivots) ++
      pos("bridge.max-iterations", c.bridge.maxIterations) ++
      pos("bridge.community-max-iterations", c.bridge.communityMaxIterations) ++
      pos("pipeline.max-input-records", c.pipeline.maxInputRecords) ++
      pos("pipeline.max-team-size", c.pipeline.maxTeamSize) ++
      pos("pipeline.max-block-size", c.pipeline.maxBlockSize) ++
      pos("pipeline.parallelism", c.pipeline.parallelism) ++
      pos("pipeline.shuffle-partitions", c.pipeline.shufflePartitions)

/** The result of a successful load. `sources` names the layers used (never their values). */
final case class LoadedConfig(config: ScholarChainConfig, configHash: String, sources: List[String])

/** Layered configuration loader. Precedence, highest first:
  *   1. environment variables `SCHOLARCHAIN_<PATH>`: `__` separates path segments, `_` becomes `-`,
  *      so `SCHOLARCHAIN_ER__ACCEPT_THRESHOLD` sets `scholarchain.er.accept-threshold`. A variable
  *      without `__` is not a configuration key (the loader's own `SCHOLARCHAIN_ENV` and
  *      `SCHOLARCHAIN_CONFIG_FILE`, and any other single-segment name, are ignored). A name with
  *      `__` that matches no key is an error, so typos are not silent. A list value is comma
  *      separated.
  *   2. JVM system properties `scholarchain.<path>`, for example
  *      `-Dscholarchain.er.accept-threshold=0.9`.
  *   3. The profile file: `SCHOLARCHAIN_CONFIG_FILE` (an explicit path, which must exist),
  *      otherwise the classpath resource `application-<env>.conf` with `env` from
  *      `SCHOLARCHAIN_ENV` (or the system property `scholarchain.env`), default `local`. A missing
  *      resource is an error unless the environment was not chosen explicitly.
  *   4. `reference.conf` (the defaults, with `UNSET` placeholders for values that have no safe
  *      default).
  *
  * The loader never reads credentials. It never throws: errors are returned.
  */
object ConfigLoader:
  val Unset = "UNSET"
  val EnvPrefix = "SCHOLARCHAIN_"
  val PropPrefix = "scholarchain."
  val EnvName = "SCHOLARCHAIN_ENV"
  val FileName = "SCHOLARCHAIN_CONFIG_FILE"
  val DefaultEnvironment = "local"
  private val Root = "scholarchain"
  private val EnvValid = "[a-z][a-z0-9-]{0,31}"
  private val ReservedProps = Set("env", "config-file")

  /** `SCHOLARCHAIN_ER__ACCEPT_THRESHOLD` -> `er.accept-threshold`. None if the name is not a config
    * key.
    */
  def envNameToPath(name: String): Option[String] =
    if name == null || !name.startsWith(EnvPrefix) then None
    else
      val rest = name.stripPrefix(EnvPrefix)
      if !rest.contains("__") then None
      else
        val parts = rest.toLowerCase(Locale.ROOT).split("__", -1).toList
        if parts.exists(p => p.isEmpty || !p.matches("[a-z0-9_]+")) then None
        else Some(parts.map(_.replace('_', '-')).mkString("."))

  /** Load from the real process environment and system properties. */
  def loadFromProcess(): Validated[LoadedConfig] =
    val props =
      System.getProperties.stringPropertyNames.asScala.map(k => k -> System.getProperty(k)).toMap
    load(sys.env, props)

  def load(
      env: Map[String, String],
      props: Map[String, String],
      classLoader: ClassLoader = classOf[ScholarChainConfig].getClassLoader
  ): Validated[LoadedConfig] =
    try loadUnsafe(env, props, classLoader)
    catch
      case e: ConfigException =>
        Left(
          List(
            ValidationError("config", "config.parse", Option(e.getMessage).getOrElse(e.toString))
          )
        )
      case NonFatal(e) =>
        Left(
          List(
            ValidationError("config", "config.failure", Option(e.getMessage).getOrElse(e.toString))
          )
        )

  private def loadUnsafe(
      env: Map[String, String],
      props: Map[String, String],
      cl: ClassLoader
  ): Validated[LoadedConfig] =
    val reference = ConfigFactory.parseResources(cl, "reference.conf").resolve()
    if !reference.hasPath(Root) then
      return Left(
        List(
          ValidationError(
            "reference.conf",
            "config.missing",
            "reference.conf with a 'scholarchain' section not found on the classpath"
          )
        )
      )

    val envName = env.get(EnvName).orElse(props.get(PropPrefix + "env"))
    val environment = envName.getOrElse(DefaultEnvironment)
    if !environment.matches(EnvValid) then
      return Left(
        List(ValidationError(EnvName, "config.env", s"environment name must match $EnvValid"))
      )

    // Layer 3: profile file
    val explicitFile =
      env.get(FileName).orElse(props.get(PropPrefix + "config-file")).filter(_.trim.nonEmpty)
    val strict = ConfigParseOptions.defaults().setAllowMissing(false)
    val (fileLayer, fileSource) = explicitFile match
      case Some(path) =>
        (ConfigFactory.parseFile(new File(path), strict), s"file $path")
      case None =>
        val resource = s"application-$environment.conf"
        if envName.isDefined then
          (ConfigFactory.parseResources(cl, resource, strict), s"resource $resource")
        else (ConfigFactory.parseResources(cl, resource), s"resource $resource")

    // Layers 2 and 1: system properties and environment variables, checked against known keys
    val propPairs = props.toList
      .filter((k, _) => k.startsWith(PropPrefix))
      .map((k, v) => k.stripPrefix(PropPrefix) -> v)
      .filterNot((k, _) => ReservedProps.contains(k))
    val envPairs = env.toList.flatMap((k, v) => envNameToPath(k).map(p => p -> v))
    val unknown =
      (propPairs.map((p, _) => ("system property", s"$PropPrefix$p", p)) ++
        envPairs.map((p, _) => ("environment variable", s"$p", p)))
        .filterNot((_, _, path) => reference.hasPath(s"$Root.$path"))
    if unknown.nonEmpty then
      return Left(
        unknown.map((kind, name, path) =>
          ValidationError(
            path,
            "config.unknown-key",
            s"$kind '$name' does not match any configuration key"
          )
        )
      )
    def overlay(pairs: List[(String, String)]): Config =
      pairs.sortBy(_._1).foldLeft(ConfigFactory.empty()) { case (acc, (path, raw)) =>
        val isList = reference.getValue(s"$Root.$path").valueType == ConfigValueType.LIST
        val value: AnyRef =
          if isList then raw.split(",").toList.map(_.trim).filter(_.nonEmpty).asJava else raw
        acc.withValue(s"$Root.$path", ConfigValueFactory.fromAnyRef(value))
      }

    val merged = overlay(envPairs)
      .withFallback(overlay(propPairs))
      .withFallback(fileLayer)
      .withFallback(reference)
      .withValue(s"$Root.environment", ConfigValueFactory.fromAnyRef(environment))
      .resolve()

    val root = merged.getConfig(Root)
    parse(root).flatMap { cfg =>
      val errors = ScholarChainConfig.validate(cfg)
      if errors.nonEmpty then Left(errors)
      else
        val sources = List(
          "reference.conf",
          fileSource,
          s"system properties (${propPairs.size} keys)",
          s"environment variables (${envPairs.size} keys)"
        )
        Right(LoadedConfig(cfg, hashOf(root), sources))
    }

  /** SHA-256 of the sorted `path=value` lines of the resolved configuration. Holds no secrets. */
  def hashOf(root: Config): String =
    val lines = root.entrySet.asScala.toList
      .map(e => s"${e.getKey}=${e.getValue.render(ConfigRenderOptions.concise())}")
      .sorted
    Hashing.textHash(lines.mkString("\n"))

  private def parseWindow(path: String, s: String): Validated[GraphWindow] =
    val m = "(\\d{4})-(\\d{4})".r
    s.trim match
      case m(a, b) => Right(GraphWindow(a.toInt, b.toInt))
      case other =>
        Left(
          List(
            ValidationError(
              path,
              "config.window",
              s"window must look like '2015-2024' but was '${Validation.abbreviate(other)}'"
            )
          )
        )

  private def section[A](name: String)(f: => A): Validated[A] =
    try Right(f)
    catch
      case e: ConfigException =>
        Left(List(ValidationError(name, "config.type", Option(e.getMessage).getOrElse(e.toString))))

  private def parse(c: Config): Validated[ScholarChainConfig] =
    for
      version <- section("config-schema-version")(c.getInt("config-schema-version"))
      environment <- section("environment")(c.getString("environment"))
      aws <- section("aws")(AwsConfig(c.getString("aws.region")))
      s3 <- section("s3")(
        S3Config(
          c.getString("s3.bucket"),
          c.getString("s3.base-prefix"),
          c.getString("s3.raw-prefix"),
          c.getString("s3.text-prefix"),
          c.getString("s3.artifacts-prefix")
        )
      )
      neptune <- section("neptune")(
        NeptuneConfig(
          c.getString("neptune.endpoint"),
          c.getInt("neptune.port"),
          c.getBoolean("neptune.iam-auth"),
          c.getInt("neptune.max-path-hops")
        )
      )
      dynamodb <- section("dynamodb")(
        DynamoDbConfig(
          c.getString("dynamodb.metrics-table"),
          c.getString("dynamodb.match-cache-table"),
          c.getString("dynamodb.session-table"),
          c.getString("dynamodb.audit-table")
        )
      )
      vectors <- section("vectors")(
        VectorsConfig(
          c.getString("vectors.bucket"),
          c.getString("vectors.index"),
          c.getInt("vectors.dimension"),
          c.getString("vectors.distance-metric")
        )
      )
      bedrock <- section("bedrock")(
        BedrockConfig(
          c.getString("bedrock.region"),
          c.getString("bedrock.embedding-model-id"),
          c.getString("bedrock.generation-model-id"),
          c.getInt("bedrock.max-output-tokens"),
          c.getDouble("bedrock.temperature")
        )
      )
      er <- section("er")(
        ErConfig(
          c.getString("er.policy-version"),
          c.getDouble("er.accept-threshold"),
          c.getDouble("er.reject-threshold"),
          c.getInt("er.max-candidates-per-record")
        )
      )
      graphRaw <- section("graph")(
        (c.getString("graph.policy-version"), c.getStringList("graph.windows").asScala.toList)
      )
      graph <- {
        val parsed = graphRaw._2.zipWithIndex.map((w, i) => parseWindow(s"graph.windows[$i]", w))
        val errors = parsed.flatMap(_.left.toOption.toList.flatten)
        if errors.nonEmpty then Left(errors)
        else Right(GraphConfig(graphRaw._1, parsed.flatMap(_.toOption)))
      }
      bridge <- section("bridge")(
        BridgeConfig(
          c.getString("bridge.method"),
          c.getInt("bridge.sample-pivots"),
          c.getInt("bridge.max-iterations"),
          c.getLong("bridge.seed"),
          c.getString("bridge.community-method"),
          c.getInt("bridge.community-max-iterations")
        )
      )
      pipeline <- section("pipeline")(
        PipelineConfig(
          c.getString("pipeline.data-root"),
          c.getLong("pipeline.max-input-records"),
          c.getInt("pipeline.max-team-size"),
          c.getInt("pipeline.max-block-size"),
          c.getInt("pipeline.parallelism"),
          c.getInt("pipeline.shuffle-partitions")
        )
      )
    yield ScholarChainConfig(
      version,
      environment,
      aws,
      s3,
      neptune,
      dynamodb,
      vectors,
      bedrock,
      er,
      graph,
      bridge,
      pipeline
    )
