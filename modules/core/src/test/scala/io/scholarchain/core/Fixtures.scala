package io.scholarchain.core

import scala.collection.immutable.SortedMap

/** One representative, valid sample of every record type. The same values feed the golden files. */
object Fixtures:

  def ok[A](v: Validated[A]): A = v match
    case Right(a) => a
    case Left(e) => throw new AssertionError(s"fixture is invalid: ${e.mkString("; ")}")

  val snapshot = "2025-01-01"
  val orcid = "0000-0002-1825-0097"
  val inputs: Vector[InputSnapshot] = Vector(InputSnapshot("dblp", snapshot, "a" * 64))
  val runId: String = ok(RunId.of("abc123", "cfg456", "nonce-1", inputs))

  def prov(fam: SchemaFamily, rec: String = "journals/jacm/Smith20"): Provenance =
    Provenance("dblp", rec, snapshot, runId, "abc123", fam.current)

  val workId: String = ok(WorkId.dblp("journals/jacm/Smith20"))
  val venueId = "venue:dblp:journals/jacm"
  val institutionId = "inst:openalex:I123456789"
  val topicId = "topic:openalex:T10001"

  def mention(pos: Int, raw: String, norm: String, orc: Option[String] = None): AuthorMention =
    AuthorMention(
      mentionId = ok(MentionId.of(workId, pos)),
      workId = workId,
      position = pos,
      rawName = raw,
      normalizedName = norm,
      orcid = orc,
      sourceAuthorId = Some(s"dblp-author-$pos"),
      affiliationRaw = None,
      institutionId = None,
      provenance = prov(SchemaVersions.AuthorMention)
    )

  val authors: Vector[AuthorMention] = Vector(
    mention(1, "Ada Lovelace", "ada lovelace", Some(orcid)),
    mention(2, "Charles Babbage", "charles babbage"),
    mention(3, "Grace Hopper", "grace hopper")
  )

  val work: WorkRecord = WorkRecord(
    workId = workId,
    source = SourceType.Dblp,
    sourceRecordId = "journals/jacm/Smith20",
    title = "On Computable Collaboration",
    normalizedTitle = "on computable collaboration",
    year = Some(2020),
    venueId = Some(venueId),
    venueName = Some("J. ACM"),
    workType = Some("article"),
    doi = Some("10.1000/jacm.2020.1"),
    arxivId = None,
    links = Vector("https://doi.org/10.1000/jacm.2020.1"),
    topicIds = Vector.empty,
    authors = authors,
    abstractTextRef = None,
    provenance = prov(SchemaVersions.Work)
  )

  val team: PublicationTeam = PublicationTeam(
    workId = workId,
    year = Some(2020),
    venueId = Some(venueId),
    teamSize = 3,
    authors = authors.map(a => TeamAuthor(a.position, a.mentionId, a.normalizedName, a.orcid)),
    provenance = prov(SchemaVersions.PublicationTeam)
  )

  val pair: CoauthorPairCandidate = Pairs.candidates(team).next()

  val researcherA: String = ok(ResearcherId.fromOrcid(orcid))
  val researcherB: String = ok(ResearcherId.scholarChain("cluster-1"))
  val policy = "graph-policy-v1"

  val edge: CoauthorEdge = CoauthorEdge(
    edgeId = ok(CoauthorEdgeId.of(researcherA, researcherB, 2015, 2024, policy)),
    researcherA = researcherA,
    researcherB = researcherB,
    jointPublicationCount = 3L,
    firstCollaborationYear = 2018,
    lastCollaborationYear = 2023,
    representativeWorkIds = Vector(workId),
    windowStartYear = 2015,
    windowEndYear = 2024,
    policyVersion = policy,
    minMatchConfidence = Some(0.97),
    provenance = prov(SchemaVersions.CoauthorEdge)
  )

  val metrics: ResearcherMetrics = ResearcherMetrics(
    researcherId = researcherA,
    publicationCount = 12L,
    distinctCoauthorCount = 7L,
    totalCoauthorOccurrences = 20L,
    averageCoauthorsPerPaper = 1.75,
    maximumCoauthorsOnOnePaper = 4L,
    maxTeamWorkIds = Vector(workId),
    weightedDegree = 11.5,
    componentId = "component-0001",
    communityId = Some("community-0007"),
    distinctCommunitiesConnected = Some(2L),
    bridgeScore = Some(0.125),
    bridgeMethod = Some("approximate-betweenness"),
    coreness = Some(3),
    windowStartYear = 2015,
    windowEndYear = 2024,
    policyVersion = policy,
    provenance = prov(SchemaVersions.ResearcherMetrics)
  )

  val candidatePolicy = "block-policy-v1"

  /** A mention of the work paired with an ORCID researcher found in the ORCID dataset. */
  val candidate: MatchCandidate = ok(
    MatchCandidate.create(
      kind = MatchCandidateKind.MentionToExternalResearcher,
      leftId = authors.head.mentionId,
      rightId = researcherA,
      blockingKey = orcid,
      blockingKeyType = BlockingKeyTypes.ExactOrcid,
      exactIdentifierEvidence = SortedMap("orcid" -> orcid),
      sourceDatasets = Seq("orcid", "dblp"), // create() sorts them
      features = SortedMap("name_similarity" -> 0.98),
      candidateBlockSize = 2,
      policyVersion = candidatePolicy,
      provenance = prov(SchemaVersions.MatchCandidate)
    )
  )

  val decision: MatchDecision = MatchDecision(
    sourceId = authors.head.mentionId,
    targetId = researcherA,
    features =
      SortedMap("orcid_exact" -> 1.0, "name_similarity" -> 0.98, "coauthor_overlap" -> 0.5),
    rulesFired = Vector("orcid_exact"),
    decision = MatchOutcome.Accepted,
    confidence = 0.99,
    reasonCodes = Vector("orcid_exact_match"),
    policyVersion = "er-policy-v1",
    modelVersion = None,
    runId = runId,
    decidedAt = "2026-01-15T10:30:00Z",
    provenance = prov(SchemaVersions.MatchDecision)
  )

  val canonical: CanonicalResearcher = CanonicalResearcher(
    researcherId = researcherA,
    displayName = "Ada Lovelace",
    orcid = Some(orcid),
    nameVariants = Vector("A. Lovelace", "Ada King"),
    institutionIds = Vector(institutionId),
    mentionCount = 5L,
    resolutionPolicyVersion = "er-policy-v1",
    confidence = 0.99,
    provenance = prov(SchemaVersions.CanonicalResearcher)
  )

  val authorship: AuthorshipRecord = AuthorshipRecord(
    workId = workId,
    researcherId = researcherA,
    mentionId = authors.head.mentionId,
    position = 1,
    year = Some(2020),
    matchConfidence = 0.99,
    provenance = prov(SchemaVersions.Authorship)
  )

  val venue: Venue = Venue(
    venueId,
    "Journal of the ACM",
    "journal of the acm",
    Some("JACM"),
    Some("journal"),
    prov(SchemaVersions.Venue)
  )
  val institution: Institution = Institution(
    institutionId,
    "Example University",
    "example university",
    Some("GB"),
    SortedMap("openalex" -> "I123456789"),
    prov(SchemaVersions.Institution)
  )
  val topic: Topic = Topic(
    topicId,
    "Distributed Computing",
    "distributed computing",
    None,
    prov(SchemaVersions.Topic)
  )

  val graphNode: GraphNode = GraphNode(
    nodeId = researcherA,
    nodeType = NodeClass.Researcher,
    label = "Ada Lovelace",
    properties = SortedMap("windowEndYear" -> "2024", "windowStartYear" -> "2015"),
    provenance = prov(SchemaVersions.GraphNode)
  )

  val graphEdge: GraphEdge = ok(
    GraphEdge.create(
      EdgeClass.CoauthoredWith,
      researcherB,
      researcherA, // deliberately reversed: create() puts the endpoints in canonical order
      SortedMap("jointPublicationCount" -> "3"),
      Some(GraphWindow(2015, 2024)),
      policy,
      Seq(workId),
      prov(SchemaVersions.GraphEdge)
    )
  )

  val reject: RejectRecord = RejectRecord(
    stage = "dblp-extract",
    reasonCode = "missing_title",
    reasonDetail = "record has no title element",
    rawSnippet = Some("<article key=\"journals/x/Y1\"></article>"),
    provenance = prov(SchemaVersions.Reject, "journals/x/Y1")
  )

  val manifest: RunManifest =
    ok(
      RunManifest.create(
        "hadoop-ingest",
        "abc123",
        "cfg456",
        "nonce-1",
        inputs,
        "2026-01-15T10:00:00Z"
      )
    )

  val evidenceWork: EvidenceItem = EvidenceItem(
    evidenceId = ok(
      EvidenceId
        .of(EvidenceType.WorkRecord, Some(workId), "scholarchain://work/" + workId, None, None)
    ),
    evidenceType = EvidenceType.WorkRecord,
    workId = Some(workId),
    sourceUri = "scholarchain://work/" + workId,
    chunkId = None,
    graphPath = None,
    score = 1.0,
    text = Some("On Computable Collaboration (2020)"),
    provenance = prov(SchemaVersions.EvidenceItem)
  )

  private val pathUri = "scholarchain://path/" + researcherA + "/" + researcherB
  val evidencePath: EvidenceItem = EvidenceItem(
    evidenceId = ok(
      EvidenceId.of(
        EvidenceType.GraphPath,
        None,
        pathUri,
        None,
        Some(Vector(researcherA, edge.edgeId, researcherB))
      )
    ),
    evidenceType = EvidenceType.GraphPath,
    workId = None,
    sourceUri = pathUri,
    chunkId = None,
    graphPath = Some(Vector(researcherA, edge.edgeId, researcherB)),
    score = 0.75,
    text = None,
    provenance = prov(SchemaVersions.EvidenceItem)
  )

  val bundle: EvidenceBundle = ok(
    EvidenceBundle.create(
      "query-1",
      Vector(evidenceWork, evidencePath),
      Vector(runId),
      Some(GraphWindow(2015, 2024)),
      "rag-policy-v1",
      "2026-01-15T10:31:00Z"
    )
  )

  val plan: QueryPlan = QueryPlan(
    planId = "query-1",
    queryText = "Who has collaborated most with Ada Lovelace since 2015?",
    operation = QueryOperation.DirectCollaboration,
    metric = Some(CollaborationMetric.DistinctCoauthors),
    researcherIds = Vector(researcherA),
    researcherNames = Vector("Ada Lovelace"),
    graphWindow = Some(GraphWindow(2015, 2024)),
    topic = None,
    topK = 10,
    policyVersion = "rag-policy-v1",
    schemaVersion = SchemaVersions.QueryPlan.current
  )

  val response: AnswerResponse = AnswerResponse(
    answerId = "answer-1",
    queryId = "query-1",
    answerText = "Ada Lovelace co-authored a paper in 2020 with two coauthors.",
    claims = Vector(
      AnswerClaim(
        "claim-1",
        "The paper On Computable Collaboration (2020) has three authors.",
        Vector(evidenceWork.evidenceId),
        VerificationStatus.Supported,
        None
      ),
      AnswerClaim(
        "claim-2",
        "Ada Lovelace is linked to a collaborator through one coauthor edge.",
        Vector(evidencePath.evidenceId),
        VerificationStatus.PartiallySupported,
        Some("Identity resolved with confidence 0.99")
      )
    ),
    evidenceBundleId = bundle.bundleId,
    uncertainty = Some("Window 2015-2024 only"),
    modelId = "test-model-id",
    promptVersion = "answer-prompt-v1",
    generatedAt = "2026-01-15T10:31:05Z",
    schemaVersion = SchemaVersions.AnswerResponse.current
  )

  /** Dataset name -> JSON of one sample record of the dataset's record type. */
  val sampleJsonByDataset: Map[String, String] = Map(
    "normalized-works" -> Codec.write(work),
    "author-mentions" -> Codec.write(authors.head),
    "publication-teams" -> Codec.write(team),
    "coauthor-pairs" -> Codec.write(pair),
    "rejects" -> Codec.write(reject),
    "venues" -> Codec.write(venue),
    "institutions" -> Codec.write(institution),
    "topics" -> Codec.write(topic),
    "match-candidates" -> Codec.write(candidate),
    "match-decisions" -> Codec.write(decision),
    "canonical-researchers" -> Codec.write(canonical),
    "authorships" -> Codec.write(authorship),
    "coauthor-edges" -> Codec.write(edge),
    "researcher-metrics" -> Codec.write(metrics),
    "graph-nodes" -> Codec.write(graphNode),
    "graph-edges" -> Codec.write(graphEdge),
    "run-manifests" -> Codec.write(manifest)
  )
