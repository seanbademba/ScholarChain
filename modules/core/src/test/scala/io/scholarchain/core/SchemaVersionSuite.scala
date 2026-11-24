package io.scholarchain.core

import Fixtures.*

class SchemaVersionSuite extends munit.FunSuite:

  private def codes(errs: List[ValidationError]): List[String] = errs.map(_.code)

  private def badProv(p: Provenance, v: Int): Provenance = p.copy(schemaVersion = v)

  private val withUnsupportedVersion: List[(String, List[ValidationError])] = List(
    "work" -> WorkRecord.validate(work.copy(provenance = badProv(work.provenance, 2))),
    "author-mention" -> AuthorMention.validate(
      authors.head.copy(provenance = badProv(authors.head.provenance, 2))
    ),
    "publication-team" -> PublicationTeam.validate(
      team.copy(provenance = badProv(team.provenance, 2))
    ),
    "coauthor-pair" -> CoauthorPairCandidate.validate(
      pair.copy(provenance = badProv(pair.provenance, 2))
    ),
    "coauthor-edge" -> CoauthorEdge.validate(edge.copy(provenance = badProv(edge.provenance, 2))),
    "researcher-metrics" -> ResearcherMetrics.validate(
      metrics.copy(provenance = badProv(metrics.provenance, 2))
    ),
    "match-decision" -> MatchDecision.validate(
      decision.copy(provenance = badProv(decision.provenance, 2))
    ),
    "canonical-researcher" -> CanonicalResearcher.validate(
      canonical.copy(provenance = badProv(canonical.provenance, 2))
    ),
    "authorship" -> AuthorshipRecord.validate(
      authorship.copy(provenance = badProv(authorship.provenance, 2))
    ),
    "venue" -> Venue.validate(venue.copy(provenance = badProv(venue.provenance, 2))),
    "institution" -> Institution.validate(
      institution.copy(provenance = badProv(institution.provenance, 2))
    ),
    "topic" -> Topic.validate(topic.copy(provenance = badProv(topic.provenance, 2))),
    "graph-node" -> GraphNode.validate(
      graphNode.copy(provenance = badProv(graphNode.provenance, 2))
    ),
    "graph-edge" -> GraphEdge.validate(
      graphEdge.copy(provenance = badProv(graphEdge.provenance, 2))
    ),
    "reject" -> RejectRecord.validate(reject.copy(provenance = badProv(reject.provenance, 2))),
    "evidence-item" -> EvidenceItem.validate(
      evidenceWork.copy(provenance = badProv(evidenceWork.provenance, 2))
    ),
    "run-manifest" -> RunManifest.validate(manifest.copy(schemaVersion = 2)),
    "evidence-bundle" -> EvidenceBundle.validate(bundle.copy(schemaVersion = 2)),
    "query-plan" -> QueryPlan.validate(plan.copy(schemaVersion = 2)),
    "answer-response" -> AnswerResponse.validate(response.copy(schemaVersion = 2))
  )

  withUnsupportedVersion.foreach { (name, errs) =>
    test(s"unsupported schema version is rejected: $name") {
      assert(codes(errs).contains("schema.unsupported"), errs.toString)
      assert(errs.exists(_.message.contains("2")), "message names the offending version")
    }
  }

  test("a version-0 and a negative version are rejected too") {
    List(0, -1, Int.MaxValue).foreach { v =>
      assert(
        codes(WorkRecord.validate(work.copy(provenance = badProv(work.provenance, v))))
          .contains("schema.unsupported")
      )
    }
  }

  test("a golden record whose version is changed on the wire is rejected by parse") {
    val g = scala.io.Source.fromResource("golden/work-record.json").mkString.trim
    val v2 = g.replace("\"schemaVersion\":1", "\"schemaVersion\":2")
    assert(v2 != g)
    val r = Codec.parse[WorkRecord](v2)
    assert(r.left.toOption.exists(_.exists(_.code == "schema.unsupported")), r.toString)
    val resp = scala.io.Source.fromResource("golden/answer-response.json").mkString.trim
    val r2 = Codec.parse[AnswerResponse](resp.replace("\"schemaVersion\":1", "\"schemaVersion\":3"))
    assert(r2.left.toOption.exists(_.exists(_.code == "schema.unsupported")), r2.toString)
  }

  test("every valid fixture carries its family's current version") {
    assertEquals(work.provenance.schemaVersion, SchemaVersions.Work.current)
    assertEquals(edge.provenance.schemaVersion, SchemaVersions.CoauthorEdge.current)
    assertEquals(manifest.schemaVersion, SchemaVersions.RunManifest.current)
    assertEquals(response.schemaVersion, SchemaVersions.AnswerResponse.current)
  }

  test("schema families: unique names, current is supported, version 1 is the baseline") {
    val all = SchemaVersions.all
    assertEquals(all.map(_.name).distinct.size, all.size)
    assert(all.forall(f => f.supports(f.current)))
    assert(all.forall(_.current == 1))
    assertEquals(all.size, 22)
  }

  test("config schema version is a family too") {
    assert(SchemaVersions.Config.supports(1))
    assert(!SchemaVersions.Config.supports(2))
  }
