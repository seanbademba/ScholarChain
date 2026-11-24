package io.scholarchain.core

/** An enum value that is a stable lowercase string on the wire. Never rename a `wire` value. */
trait WireEnum:
  def wire: String

/** Shared companion behaviour: wire lookup and the uPickle codec that rejects unknown values. */
abstract class WireEnumCompanion[E <: WireEnum](typeName: String, all: () => Seq[E]):
  given rw: ScholarJson.ReadWriter[E] = ScholarJson.wireEnum[E](typeName, all())
  def wireValues: List[String] = all().map(_.wire).toList
  def fromWire(s: String): Option[E] = all().find(_.wire == s)

/** Source datasets. The wire value equals the dataset manifest id
  * (`datasets/dataset-manifest.yaml`: dblp, openalex, crossref, orcid, semantic-scholar), so it may
  * contain a hyphen. `provenance. sourceDataset` of a source-bound record equals this wire value.
  */
enum SourceType(val wire: String) extends WireEnum:
  case Dblp extends SourceType("dblp")
  case OpenAlex extends SourceType("openalex")
  case Orcid extends SourceType("orcid")
  case Crossref extends SourceType("crossref")
  case SemanticScholar extends SourceType("semantic-scholar")
  case Arxiv extends SourceType("arxiv")
  case OpenCitations extends SourceType("opencitations")
  case S2orc extends SourceType("s2orc")
  case PapersWithCode extends SourceType("papers_with_code")
  case Derived extends SourceType("derived")

object SourceType extends WireEnumCompanion[SourceType]("SourceType", () => SourceType.values.toSeq)

/** What a Hadoop blocking job pairs up for entity resolution. `mention-to-mention` and
  * `work-to-work` are symmetric (the pair is stored in canonical order). `mention-to-external-
  * researcher` pairs a mention (left) with an already identified researcher (right, for example an
  * ORCID researcher).
  */
enum MatchCandidateKind(val wire: String, val symmetric: Boolean) extends WireEnum:
  case MentionToMention extends MatchCandidateKind("mention-to-mention", true)
  case MentionToExternalResearcher
      extends MatchCandidateKind("mention-to-external-researcher", false)
  case WorkToWork extends MatchCandidateKind("work-to-work", true)

  def leftKind: IdKind = this match
    case MentionToMention | MentionToExternalResearcher => IdKinds.Mention
    case WorkToWork => IdKinds.Work

  def rightKind: IdKind = this match
    case MentionToMention => IdKinds.Mention
    case MentionToExternalResearcher => IdKinds.Researcher
    case WorkToWork => IdKinds.Work

object MatchCandidateKind
    extends WireEnumCompanion[MatchCandidateKind](
      "MatchCandidateKind",
      () => MatchCandidateKind.values.toSeq
    )

enum MatchOutcome(val wire: String) extends WireEnum:
  case Accepted extends MatchOutcome("accepted")
  case Rejected extends MatchOutcome("rejected")
  case Unresolved extends MatchOutcome("unresolved")
  case Conflict extends MatchOutcome("conflict")

object MatchOutcome
    extends WireEnumCompanion[MatchOutcome]("MatchOutcome", () => MatchOutcome.values.toSeq)

enum EvidenceType(val wire: String) extends WireEnum:
  case WorkRecord extends EvidenceType("work_record")
  case TextChunk extends EvidenceType("text_chunk")
  case GraphPath extends EvidenceType("graph_path")
  case CoauthorEdge extends EvidenceType("coauthor_edge")
  case ResearcherMetric extends EvidenceType("researcher_metric")
  case IdentityMatch extends EvidenceType("identity_match")

object EvidenceType
    extends WireEnumCompanion[EvidenceType]("EvidenceType", () => EvidenceType.values.toSeq)

enum CollaborationMetric(val wire: String) extends WireEnum:
  case PublicationCount extends CollaborationMetric("publication_count")
  case DistinctCoauthors extends CollaborationMetric("distinct_coauthors")
  case TotalCoauthorOccurrences extends CollaborationMetric("total_coauthor_occurrences")
  case AverageCoauthorsPerPaper extends CollaborationMetric("average_coauthors_per_paper")
  case MaxCoauthorsOnPaper extends CollaborationMetric("max_coauthors_on_paper")
  case WeightedDegree extends CollaborationMetric("weighted_degree")
  case Component extends CollaborationMetric("component")
  case Community extends CollaborationMetric("community")
  case BridgeScore extends CollaborationMetric("bridge_score")
  case Coreness extends CollaborationMetric("coreness")

object CollaborationMetric
    extends WireEnumCompanion[CollaborationMetric](
      "CollaborationMetric",
      () => CollaborationMetric.values.toSeq
    )

enum QueryOperation(val wire: String) extends WireEnum:
  case RankResearchers extends QueryOperation("rank_researchers")
  case ResearcherProfile extends QueryOperation("researcher_profile")
  case DirectCollaboration extends QueryOperation("direct_collaboration")
  case ShortestPath extends QueryOperation("shortest_path")
  case CommunityMembership extends QueryOperation("community_membership")
  case BridgeAnalysis extends QueryOperation("bridge_analysis")
  case TemporalTrend extends QueryOperation("temporal_trend")
  case TeamSizeStatistics extends QueryOperation("team_size_statistics")
  case EvidenceLookup extends QueryOperation("evidence_lookup")

object QueryOperation
    extends WireEnumCompanion[QueryOperation]("QueryOperation", () => QueryOperation.values.toSeq)

enum VerificationStatus(val wire: String) extends WireEnum:
  case Supported extends VerificationStatus("supported")
  case PartiallySupported extends VerificationStatus("partially_supported")
  case Unsupported extends VerificationStatus("unsupported")
  case Contradicted extends VerificationStatus("contradicted")
  case Unverified extends VerificationStatus("unverified")

object VerificationStatus
    extends WireEnumCompanion[VerificationStatus](
      "VerificationStatus",
      () => VerificationStatus.values.toSeq
    )

/** Graph node classes (README "Research graph model"). */
enum NodeClass(val wire: String) extends WireEnum:
  case Researcher extends NodeClass("researcher")
  case AuthorMention extends NodeClass("author_mention")
  case Work extends NodeClass("work")
  case Venue extends NodeClass("venue")
  case Institution extends NodeClass("institution")
  case Topic extends NodeClass("topic")
  case TextChunk extends NodeClass("text_chunk")
  case DatasetSnapshot extends NodeClass("dataset_snapshot")

object NodeClass extends WireEnumCompanion[NodeClass]("NodeClass", () => NodeClass.values.toSeq)

/** Graph edge classes. `COAUTHORED_WITH` is the only undirected logical relationship. */
enum EdgeClass(val wire: String, val undirected: Boolean) extends WireEnum:
  case Authored extends EdgeClass("authored", false)
  case ResolvesTo extends EdgeClass("resolves_to", false)
  case CoauthoredWith extends EdgeClass("coauthored_with", true)
  case PublishedIn extends EdgeClass("published_in", false)
  case AffiliatedWith extends EdgeClass("affiliated_with", false)
  case HasTopic extends EdgeClass("has_topic", false)
  case DerivedFrom extends EdgeClass("derived_from", false)
  case SupportedBy extends EdgeClass("supported_by", false)

  /** The label used by graph stores: upper snake case, for example `COAUTHORED_WITH`. */
  def label: String = wire.toUpperCase(java.util.Locale.ROOT)

object EdgeClass extends WireEnumCompanion[EdgeClass]("EdgeClass", () => EdgeClass.values.toSeq)
