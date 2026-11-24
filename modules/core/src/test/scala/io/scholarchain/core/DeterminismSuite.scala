package io.scholarchain.core

import scala.collection.immutable.SortedMap

import Fixtures.*

class DeterminismSuite extends munit.FunSuite:

  private val run2: String = ok(RunId.of("abc123", "cfg456", "nonce-2", inputs))
  private val manifest2: RunManifest = ok(
    RunManifest.create(
      "hadoop-ingest",
      "abc123",
      "cfg456",
      "nonce-2",
      inputs,
      "2026-02-01T08:00:00Z"
    )
  )

  private def reprov(p: Provenance): Provenance = p.copy(runId = run2)

  private def forRun(m: RunManifest, conf: Double = 0.99): MatchDecision =
    ok(
      MatchDecision.forRun(
        m,
        decision.sourceId,
        decision.targetId,
        decision.features,
        decision.rulesFired,
        decision.decision,
        conf,
        decision.reasonCodes,
        decision.policyVersion,
        None,
        decision.provenance
      )
    )

  // ---- F2: decidedAt comes from the manifest ----------------------------------------------------

  test("forRun takes runId, provenance.runId and decidedAt from the manifest") {
    val d = forRun(manifest)
    assertEquals(d.decidedAt, manifest.createdAt)
    assertEquals(d.runId, manifest.runId)
    assertEquals(d.provenance.runId, manifest.runId)
    assertEquals(MatchDecision.validateAgainst(d, manifest), Nil)
    // for another run, all three follow that run
    val d2 = forRun(manifest2)
    assertEquals(d2.decidedAt, "2026-02-01T08:00:00Z")
    assertEquals(d2.runId, run2)
    assertEquals(d2.provenance.runId, run2)
    assertEquals(MatchDecision.validateAgainst(d2, manifest2), Nil)
  }

  test("forRun is a pure function of the manifest: same manifest, same bytes") {
    assertEquals(Codec.write(forRun(manifest)), Codec.write(forRun(manifest)))
  }

  test("a decidedAt that is not the manifest createdAt is rejected when the manifest is supplied") {
    val d = forRun(manifest)
    val wallClock = d.copy(decidedAt = "2030-05-05T05:05:05Z")
    assert(MatchDecision.validate(wallClock).isEmpty) // fine without the manifest
    val errs = MatchDecision.validateAgainst(wallClock, manifest)
    assert(errs.exists(e => e.code == "decided.at" && e.path == "decidedAt"), errs.toString)
    // the manifest of another run is also rejected: runId and decidedAt differ
    val other = MatchDecision.validateAgainst(d, manifest2)
    assert(other.exists(_.path == "decidedAt"), other.toString)
    assert(other.exists(_.path == "runId"), other.toString)
    assert(other.exists(_.path == "provenance.runId"), other.toString)
  }

  test("forRun refuses an invalid decision instead of building it") {
    val bad = MatchDecision.forRun(
      manifest,
      "",
      decision.targetId,
      decision.features,
      Vector.empty,
      MatchOutcome.Accepted,
      0.5,
      Vector("r"),
      "p",
      None,
      decision.provenance
    )
    assert(bad.left.toOption.exists(_.exists(_.path == "sourceId")), bad.toString)
  }

  // ---- DeterminismContract table -------------------------------------------------------------------

  test("every dataset's record type has a determinism rule, and every rule names a real family") {
    DatasetContracts.all.foreach { dc =>
      assert(DeterminismContract.forRecordType(dc.recordType).isDefined, dc.recordType)
    }
    DeterminismContract.rules.foreach { r =>
      assert(SchemaVersions.all.exists(_.name == r.family), r.family)
      assert(r.runSpecificFields.nonEmpty, r.recordType)
    }
    assertEquals(
      DeterminismContract.rules.map(_.recordType).distinct.size,
      DeterminismContract.rules.size
    )
  }

  test("run-specific fields are exactly the documented ones") {
    val table = DeterminismContract.rules.map(r => r.recordType -> r.runSpecificFields).toMap
    assertEquals(table("WorkRecord"), List("provenance.runId", "authors[].provenance.runId"))
    assertEquals(table("MatchDecision"), List("provenance.runId", "runId", "decidedAt"))
    assertEquals(table("RunManifest"), List("runId", "nonce", "createdAt"))
    assertEquals(table("MatchCandidate"), List("provenance.runId"))
    assertEquals(table("CoauthorEdge"), List("provenance.runId"))
  }

  test("every run-specific path exists in the serialized fixture of its record") {
    def exists(v: ujson.Value, segs: List[String]): Boolean = segs match
      case Nil => true
      case s :: rest =>
        val arr = s.endsWith("[]")
        val name = s.stripSuffix("[]")
        v.obj.get(name).exists { c =>
          if arr then c.arr.nonEmpty && c.arr.forall(exists(_, rest)) else exists(c, rest)
        }
    DatasetContracts.all.foreach { dc =>
      val json = ujson.read(sampleJsonByDataset(dc.name))
      DeterminismContract.forRecordType(dc.recordType).get.runSpecificFields.foreach { p =>
        assert(exists(json, p.split('.').toList), s"${dc.recordType}: $p")
      }
    }
  }

  // ---- logical equivalence -------------------------------------------------------------------------

  test("a rerun with a new run ID is logically equivalent for every batch record") {
    val workRerun = work.copy(
      provenance = reprov(work.provenance),
      authors = work.authors.map(a => a.copy(provenance = reprov(a.provenance)))
    )
    assertNotEquals(Codec.write(workRerun), Codec.write(work)) // bytes differ ...
    assert(DeterminismContract.logicallyEquivalent(work, workRerun)) // ... logic does not
    assert(
      DeterminismContract.logicallyEquivalent(edge, edge.copy(provenance = reprov(edge.provenance)))
    )
    assert(
      DeterminismContract.logicallyEquivalent(
        candidate,
        candidate.copy(provenance = reprov(candidate.provenance))
      )
    )
    assert(
      DeterminismContract.logicallyEquivalent(
        metrics,
        metrics.copy(provenance = reprov(metrics.provenance))
      )
    )
    assert(
      DeterminismContract.logicallyEquivalent(
        graphEdge,
        graphEdge.copy(provenance = reprov(graphEdge.provenance))
      )
    )
  }

  test("decisions of two runs differ in runId and decidedAt only") {
    val a = forRun(manifest)
    val b = forRun(manifest2)
    assertNotEquals(a, b)
    assert(DeterminismContract.logicallyEquivalent(a, b))
    assertEquals(DeterminismContract.logicalForm(a), DeterminismContract.logicalForm(b))
  }

  test("manifests of two runs differ in runId, nonce and createdAt only") {
    assertNotEquals(manifest, manifest2)
    assert(DeterminismContract.logicallyEquivalent(manifest, manifest2))
  }

  test("any deterministic field that differs breaks logical equivalence") {
    val a = forRun(manifest)
    assert(!DeterminismContract.logicallyEquivalent(a, a.copy(confidence = 0.5)))
    assert(!DeterminismContract.logicallyEquivalent(a, a.copy(policyVersion = "other")))
    assert(!DeterminismContract.logicallyEquivalent(work, work.copy(title = "Other")))
    assert(
      !DeterminismContract.logicallyEquivalent(
        work,
        work.copy(provenance = work.provenance.copy(sourceSnapshot = "2025-02-02"))
      )
    )
    assert(
      !DeterminismContract.logicallyEquivalent(
        work,
        work.copy(provenance = work.provenance.copy(codeVersion = "def789"))
      )
    )
    // a nested author field is deterministic too
    assert(
      !DeterminismContract.logicallyEquivalent(
        work,
        work.copy(authors = work.authors.map(_.copy(rawName = "X")))
      )
    )
    assert(!DeterminismContract.logicallyEquivalent(manifest, manifest.copy(configHash = "other")))
  }

  test("the logical form blanks exactly the run-specific fields and keeps the key set") {
    val form = ujson.read(DeterminismContract.logicalForm(forRun(manifest)).toOption.get)
    assertEquals(form("runId"), ujson.Null)
    assertEquals(form("decidedAt"), ujson.Null)
    assertEquals(form("provenance")("runId"), ujson.Null)
    assertEquals(form("provenance")("codeVersion"), ujson.Str("abc123"))
    assertEquals(
      form.obj.keys.toList,
      ujson.read(Codec.write(forRun(manifest))).obj.keys.toList
    )
    val w = ujson.read(DeterminismContract.logicalForm(work).toOption.get)
    assert(w("authors").arr.forall(a => a("provenance")("runId") == ujson.Null))
    assertEquals(w("authors")(0)("rawName"), ujson.Str("Ada Lovelace"))
    // the input record is not changed by normalizing it
    assertEquals(work.provenance.runId, runId)
  }

  test("a record family without a rule (runtime records) has no logical form") {
    val r = DeterminismContract.logicalForm(bundle)
    assertEquals(r.left.toOption.map(_.head.code), Some("determinism.unknown"))
    assert(!DeterminismContract.logicallyEquivalent(bundle, bundle))
    assert(DeterminismContract.logicalFormOfLine("work", "{not json").isLeft)
    assert(DeterminismContract.logicalFormOfLine("work", Codec.write(work)).isRight)
  }

  test("a SortedMap-ordered record writes the same bytes on every call (no hidden ordering)") {
    val c = candidate.copy(features = SortedMap("b" -> 1.0, "a" -> 2.0))
    assertEquals(Codec.write(c), Codec.write(c.copy(features = SortedMap("a" -> 2.0, "b" -> 1.0))))
  }
