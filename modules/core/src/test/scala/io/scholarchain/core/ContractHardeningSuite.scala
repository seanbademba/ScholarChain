package io.scholarchain.core

import java.io.File
import java.nio.charset.StandardCharsets
import java.nio.file.Files

import Fixtures.*

/** Repair 02: work consistency (F5), UTF-16 hygiene (F7) and source ids (F10). */
class ContractHardeningSuite extends munit.FunSuite:

  private def has(errs: List[ValidationError], code: String, path: String): Unit =
    assert(errs.exists(e => e.code == code && e.path == path), s"expected [$code] at $path: $errs")

  private val lone = "\uD800" // a lone high surrogate
  private val loneLow = "\uDC00"

  // ---- F5 ------------------------------------------------------------------------------------------

  test("workId must be consistent with source and sourceRecordId") {
    assertEquals(WorkRecord.validate(work), Nil)
    has(WorkRecord.validate(work.copy(workId = "work:dblp:other")), "inconsistent", "workId")
    has(WorkRecord.validate(work.copy(workId = "work:openalex:W1")), "inconsistent", "workId")
    // the right ID for the wrong source namespace
    has(
      WorkRecord.validate(work.copy(source = SourceType.OpenAlex)),
      "inconsistent",
      "workId"
    )
  }

  test("accepted workId forms: <source>:<record id>, the work:sc:v1 hash form, work:doi:<doi>") {
    val noAuthors = work.copy(authors = Vector.empty)
    val sc = ok(WorkId.scholarChain("dblp", work.sourceRecordId))
    assertEquals(WorkRecord.validate(noAuthors.copy(workId = sc)), Nil)
    val byDoi = ok(WorkId.doi("10.1000/jacm.2020.1"))
    assertEquals(byDoi, "work:doi:10.1000/jacm.2020.1")
    assertEquals(WorkRecord.validate(noAuthors.copy(workId = byDoi)), Nil)
    // work:doi: needs the record's own DOI
    has(
      WorkRecord.validate(noAuthors.copy(workId = byDoi, doi = Some("10.1000/other"))),
      "inconsistent",
      "workId"
    )
    has(WorkRecord.validate(noAuthors.copy(workId = byDoi, doi = None)), "inconsistent", "workId")
    // a hash of another record id is wrong
    has(
      WorkRecord.validate(
        noAuthors.copy(workId = ok(WorkId.scholarChain("dblp", "journals/x/Other")))
      ),
      "inconsistent",
      "workId"
    )
  }

  test("normalizedTitle must not be blank") {
    has(WorkRecord.validate(work.copy(normalizedTitle = "")), "required", "normalizedTitle")
    has(WorkRecord.validate(work.copy(normalizedTitle = "  ")), "required", "normalizedTitle")
  }

  test("a DOI with interior whitespace or control characters is rejected") {
    List(
      "10.1000/a b",
      "10.1000/a\tb",
      "10.1000/a\nb",
      "10.1000/a\u0000b",
      "10.1000/a\u0001b",
      "10.1000/a b",
      "10.1000/a b",
      "10.1000/a" + lone
    ).foreach { d =>
      has(WorkRecord.validate(work.copy(doi = Some(d))), "doi.malformed", "doi")
      assert(WorkId.normalizeDoi(d).isLeft, "normalizeDoi must reject an interior bad character")
    }
    // edge whitespace is trimmed by the normalizer but a stored DOI must already be normalized
    List("10.1000/ab ", " 10.1000/ab").foreach(d =>
      has(WorkRecord.validate(work.copy(doi = Some(d))), "doi.malformed", "doi")
    )
    assertEquals(WorkId.normalizeDoi("https://doi.org/10.1000/ABC"), Right("10.1000/abc"))
    assertEquals(WorkRecord.validate(work.copy(doi = Some("10.1000/abc"))), Nil)
  }

  // ---- F7 ------------------------------------------------------------------------------------------

  test("a lone surrogate is rejected by every ID validator") {
    val hex = "0123456789abcdef" * 4
    val withLone: List[(IdKind, String)] = List(
      IdKinds.Work -> s"work:dblp:a$lone",
      IdKinds.Work -> s"work:dblp:a$loneLow",
      IdKinds.Work -> s"work:doi:10.1000/a$lone",
      IdKinds.Venue -> s"venue:dblp:a$lone",
      IdKinds.Institution -> s"inst:openalex:I$lone",
      IdKinds.Topic -> s"topic:openalex:T$lone"
    )
    withLone.foreach((k, id) => assert(!k.isValid(id), s"${k.name} accepted a lone surrogate"))
    // reversed pair: low before high is two lone surrogates
    assert(!IdKinds.Work.isValid("work:dblp:a\uDE00\uD83Db"))
    // a proper pair (an emoji) is fine
    assert(IdKinds.Work.isValid("work:dblp:a😀b"))
    assert(IdKinds.Venue.isValid("venue:dblp:😀"))
    // hash IDs are ASCII, unaffected
    assert(IdKinds.Mention.isValid(s"mention:v1:$hex"))
  }

  test("two IDs that differ only in a lone surrogate are both rejected (no silent '?')") {
    // before the fix both encoded to "work:dblp:a?" and could not be told apart
    val a = "work:dblp:a" + lone
    val b = "work:dblp:a" + loneLow
    assert(!IdKinds.Work.isValid(a))
    assert(!IdKinds.Work.isValid(b))
    assert(IdKinds.Work.isValid("work:dblp:a?")) // the replacement text itself stays a valid ID
    assert(WorkId.dblp("a" + lone).isLeft)
    assert(WorkId.dblp("a" + loneLow).isLeft)
    assertEquals(WorkId.dblp("a" + lone).left.toOption.map(_.head.code), Some("id.encoding"))
    assert(WorkId.dblp("a?").isRight)
  }

  test("the hash-input encoder rejects what does not round-trip through UTF-8") {
    intercept[IllegalArgumentException](Hashing.encode("tag", Seq("a" + lone)))
    intercept[IllegalArgumentException](Hashing.encode("tag" + loneLow, Seq("a")))
    intercept[IllegalArgumentException](Hashing.idHash("tag", Seq("ok", loneLow)))
    intercept[IllegalArgumentException](Hashing.textHash("x" + lone))
    // a surrogate pair is well-formed and hashes
    assertEquals(Hashing.idHash("tag", Seq("😀")).length, 64)
    assert(Utf8.wellFormed("") && Utf8.wellFormed("😀") && Utf8.wellFormed("é"))
    assert(!Utf8.wellFormed(lone) && !Utf8.wellFormed(null) && !Utf8.wellFormed("\uDE00\uD83D"))
  }

  test("ID builders return id.encoding errors rather than throwing or hashing '?'") {
    val enc = Some("id.encoding")
    def code(v: Validated[?]): Option[String] = v.left.toOption.map(_.head.code)
    assertEquals(code(WorkId.scholarChain("dblp", "a" + lone)), enc)
    assertEquals(code(ResearcherId.scholarChain("k" + lone)), enc)
    assertEquals(code(CanonicalPair.of("a" + lone, "b")), enc)
    assertEquals(
      code(CoauthorEdgeId.of("a" + lone, researcherB, 2015, 2024, "p")),
      enc
    )
    assertEquals(
      code(GraphEdgeId.of(EdgeClass.Authored, "a", "b", "p", Seq("e" + lone))),
      enc
    )
    assertEquals(
      code(EvidenceId.of(EvidenceType.WorkRecord, Some("w" + lone), "u", None, None)),
      enc
    )
    assertEquals(
      code(EvidenceId.of(EvidenceType.GraphPath, None, "u", None, Some(Vector("p" + loneLow)))),
      enc
    )
    assertEquals(code(BundleId.of("q", Seq("e" + lone))), enc)
    assertEquals(code(BundleId.of("q" + lone, Seq("e"))), enc)
    assertEquals(
      code(RunId.of("c", "h", "n", Vector(InputSnapshot("d" + lone, "s", "a" * 64)))),
      enc
    )
    assertEquals(code(ChunkId.chunk("e" + lone, "v", "d", None, "a" * 64)), enc)
    // the same builders accept the well-formed twin
    assert(EvidenceId.of(EvidenceType.WorkRecord, Some("w?"), "u", None, None).isRight)
  }

  // ---- F10 -----------------------------------------------------------------------------------------

  test("SourceType wire values equal the dataset manifest ids") {
    val manifestIds = List("dblp", "openalex", "crossref", "orcid", "semantic-scholar")
    manifestIds.foreach(id => assert(SourceType.fromWire(id).isDefined, s"manifest id $id"))
    assertEquals(SourceType.SemanticScholar.wire, "semantic-scholar")
    assertEquals(SourceType.fromWire("semantic_scholar"), None) // the old spelling is gone
  }

  private def manifestFile: Option[File] =
    Iterator
      .iterate(new File(sys.props.getOrElse("user.dir", ".")).getAbsoluteFile)(_.getParentFile)
      .takeWhile(_ != null)
      .map(d => new File(d, "datasets/dataset-manifest.yaml"))
      .find(_.isFile)

  test("every id listed in datasets/dataset-manifest.yaml parses as a SourceType") {
    assume(manifestFile.isDefined, "datasets/dataset-manifest.yaml not found from the test cwd")
    val text = new String(Files.readAllBytes(manifestFile.get.toPath), StandardCharsets.UTF_8)
    // only the `datasets:` section: the `fixtures:` section (synthetic test data) is not a source
    val section = text.linesIterator
      .dropWhile(_ != "datasets:")
      .drop(1)
      .takeWhile(l => !l.matches("[a-z_]+:.*"))
      .mkString("\n")
    val ids = "(?m)^  - id: ([a-z0-9-]+)\\s*$".r.findAllMatchIn(section).map(_.group(1)).toList
    assertEquals(ids.toSet, Set("dblp", "openalex", "crossref", "orcid", "semantic-scholar"))
    assert(ids.nonEmpty, "no dataset ids found in the manifest")
    ids.foreach(id =>
      assert(SourceType.fromWire(id).isDefined, s"manifest id '$id' is not a SourceType")
    )
    assert(ids.toSet.subsetOf(SourceType.wireValues.toSet))
  }

  test("provenance.sourceDataset must equal source.wire on a work and on its authors") {
    val p = work.provenance
    has(
      WorkRecord.validate(work.copy(provenance = p.copy(sourceDataset = "openalex"))),
      "inconsistent",
      "provenance.sourceDataset"
    )
    val badAuthor = work.authors.updated(
      1,
      work.authors(1).copy(provenance = work.authors(1).provenance.copy(sourceDataset = "openalex"))
    )
    has(
      WorkRecord.validate(work.copy(authors = badAuthor)),
      "inconsistent",
      "authors[1].provenance.sourceDataset"
    )
  }

  test("a source-bound mention names a known source dataset") {
    val m = work.authors.head
    assertEquals(AuthorMention.validate(m), Nil)
    has(
      AuthorMention.validate(m.copy(provenance = m.provenance.copy(sourceDataset = "myspace"))),
      "source.unknown",
      "provenance.sourceDataset"
    )
    has(
      AuthorMention.validate(
        m.copy(provenance = m.provenance.copy(sourceDataset = "semantic_scholar"))
      ),
      "source.unknown",
      "provenance.sourceDataset"
    )
  }

  test("a semantic-scholar work validates end to end (hyphenated namespace)") {
    val id = ok(WorkId.of("semantic-scholar", "abc123"))
    assertEquals(id, "work:semantic-scholar:abc123")
    assert(IdKinds.Work.isValid(id))
    val prov = work.provenance.copy(sourceDataset = "semantic-scholar", sourceRecordId = "abc123")
    val w = work.copy(
      workId = id,
      source = SourceType.SemanticScholar,
      sourceRecordId = "abc123",
      authors = Vector.empty,
      provenance = prov
    )
    assertEquals(WorkRecord.validate(w), Nil)
    assertEquals(Codec.parse[WorkRecord](Codec.write(w)), Right(w))
    assert(Codec.write(w).contains("\"source\":\"semantic-scholar\""))
    // the hyphen is allowed in work namespaces only
    assert(!IdKinds.Venue.isValid("venue:semantic-scholar:x"))
  }
