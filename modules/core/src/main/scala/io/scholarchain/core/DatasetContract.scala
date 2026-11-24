package io.scholarchain.core

import java.util.Locale

/** The type of one field of a persisted record, as plain data (no library types).
  *
  * Mapping to Spark: `Str` is StringType, `Int32` IntegerType, `Int64` LongType, `Float64`
  * DoubleType, `Bool` BooleanType, `ArrayOf` ArrayType (elements never null), `StructOf`
  * StructType, `MapOf` MapType(StringType, value). Enums are `Str` (lowercase wire strings).
  */
enum FieldType:
  case Str
  case Int32
  case Int64
  case Float64
  case Bool
  case ArrayOf(element: FieldType)
  case StructOf(fields: List[FieldSpec])
  case MapOf(value: FieldType)

  /** Compact text form, for example `array<string>` or `map<string,double>`. */
  def render: String = this match
    case Str => "string"
    case Int32 => "int"
    case Int64 => "long"
    case Float64 => "double"
    case Bool => "boolean"
    case ArrayOf(e) => s"array<${e.render}>"
    case StructOf(fs) =>
      fs.map(f => s"${f.name}:${f.tpe.render}${if f.nullable then "?" else ""}")
        .mkString("struct<", ",", ">")
    case MapOf(v) => s"map<string,${v.render}>"

/** A field: its JSON key, its type, and whether the key may be null (an `Option` in Scala). A
  * nullable field is always written (as `null` when empty) and may be absent when read.
  */
final case class FieldSpec(name: String, tpe: FieldType, nullable: Boolean)

/** A persisted dataset: where it lives, how it is partitioned, and its ordered field list.
  *
  * Layout: `<root>/<zone>/<name>/v<schemaVersion>/<k1>=<v1>/<k2>=<v2>/.../<fileGlob>` where
  * `<root>` is configurable (an `s3://bucket/prefix` URI or a local directory) and the partition
  * keys are `partitionKeys` in order. Every output path contains the run (`run=<pathToken>`, see
  * [[RunId.pathToken]]), so a rerun with a new run ID never overwrites earlier output, and the same
  * run ID rewrites the same path (idempotent). Source-bound datasets also carry the dataset
  * `source` and `snapshot` partitions.
  *
  * File format, see [[DatasetFormat]]. `jsonl` (JSON Lines, UTF-8, one compact record per line,
  * optionally gzip, suffix `.gz`) is the interchange format that every module and every storage
  * loader reads: all `curated` datasets use it. `parquet` is used only by the `analytics` zone
  * tables that Spark writes for analytics (same field list as the JSONL twin, column names are the
  * field names). A reader builds its schema from `fields`, in order. The zone and name together
  * identify a dataset: an `analytics` table shares its name with its `curated` JSONL twin.
  *
  * @param producer
  *   the module that writes the dataset (`hadoop`, `entityResolution`, `sparkAnalytics`)
  * @param uniqueKey
  *   field names whose combination is unique within one run (empty: no uniqueness guarantee)
  */
