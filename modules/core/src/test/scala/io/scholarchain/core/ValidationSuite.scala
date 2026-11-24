package io.scholarchain.core

import Fixtures.*

class ValidationSuite extends munit.FunSuite:

  private def codes(errs: List[ValidationError]): List[String] = errs.map(_.code)
  private def hasCode(errs: List[ValidationError], code: String, path: String = ""): Unit =
    assert(
      errs.exists(e => e.code == code && e.path.contains(path)),
      s"expected [$code] at '$path' in $errs"
    )

  test("every valid fixture validates clean") {
    assertEquals(WorkRecord.validate(work), Nil)
    assertEquals(PublicationTeam.validate(team), Nil)
    assertEquals(CoauthorPairCandidate.validate(pair), Nil)
    assertEquals(CoauthorEdge.validate(edge), Nil)
    assertEquals(ResearcherMetrics.validate(metrics), Nil)
    assertEquals(MatchDecision.validate(decision), Nil)
    assertEquals(CanonicalResearcher.validate(canonical), Nil)
    assertEquals(AuthorshipRecord.validate(authorship), Nil)
    assertEquals(Venue.validate(venue), Nil)
    assertEquals(Institution.validate(institution), Nil)
    assertEquals(Topic.validate(topic), Nil)
    assertEquals(GraphNode.validate(graphNode), Nil)
    assertEquals(GraphEdge.validate(graphEdge), Nil)
    assertEquals(RejectRecord.validate(reject), Nil)
    assertEquals(RunManifest.validate(manifest), Nil)
    assertEquals(EvidenceBundle.validate(bundle), Nil)
    assertEquals(QueryPlan.validate(plan), Nil)
    assertEquals(AnswerResponse.validate(response), Nil)
    assertEquals(AnswerResponse.validateAgainst(response, bundle), Nil)
  }

  // ---- missing provenance -------------------------------------------------------------------------

  test("missing provenance (null) is rejected on every data record") {
    hasCode(WorkRecord.validate(work.copy(provenance = null)), "provenance.missing")
    hasCode(CoauthorEdge.validate(edge.copy(provenance = null)), "provenance.missing")
    hasCode(PublicationTeam.validate(team.copy(provenance = null)), "provenance.missing")
    hasCode(MatchDecision.validate(decision.copy(provenance = null)), "provenance.missing")
    hasCode(GraphEdge.validate(graphEdge.copy(provenance = null)), "provenance.missing")
    hasCode(EvidenceItem.validate(evidenceWork.copy(provenance = null)), "provenance.missing")
  }

  test("incomplete provenance: each blank field is reported at its own path") {
    val p = work.provenance
    hasCode(
      WorkRecord.validate(work.copy(provenance = p.copy(sourceDataset = " "))),
      "required",
      "provenance.sourceDataset"
    )
    hasCode(
      WorkRecord.validate(work.copy(provenance = p.copy(sourceRecordId = ""))),
      "required",
      "provenance.sourceRecordId"
    )
    hasCode(
      WorkRecord.validate(work.copy(provenance = p.copy(sourceSnapshot = ""))),
      "required",
      "provenance.sourceSnapshot"
    )
    hasCode(
      WorkRecord.validate(work.copy(provenance = p.copy(codeVersion = ""))),
      "required",
      "provenance.codeVersion"
    )
    hasCode(
      WorkRecord.validate(work.copy(provenance = p.copy(runId = "run-1"))),
      "id.malformed",
      "provenance.runId"
    )
  }

  test("a nested author mention with broken provenance fails the whole work") {
    val broken = authors.updated(
      1,
      authors(1).copy(provenance = authors(1).provenance.copy(sourceSnapshot = ""))
    )
    hasCode(
      WorkRecord.validate(work.copy(authors = broken)),
      "required",
      "authors[1].provenance.sourceSnapshot"
    )
  }

  // ---- confidence -----------------------------------------------------------------------------------

  test("confidence outside [0,1] is rejected, the bounds are accepted") {
    List(-0.0001, 1.0001, 2.0, -1.0, Double.NaN, Double.PositiveInfinity, Double.NegativeInfinity)
      .foreach { c =>
        hasCode(
          MatchDecision.validate(decision.copy(confidence = c)),
          "confidence.range",
          "confidence"
        )
      }
    List(0.0, 0.5, 1.0).foreach(c =>
      assertEquals(MatchDecision.validate(decision.copy(confidence = c)), Nil)
    )
  }

  test("confidence is checked on every record that carries one") {
    hasCode(CanonicalResearcher.validate(canonical.copy(confidence = 1.5)), "confidence.range")
    hasCode(AuthorshipRecord.validate(authorship.copy(matchConfidence = -0.2)), "confidence.range")
    hasCode(CoauthorEdge.validate(edge.copy(minMatchConfidence = Some(1.2))), "confidence.range")
  }

  // ---- malformed stable IDs -----------------------------------------------------------------------------

  test("malformed stable IDs are rejected at their field") {
    hasCode(WorkRecord.validate(work.copy(workId = "work:DBLP:x")), "id.malformed", "workId")
    hasCode(
      WorkRecord.validate(work.copy(venueId = Some("journals/jacm"))),
      "id.malformed",
      "venueId"
    )
    hasCode(
      CoauthorEdge.validate(edge.copy(researcherA = "researcher:orcid:0000-0002-1825-0096")),
      "id.malformed",
      "researcherA"
    )
    hasCode(CoauthorEdge.validate(edge.copy(edgeId = "coedge:v1:abc")), "id.malformed", "edgeId")
    hasCode(
      AuthorshipRecord.validate(authorship.copy(researcherId = "r1")),
      "id.malformed",
      "researcherId"
    )
    hasCode(
      GraphNode.validate(graphNode.copy(nodeId = workId)),
      "id.malformed",
      "nodeId"
    ) // a work ID on a researcher node
    hasCode(
      EvidenceItem.validate(evidenceWork.copy(evidenceId = "evidence:v1:zz")),
      "id.malformed",
      "evidenceId"
    )
    hasCode(
      QueryPlan.validate(plan.copy(researcherIds = Vector("nobody"))),
      "id.malformed",
      "researcherIds[0]"
    )
  }

  test("well-formed but wrong IDs are caught by the consistency rules") {
    val otherEdgeId = ok(CoauthorEdgeId.of(researcherA, researcherB, 2000, 2010, policy))
    hasCode(CoauthorEdge.validate(edge.copy(edgeId = otherEdgeId)), "inconsistent", "edgeId")
    val wrongMention = authors.head.copy(mentionId = ok(MentionId.of(workId, 2)))
    hasCode(AuthorMention.validate(wrongMention), "inconsistent", "mentionId")
    hasCode(
      RunManifest.validate(
        manifest.copy(runId = ok(RunId.of("other", "cfg456", "nonce-1", inputs)))
      ),
      "inconsistent",
      "runId"
    )
    hasCode(
      EvidenceItem.validate(evidenceWork.copy(score = 0.5, sourceUri = "scholarchain://other")),
      "inconsistent",
      "evidenceId"
    )
    hasCode(EvidenceBundle.validate(bundle.copy(queryId = "query-2")), "inconsistent", "bundleId")
  }

  test("an ORCID researcher must use the ORCID-based ID, and vice versa") {
    hasCode(
      CanonicalResearcher.validate(canonical.copy(researcherId = researcherB)),
      "inconsistent",
      "researcherId"
    )
    hasCode(CanonicalResearcher.validate(canonical.copy(orcid = None)), "inconsistent", "orcid")
    assertEquals(
      CanonicalResearcher.validate(canonical.copy(researcherId = researcherB, orcid = None)),
      Nil
    )
    hasCode(
      CanonicalResearcher.validate(canonical.copy(orcid = Some("0000-0002-1825-0096"))),
      "orcid.malformed",
      "orcid"
    )
  }

  // ---- pair ordering -----------------------------------------------------------------------------------------

  test(
    "invalid pair order: a > b is rejected on edges, pair candidates and undirected graph edges"
  ) {
    hasCode(
      CoauthorEdge.validate(edge.copy(researcherA = researcherB, researcherB = researcherA)),
      "pair.order",
      "researcherA"
    )
    hasCode(
      CoauthorPairCandidate.validate(pair.copy(mentionA = pair.mentionB, mentionB = pair.mentionA)),
      "pair.order",
      "mentionA"
    )
    hasCode(
      GraphEdge.validate(graphEdge.copy(fromId = graphEdge.toId, toId = graphEdge.fromId)),
      "pair.order",
      "fromId"
    )
  }

  test("invalid pair: a == b is rejected") {
    hasCode(
      CoauthorEdge.validate(edge.copy(researcherB = edge.researcherA)),
      "pair.self",
      "researcherA"
    )
    hasCode(
      CoauthorPairCandidate.validate(pair.copy(mentionB = pair.mentionA)),
      "pair.self",
      "mentionA"
    )
    hasCode(GraphEdge.validate(graphEdge.copy(toId = graphEdge.fromId)), "pair.self", "fromId")
  }

  test("a directed edge may go either way but not to itself") {
    val authored =
      graphEdge.copy(edgeType = EdgeClass.Authored, fromId = researcherB, toId = researcherA)
    assertEquals(GraphEdge.validate(authored), Nil)
    hasCode(GraphEdge.validate(authored.copy(toId = authored.fromId)), "pair.self", "toId")
  }

  test("GraphEdge.create canonicalises undirected endpoints and stamps the stable ID") {
    assertEquals(graphEdge.fromId, researcherA)
    assertEquals(graphEdge.toId, researcherB)
    assertEquals(graphEdge.windowStartYear, Some(2015))
    assert(IdKinds.GraphEdge.isValid(graphEdge.edgeId))
    assert(
      GraphEdge
        .create(
          EdgeClass.CoauthoredWith,
          researcherA,
          researcherA,
          graphEdge.properties,
          None,
          policy,
          Nil,
          graphEdge.provenance
        )
        .isLeft
    )
  }

  test("pair candidate positions must match the mentions and the team size") {
    hasCode(
      CoauthorPairCandidate.validate(pair.copy(positionA = pair.positionB)),
      "number.range",
      "positionA"
    )
    hasCode(CoauthorPairCandidate.validate(pair.copy(teamSize = 1)), "number.range", "teamSize")
    hasCode(CoauthorPairCandidate.validate(pair.copy(positionA = 3)), "inconsistent", "mentionA")
  }

  // ---- time windows ------------------------------------------------------------------------------------------------

  test("a window with start year after end year is rejected everywhere it appears") {
    hasCode(
      CoauthorEdge.validate(edge.copy(windowStartYear = 2024, windowEndYear = 2015)),
      "window.order",
      "window"
    )
    hasCode(
      ResearcherMetrics.validate(metrics.copy(windowStartYear = 2025, windowEndYear = 2024)),
      "window.order",
      "window"
    )
    hasCode(
      QueryPlan.validate(plan.copy(graphWindow = Some(GraphWindow(2024, 2015)))),
      "window.order",
      "graphWindow"
    )
    hasCode(
      EvidenceBundle.validate(bundle.copy(graphWindow = Some(GraphWindow(2030, 2020)))),
      "window.order",
      "graphWindow"
    )
    hasCode(
      GraphEdge.validate(graphEdge.copy(windowStartYear = Some(2024), windowEndYear = Some(2015))),
      "window.order",
      "window"
    )
    hasCode(
      CoauthorEdge.validate(edge.copy(firstCollaborationYear = 2023, lastCollaborationYear = 2018)),
      "window.order",
      "collaborationYears"
    )
  }

  test("a window of a single year is valid, and years outside the plausible range are not") {
    assertEquals(Validation.window("w", 2020, 2020), Nil)
    hasCode(Validation.window("w", 0, 2020), "year.range", "w.start")
    hasCode(Validation.window("w", 2020, 9999), "year.range", "w.end")
    hasCode(WorkRecord.validate(work.copy(year = Some(-5))), "year.range", "year")
  }

  test("a graph edge needs both window years or neither") {
    hasCode(GraphEdge.validate(graphEdge.copy(windowEndYear = None)), "window.partial", "window")
  }

  test("collaboration years must lie inside the graph window") {
    hasCode(
      CoauthorEdge.validate(edge.copy(firstCollaborationYear = 2010)),
      "window.outside",
      "collaborationYears"
    )
    hasCode(
      CoauthorEdge.validate(edge.copy(lastCollaborationYear = 2030)),
      "window.outside",
      "collaborationYears"
    )
  }

  // ---- other record rules -------------------------------------------------------------------------------------------------

  test("team consistency: size, positions and mention IDs") {
    hasCode(PublicationTeam.validate(team.copy(teamSize = 4)), "inconsistent", "teamSize")
    hasCode(
      PublicationTeam.validate(team.copy(authors = Vector.empty, teamSize = 0)),
      "required",
      "authors"
    )
    hasCode(
      PublicationTeam.validate(team.copy(authors = team.authors.reverse)),
      "inconsistent",
      "authors[0].position"
    )
  }

  test("work consistency: author positions, work ID of authors, DOI form") {
    hasCode(
      WorkRecord.validate(work.copy(authors = authors.reverse)),
      "inconsistent",
      "authors[0].position"
    )
    hasCode(WorkRecord.validate(work.copy(doi = Some("10.1000/ABC"))), "doi.malformed", "doi")
    hasCode(WorkRecord.validate(work.copy(title = " ")), "required", "title")
    hasCode(
      WorkRecord.validate(work.copy(sourceRecordId = "other")),
      "inconsistent",
      "sourceRecordId"
    )
  }

  test("match decision needs reason codes, a consistent run and a real timestamp") {
    hasCode(
      MatchDecision.validate(decision.copy(reasonCodes = Vector.empty)),
      "required",
      "reasonCodes"
    )
    hasCode(
      MatchDecision.validate(decision.copy(runId = ok(RunId.of("x", "y", "z", inputs)))),
      "inconsistent",
      "runId"
    )
    hasCode(
      MatchDecision.validate(decision.copy(decidedAt = "yesterday")),
      "instant.malformed",
      "decidedAt"
    )
    hasCode(
      MatchDecision.validate(decision.copy(features = decision.features.updated("f", Double.NaN))),
      "number.finite",
      "features.f"
    )
  }

  test("metrics: negative counts, non-finite measures and inconsistent counts are rejected") {
    hasCode(
      ResearcherMetrics.validate(metrics.copy(publicationCount = -1)),
      "number.negative",
      "publicationCount"
    )
    hasCode(
      ResearcherMetrics.validate(metrics.copy(weightedDegree = Double.PositiveInfinity)),
      "number.finite",
      "weightedDegree"
    )
    hasCode(
      ResearcherMetrics.validate(metrics.copy(distinctCoauthorCount = 99)),
      "inconsistent",
      "distinctCoauthorCount"
    )
    hasCode(ResearcherMetrics.validate(metrics.copy(componentId = "")), "required", "componentId")
  }

  test("edge counts: at least one joint publication, and representatives cannot exceed it") {
    hasCode(
      CoauthorEdge.validate(edge.copy(jointPublicationCount = 0)),
      "number.range",
      "jointPublicationCount"
    )
    hasCode(
      CoauthorEdge.validate(
        edge.copy(jointPublicationCount = 1, representativeWorkIds = Vector(workId, "work:dblp:b"))
      ),
      "inconsistent",
      "representativeWorkIds"
    )
  }

  test("reject records: reason code shape and bounded snippet") {
    hasCode(
      RejectRecord.validate(reject.copy(reasonCode = "Missing Title")),
      "reject.reason",
      "reasonCode"
    )
    hasCode(
      RejectRecord.validate(reject.copy(rawSnippet = Some("x" * 2001))),
      "reject.snippet",
      "rawSnippet"
    )
  }

  test("claims: a supported claim must cite evidence, citing the bundle is checked separately") {
    val uncited = AnswerClaim("c", "text", Vector.empty, VerificationStatus.Supported, None)
    hasCode(AnswerClaim.validate(uncited), "claim.uncited", "evidenceIds")
    assertEquals(
      AnswerClaim.validate(uncited.copy(verificationStatus = VerificationStatus.Unsupported)),
      Nil
    )
    val ghost = response.copy(claims =
      Vector(
        AnswerClaim(
          "c",
          "t",
          Vector(ok(EvidenceId.of(EvidenceType.TextChunk, None, "u", None, None))),
          VerificationStatus.Supported,
          None
        )
      )
    )
    assertEquals(AnswerResponse.validate(ghost), Nil)
    hasCode(AnswerResponse.validateAgainst(ghost, bundle), "evidence.unknown", "claims[0]")
    hasCode(
      AnswerResponse
        .validateAgainst(response.copy(evidenceBundleId = ok(BundleId.of("other", Nil))), bundle),
      "inconsistent",
      "evidenceBundleId"
    )
  }

  test("duplicate claim IDs and duplicate evidence in a bundle are rejected") {
    hasCode(
      AnswerResponse.validate(response.copy(claims = response.claims :+ response.claims.head)),
      "duplicate",
      "claims"
    )
    hasCode(
      EvidenceBundle.validate(bundle.copy(items = bundle.items :+ bundle.items.head)),
      "duplicate",
      "items"
    )
  }

  test("manifest: needs inputs with real checksums and unique datasets") {
    hasCode(RunManifest.validate(manifest.copy(inputs = Vector.empty)), "required", "inputs")
    hasCode(
      RunManifest.validate(
        manifest.copy(inputs = Vector(inputs.head.copy(checksumSha256 = "xyz")))
      ),
      "checksum.malformed",
      "inputs[0]"
    )
    hasCode(RunManifest.validate(manifest.copy(inputs = inputs ++ inputs)), "duplicate", "inputs")
  }

  test("query plan: topK must be positive") {
    hasCode(QueryPlan.validate(plan.copy(topK = 0)), "number.range", "topK")
  }

  test("errors are accumulated, not fail-fast") {
    val errs =
      WorkRecord.validate(work.copy(workId = "bad", title = "", year = Some(1), provenance = null))
    assert(codes(errs).toSet.size >= 4, errs.toString)
  }
