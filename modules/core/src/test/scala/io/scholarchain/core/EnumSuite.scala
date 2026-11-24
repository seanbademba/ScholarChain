package io.scholarchain.core

class EnumSuite extends munit.FunSuite:

  private def check[E <: WireEnum](
      name: String,
      c: WireEnumCompanion[E],
      values: Seq[E],
      frozen: List[String]
  )(using
      ScholarJson.ReadWriter[E]
  ): Unit =
    test(
      s"$name: wire strings are frozen, lowercase, round-trip, and unknown values are rejected"
    ) {
      assertEquals(values.map(_.wire).toList, frozen)
      assert(frozen.forall(_.matches("[a-z][a-z0-9_-]*")))
      values.foreach { v =>
        assertEquals(ScholarJson.read[E](ScholarJson.write(v)), v)
        assertEquals(ScholarJson.write(v), "\"" + v.wire + "\"")
        assertEquals(c.fromWire(v.wire), Some(v))
      }
      List("", "unknown", frozen.head.toUpperCase, " " + frozen.head, frozen.head + " ").foreach {
        bad =>
          intercept[Exception](ScholarJson.read[E]("\"" + bad + "\""))
          assertEquals(c.fromWire(bad), None)
      }
      intercept[Exception](ScholarJson.read[E]("1"))
      intercept[Exception](ScholarJson.read[E]("null"))
    }

  check(
    "SourceType",
    SourceType,
    SourceType.values.toSeq,
    List(
      "dblp",
      "openalex",
      "orcid",
      "crossref",
      "semantic-scholar",
      "arxiv",
      "opencitations",
      "s2orc",
      "papers_with_code",
      "derived"
    )
  )
  check(
    "MatchCandidateKind",
    MatchCandidateKind,
    MatchCandidateKind.values.toSeq,
    List("mention-to-mention", "mention-to-external-researcher", "work-to-work")
  )
  check(
    "MatchOutcome",
    MatchOutcome,
    MatchOutcome.values.toSeq,
    List("accepted", "rejected", "unresolved", "conflict")
  )
  check(
    "EvidenceType",
    EvidenceType,
    EvidenceType.values.toSeq,
    List(
      "work_record",
      "text_chunk",
      "graph_path",
      "coauthor_edge",
      "researcher_metric",
      "identity_match"
    )
  )
  check(
    "CollaborationMetric",
    CollaborationMetric,
    CollaborationMetric.values.toSeq,
    List(
      "publication_count",
      "distinct_coauthors",
      "total_coauthor_occurrences",
      "average_coauthors_per_paper",
      "max_coauthors_on_paper",
      "weighted_degree",
      "component",
      "community",
      "bridge_score",
      "coreness"
    )
  )
  check(
    "QueryOperation",
    QueryOperation,
    QueryOperation.values.toSeq,
    List(
      "rank_researchers",
      "researcher_profile",
      "direct_collaboration",
      "shortest_path",
      "community_membership",
      "bridge_analysis",
      "temporal_trend",
      "team_size_statistics",
      "evidence_lookup"
    )
  )
  check(
    "VerificationStatus",
    VerificationStatus,
    VerificationStatus.values.toSeq,
    List("supported", "partially_supported", "unsupported", "contradicted", "unverified")
  )
  check(
    "NodeClass",
    NodeClass,
    NodeClass.values.toSeq,
    List(
      "researcher",
      "author_mention",
      "work",
      "venue",
      "institution",
      "topic",
      "text_chunk",
      "dataset_snapshot"
    )
  )
  check(
    "EdgeClass",
    EdgeClass,
    EdgeClass.values.toSeq,
    List(
      "authored",
      "resolves_to",
      "coauthored_with",
      "published_in",
      "affiliated_with",
      "has_topic",
      "derived_from",
      "supported_by"
    )
  )

  test("MatchOutcome has exactly the four README outcomes") {
    assertEquals(MatchOutcome.values.length, 4)
  }

  test("only COAUTHORED_WITH is undirected, and labels are upper snake case") {
    assertEquals(EdgeClass.values.filter(_.undirected).toList, List(EdgeClass.CoauthoredWith))
    assertEquals(EdgeClass.CoauthoredWith.label, "COAUTHORED_WITH")
    assertEquals(EdgeClass.ResolvesTo.label, "RESOLVES_TO")
  }

  test("enum fields inside a record are strings on the wire, never objects or tags") {
    val json = ujson.read(Codec.write(Fixtures.decision))
    assertEquals(json("decision").str, "accepted")
    val node = ujson.read(Codec.write(Fixtures.graphNode))
    assertEquals(node("nodeType").str, "researcher")
  }