final case class DatasetContract(
    name: String,
    recordType: String,
    schemaVersion: Int,
    producer: String,
    zone: String,
    partitionKeys: List[String],
    fileGlob: String,
    format: String,
    uniqueKey: List[String],
    fields: List[FieldSpec]
):
  def fieldNames: List[String] = fields.map(_.name)

  /** The documented path pattern, for example
    * `s3://b/p/curated/coauthor-pairs/v1/source=<source>/.../part-*.jsonl`.
    */
  def pathTemplate(root: String): String =
    (List(root.stripSuffix("/"), zone, name, s"v$schemaVersion") ++ partitionKeys.map(k =>
      s"$k=<$k>"
    ) :+ fileGlob)
      .mkString("/")

  /** The directory of one partition. `values` must hold exactly the partition keys, each a safe
    * token.
    */
  def directory(root: String, values: Map[String, String]): Validated[String] =
    val missing = partitionKeys.filterNot(values.contains)
    val extra = values.keys.toList.filterNot(partitionKeys.contains)
    val bad = values.toList.filterNot((_, v) => DatasetContract.SafeToken.matches(v))
    val errors =
      missing.map(k => ValidationError(k, "path.partition", s"missing partition value '$k'")) ++
        extra.map(k => ValidationError(k, "path.partition", s"unknown partition key '$k'")) ++
        bad.map((k, v) =>
          ValidationError(
            k,
            "path.token",
            s"partition value '${Validation.abbreviate(v)}' must match ${DatasetContract.SafeToken.pattern.pattern}"
          )
        ) ++
        (if root == null || root.trim.isEmpty then
           List(ValidationError("root", "required", "root must not be blank"))
         else Nil)
    if errors.nonEmpty then Left(errors)
    else
      Right(
        (List(root.stripSuffix("/"), zone, name, s"v$schemaVersion") ++ partitionKeys.map(k =>
          s"$k=${values(k)}"
        ))
          .mkString("/")
      )

  /** The glob that selects the data files of one partition. */
  def fileGlobFor(root: String, values: Map[String, String]): Validated[String] =
    directory(root, values).map(_ + "/" + fileGlob)

/** The file formats a dataset may use. */
object DatasetFormat:
  val Jsonl = "jsonl"
  val Json = "json"
  val Parquet = "parquet"
  val all: List[String] = List(Jsonl, Json, Parquet)

  /** The data file glob that goes with a format. */
  def glob(format: String): String = format match
    case Jsonl => "part-*.jsonl"
    case Parquet => "part-*.parquet"
    case _ => "manifest.json"

object DatasetContract:
  /** A path-safe partition value: no slash, no colon, no wildcard. */
  val SafeToken: scala.util.matching.Regex = "[A-Za-z0-9][A-Za-z0-9._-]{0,127}".r

/** The registry of every persisted dataset. Hadoop, entity resolution and Spark build their readers
  * and writers from these entries; a cross-module test proves that the Spark schema agrees.
  */
object DatasetContracts:
  import FieldType.*

  private def f(name: String, t: FieldType) = FieldSpec(name, t, nullable = false)
  private def o(name: String, t: FieldType) = FieldSpec(name, t, nullable = true)

  val provenanceFields: List[FieldSpec] = List(
    f("sourceDataset", Str),
    f("sourceRecordId", Str),
    f("sourceSnapshot", Str),
    f("runId", Str),
    f("codeVersion", Str),
    f("schemaVersion", Int32)
  )
  private val provenance = f("provenance", StructOf(provenanceFields))

  val authorMentionFields: List[FieldSpec] = List(
    f("mentionId", Str),
    f("workId", Str),
    f("position", Int32),
    f("rawName", Str),
    f("normalizedName", Str),
    o("orcid", Str),
    o("sourceAuthorId", Str),
    o("affiliationRaw", Str),
    o("institutionId", Str),
    provenance
  )

  val workFields: List[FieldSpec] = List(
    f("workId", Str),
    f("source", Str),
    f("sourceRecordId", Str),
    f("title", Str),
    f("normalizedTitle", Str),
    o("year", Int32),
    o("venueId", Str),
    o("venueName", Str),
    o("workType", Str),
    o("doi", Str),
    o("arxivId", Str),
    f("links", ArrayOf(Str)),
    f("topicIds", ArrayOf(Str)),
    f("authors", ArrayOf(StructOf(authorMentionFields))),
    o("abstractTextRef", Str),
    provenance
  )

  val publicationTeamFields: List[FieldSpec] = List(
    f("workId", Str),
    o("year", Int32),
    o("venueId", Str),
    f("teamSize", Int32),
    f(
      "authors",
      ArrayOf(
        StructOf(
          List(f("position", Int32), f("mentionId", Str), f("normalizedName", Str), o("orcid", Str))
        )
      )
    ),
    provenance
  )

  val coauthorPairFields: List[FieldSpec] = List(
    f("workId", Str),
    o("year", Int32),
    f("mentionA", Str),
    f("mentionB", Str),
    f("positionA", Int32),
    f("positionB", Int32),
    f("teamSize", Int32),
    provenance
  )

  val rejectFields: List[FieldSpec] = List(
    f("stage", Str),
    f("reasonCode", Str),
    f("reasonDetail", Str),
    o("rawSnippet", Str),
    provenance
  )

  val venueFields: List[FieldSpec] = List(
    f("venueId", Str),
    f("name", Str),
    f("normalizedName", Str),
    o("acronym", Str),
    o("venueType", Str),
    provenance
  )

  val institutionFields: List[FieldSpec] = List(
    f("institutionId", Str),
    f("name", Str),
    f("normalizedName", Str),
    o("countryCode", Str),
    f("externalIds", MapOf(Str)),
    provenance
  )

  val topicFields: List[FieldSpec] = List(
    f("topicId", Str),
    f("name", Str),
    f("normalizedName", Str),
    o("parentTopicId", Str),
    provenance
  )

  val matchCandidateFields: List[FieldSpec] = List(
    f("candidateId", Str),
    f("kind", Str),
    f("leftId", Str),
    f("rightId", Str),
    f("blockingKey", Str),
    f("blockingKeyType", Str),
    f("exactIdentifierEvidence", MapOf(Str)),
    f("sourceDatasets", ArrayOf(Str)),
    f("features", MapOf(Float64)),
    f("candidateBlockSize", Int32),
    f("policyVersion", Str),
    provenance
  )

  val matchDecisionFields: List[FieldSpec] = List(
    f("sourceId", Str),
    f("targetId", Str),
    f("features", MapOf(Float64)),
    f("rulesFired", ArrayOf(Str)),
    f("decision", Str),
    f("confidence", Float64),
    f("reasonCodes", ArrayOf(Str)),
    f("policyVersion", Str),
    o("modelVersion", Str),
    f("runId", Str),
    f("decidedAt", Str),
    provenance
  )

  val canonicalResearcherFields: List[FieldSpec] = List(
    f("researcherId", Str),
    f("displayName", Str),
    o("orcid", Str),
    f("nameVariants", ArrayOf(Str)),
    f("institutionIds", ArrayOf(Str)),
    f("mentionCount", Int64),
    f("resolutionPolicyVersion", Str),
    f("confidence", Float64),
    provenance
  )

  val authorshipFields: List[FieldSpec] = List(
    f("workId", Str),
    f("researcherId", Str),
    f("mentionId", Str),
    f("position", Int32),
    o("year", Int32),
    f("matchConfidence", Float64),
    provenance
  )

  val coauthorEdgeFields: List[FieldSpec] = List(
    f("edgeId", Str),
    f("researcherA", Str),
    f("researcherB", Str),
    f("jointPublicationCount", Int64),
    f("firstCollaborationYear", Int32),
    f("lastCollaborationYear", Int32),
    f("representativeWorkIds", ArrayOf(Str)),
    f("windowStartYear", Int32),
    f("windowEndYear", Int32),
    f("policyVersion", Str),
    o("minMatchConfidence", Float64),
    provenance
  )

  val researcherMetricsFields: List[FieldSpec] = List(
    f("researcherId", Str),
    f("publicationCount", Int64),
    f("distinctCoauthorCount", Int64),
    f("totalCoauthorOccurrences", Int64),
    f("averageCoauthorsPerPaper", Float64),
    f("maximumCoauthorsOnOnePaper", Int64),
    f("maxTeamWorkIds", ArrayOf(Str)),
    f("weightedDegree", Float64),
    f("componentId", Str),
    o("communityId", Str),
    o("distinctCommunitiesConnected", Int64),
    o("bridgeScore", Float64),
    o("bridgeMethod", Str),
    o("coreness", Int32),
    f("windowStartYear", Int32),
    f("windowEndYear", Int32),
    f("policyVersion", Str),
    provenance
  )

  val graphNodeFields: List[FieldSpec] = List(
    f("nodeId", Str),
    f("nodeType", Str),
    f("label", Str),
    f("properties", MapOf(Str)),
    provenance
  )

  val graphEdgeFields: List[FieldSpec] = List(
    f("edgeId", Str),
    f("fromId", Str),
    f("edgeType", Str),
    f("toId", Str),
    f("properties", MapOf(Str)),
    o("windowStartYear", Int32),
    o("windowEndYear", Int32),
    provenance
  )

  val runManifestFields: List[FieldSpec] = List(
    f("runId", Str),
    f("stage", Str),
    f("codeVersion", Str),
    f("configHash", Str),
    f("nonce", Str),
    f(
      "inputs",
      ArrayOf(StructOf(List(f("dataset", Str), f("snapshot", Str), f("checksumSha256", Str))))
    ),
    f("createdAt", Str),
    f("schemaVersion", Int32)
  )

  private val bySource = List("source", "snapshot", "run")
  private val byRun = List("run")
  private val byRunWindow = List("run", "window")

  private def ds(
      name: String,
      recordType: String,
      family: SchemaFamily,
      producer: String,
      parts: List[String],
      unique: List[String],
      fields: List[FieldSpec],
      zone: String = "curated",
      format: String = DatasetFormat.Jsonl
  ) = DatasetContract(
    name,
    recordType,
    family.current,
    producer,
    zone,
    parts,
    DatasetFormat.glob(format),
    format,
    unique,
    fields
  )

  val normalizedWorks: DatasetContract =
    ds(
      "normalized-works",
      "WorkRecord",
      SchemaVersions.Work,
      "hadoop",
      bySource,
      List("workId"),
      workFields
    )
  val authorMentions: DatasetContract =
    ds(
      "author-mentions",
      "AuthorMention",
      SchemaVersions.AuthorMention,
      "hadoop",
      bySource,
      List("mentionId"),
      authorMentionFields
    )
  val publicationTeams: DatasetContract =
    ds(
      "publication-teams",
      "PublicationTeam",
      SchemaVersions.PublicationTeam,
      "hadoop",
      bySource,
      List("workId"),
      publicationTeamFields
    )
  val coauthorPairs: DatasetContract =
    ds(
      "coauthor-pairs",
      "CoauthorPairCandidate",
      SchemaVersions.CoauthorPair,
      "hadoop",
      bySource,
      List("workId", "mentionA", "mentionB"),
      coauthorPairFields
    )
  val rejects: DatasetContract =
    ds("rejects", "RejectRecord", SchemaVersions.Reject, "hadoop", bySource, Nil, rejectFields)
  val venues: DatasetContract =
    ds("venues", "Venue", SchemaVersions.Venue, "hadoop", bySource, List("venueId"), venueFields)
  val institutions: DatasetContract =
    ds(
      "institutions",
      "Institution",
      SchemaVersions.Institution,
      "hadoop",
      bySource,
      List("institutionId"),
      institutionFields
    )
  val topics: DatasetContract =
    ds("topics", "Topic", SchemaVersions.Topic, "hadoop", bySource, List("topicId"), topicFields)
  val matchCandidates: DatasetContract =
    ds(
      "match-candidates",
      "MatchCandidate",
      SchemaVersions.MatchCandidate,
      "hadoop",
      bySource,
      List("candidateId"),
      matchCandidateFields
    )
  val matchDecisions: DatasetContract =
    ds(
      "match-decisions",
      "MatchDecision",
      SchemaVersions.MatchDecision,
      "entityResolution",
      byRun,
      List("sourceId", "targetId", "policyVersion"),
      matchDecisionFields
    )
  val canonicalResearchers: DatasetContract =
    ds(
      "canonical-researchers",
      "CanonicalResearcher",
      SchemaVersions.CanonicalResearcher,
      "entityResolution",
      byRun,
      List("researcherId"),
      canonicalResearcherFields
    )
  val authorships: DatasetContract =
    ds(
      "authorships",
      "AuthorshipRecord",
      SchemaVersions.Authorship,
      "entityResolution",
      byRun,
      List("workId", "mentionId"),
      authorshipFields
    )
  val coauthorEdges: DatasetContract =
    ds(
      "coauthor-edges",
      "CoauthorEdge",
      SchemaVersions.CoauthorEdge,
      "sparkAnalytics",
      byRunWindow,
      List("edgeId"),
      coauthorEdgeFields
    )
  val researcherMetrics: DatasetContract =
    ds(
      "researcher-metrics",
      "ResearcherMetrics",
      SchemaVersions.ResearcherMetrics,
      "sparkAnalytics",
      byRunWindow,
      List("researcherId", "windowStartYear", "windowEndYear"),
      researcherMetricsFields
    )

  /** Parquet analytics tables (zone `analytics`): the same records as the JSONL twins above, in the
    * layout Spark analytics reads and writes. The JSONL twins stay the interchange storage.
    */
  val researcherMetricsAnalytics: DatasetContract =
    ds(
      "researcher-metrics",
      "ResearcherMetrics",
      SchemaVersions.ResearcherMetrics,
      "sparkAnalytics",
      byRunWindow,
      List("researcherId", "windowStartYear", "windowEndYear"),
      researcherMetricsFields,
      zone = "analytics",
      format = DatasetFormat.Parquet
    )
  val coauthorEdgesAnalytics: DatasetContract =
    ds(
      "coauthor-edges",
      "CoauthorEdge",
      SchemaVersions.CoauthorEdge,
      "sparkAnalytics",
      byRunWindow,
      List("edgeId"),
      coauthorEdgeFields,
      zone = "analytics",
      format = DatasetFormat.Parquet
    )

  val graphNodes: DatasetContract =
    ds(
      "graph-nodes",
      "GraphNode",
      SchemaVersions.GraphNode,
      "sparkAnalytics",
      byRun,
      List("nodeId"),
      graphNodeFields
    )
  val graphEdges: DatasetContract =
    ds(
      "graph-edges",
      "GraphEdge",
      SchemaVersions.GraphEdge,
      "sparkAnalytics",
      byRun,
      List("edgeId"),
      graphEdgeFields
    )
  val runManifests: DatasetContract = DatasetContract(
    "run-manifests",
    "RunManifest",
    SchemaVersions.RunManifest.current,
    "pipeline",
    "manifests",
    byRun,
    "manifest.json",
    "json",
    List("runId"),
    runManifestFields
  )

  val all: List[DatasetContract] = List(
    normalizedWorks,
    authorMentions,
    publicationTeams,
    coauthorPairs,
    rejects,
    venues,
    institutions,
    topics,
    matchCandidates,
    matchDecisions,
    canonicalResearchers,
    authorships,
    coauthorEdges,
    researcherMetrics,
    graphNodes,
    graphEdges,
    runManifests,
    coauthorEdgesAnalytics,
    researcherMetricsAnalytics
  )

  /** The first dataset of that name: the `curated` (JSONL interchange) one when a Parquet analytics
    * twin exists. Use [[byZoneAndName]] to pick the twin.
    */
  def byName(name: String): Option[DatasetContract] = all.find(_.name == name)

  def byZoneAndName(zone: String, name: String): Option[DatasetContract] =
    all.find(d => d.zone == zone && d.name == name)

  /** Partition value for the `window` key of an edge or metric dataset, for example `2015-2024`. */
  def windowToken(w: GraphWindow): Validated[String] =
    Validation.toValidated(s"${w.startYear}-${w.endYear}", GraphWindow.validate("window", w))

  /** Partition value for the `run` key: the run ID without its colons (see [[RunId.pathToken]]). */
  def runToken(runId: String): Validated[String] = RunId.pathToken(runId)

  /** A dataset name uses lowercase letters, digits and hyphens only. */
  def isValidName(name: String): Boolean =
    name.nonEmpty && name == name.toLowerCase(Locale.ROOT) && name.matches("[a-z0-9-]+")
