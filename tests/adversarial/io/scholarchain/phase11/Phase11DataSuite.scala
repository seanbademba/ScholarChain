package io.scholarchain.phase11

import io.scholarchain.core.*
import io.scholarchain.er.*
import io.scholarchain.hadoop.{Ctr, Pipeline, PipelineArgs, PipelineResult, Reason, TextNorm}
import org.apache.hadoop.conf.Configuration

import java.nio.file.{Files, Path}
import scala.jdk.CollectionConverters.*

final class Phase11DataSuite extends munit.FunSuite:
  private val firstOrcid = "0000-0002-1825-0097"
  private val secondOrcid = "0000-0001-5109-3700"

  private def checked[A](result: Either[?, A]): A =
    result.fold(error => fail(error.toString), identity)

  private def run(root: Path, records: String, cap: Long): Either[String, PipelineResult] =
    val input = Files.writeString(root.resolve("fixture.xml"), "<dblp>" + records + "</dblp>")
    val conf = new Configuration(false)
    conf.set("fs.defaultFS", "file:///")
    conf.set("mapreduce.framework.name", "local")
    conf.set("hadoop.tmp.dir", root.resolve("hadoop").toString)
    conf.set("mapreduce.cluster.local.dir", root.resolve("local").toString)
    val output = root.resolve("output")
    val cfg = checked(
      ConfigLoader.load(
        Map.empty,
        Map(
          "scholarchain.pipeline.max-input-records" -> cap.toString,
          "scholarchain.pipeline.max-team-size" -> "2",
          "scholarchain.pipeline.data-root" -> output.toString
        )
      )
    )
    assertEquals(cfg.config.pipeline.maxInputRecords, cap)
    Pipeline.run(
      conf,
      cfg,
      PipelineArgs(
        dblp = Some(input.toString),
        snapshot = "fixture-2024",
        reducers = Some(1),
        createdAt = Some("2024-01-01T00:00:00Z")
      )
    )

  private def work(key: String, body: String): String =
    s"""<inproceedings key="conf/fixture/$key">$body<year>2024</year></inproceedings>"""

  private def lines[A: RecordContract](runResult: PipelineResult, dataset: String): Vector[A] =
    runResult.files
      .getOrElse(dataset, Nil)
      .toVector
      .flatMap(name => Files.readAllLines(Path.of(runResult.root, name)).asScala)
      .map(line => checked(Codec.parse[A](line)))

  test("Hadoop rejects input above the configured record cap without publishing a run") {
    val root = Files.createTempDirectory("phase11-input-cap-")
    val valid = """<author>Alex Fixture</author><title>Bounded fixture</title>"""
    val result = run(root, work("first", valid) + work("second", valid), cap = 1)
    assert(result.isLeft, "the pipeline accepted two source records despite a cap of one")
    val output = root.resolve("output")
    if Files.exists(output) then
      val paths = Files.walk(output)
      try assert(!paths.iterator().asScala.exists(_.getFileName.toString == "_SUCCESS"))
      finally paths.close()
  }

  private lazy val fixtureRun =
    val root = Files.createTempDirectory("phase11-hadoop-er-")
    val first = work(
      "first",
      s"""<author orcid="$firstOrcid">Alex Fixture</author><author>Casey Able</author><title>First paper</title>"""
    )
    val second = work(
      "second",
      s"""<author orcid="$firstOrcid">Alex Fixture</author><author>Jordan Baker</author><author>Morgan Doe</author><title>Second paper</title>"""
    )
    val invalid = work("missing-title", "<author>Taylor Fixture</author>")
    checked(run(root, first + second + invalid, cap = 20))

  test("Hadoop reducer outputs reconcile rejected input, suppressed pairs and persisted records") {
    val result = fixtureRun
    val rejects = lines[RejectRecord](result, "rejects")
    assertEquals(result.totals("input.dblp"), 3L)
    assertEquals(lines[WorkRecord](result, "normalized-works").size, 2)
    assertEquals(result.totals(Ctr.OversizeTeam), 1L)
    assertEquals(result.totals(Ctr.PairsSuppressed), 3L)
    assertEquals(lines[CoauthorPairCandidate](result, "coauthor-pairs").size, 1)
    assertEquals(
      rejects.map(_.reasonCode).sorted,
      Vector(Reason.MissingTitle, Reason.OversizeTeam).sorted
    )
    assertEquals(result.totals(Ctr.Rejected), rejects.size.toLong)
    assertEquals(result.stats.recordCounts("rejects"), rejects.size.toLong)
    assert(rejects.forall(_.provenance.runId == result.manifest.runId))
  }

  test("held-out evaluation of persisted Hadoop pairs ignores changes to the ORCID label fields") {
    val result = fixtureRun
    val inputs = ErInputs(
      lines[MatchCandidate](result, "match-candidates"),
      lines[AuthorMention](result, "author-mentions"),
      lines[PublicationTeam](result, "publication-teams"),
      lines[WorkRecord](result, "normalized-works")
    )
    val alex = inputs.mentions.filter(_.orcid.contains(firstOrcid)).sortBy(_.workId)
    assertEquals(alex.size, 2)
    val candidate = inputs.candidates
      .find(c =>
        c.kind == MatchCandidateKind.MentionToMention &&
          Set(c.leftId, c.rightId) == alex.map(_.mentionId).toSet
      )
      .getOrElse(fail("missing Hadoop name-block fixture candidate"))
    val changedMention = alex.last.copy(orcid = Some(secondOrcid))
    val changed = inputs.copy(mentions =
      inputs.mentions.map(m =>
        if m.mentionId == changedMention.mentionId then changedMention else m
      )
    )
    val loaded = checked(ConfigLoader.load(Map.empty, Map.empty))
    val policy = ErPolicy.fromConfig(loaded.config.er, checked(PolicyFile.load(None)))
    def decision(in: ErInputs, visible: Boolean): Decided =
      Resolver
        .decideAll(in, policy, OfflineAbstainAdjudicator, useOrcid = visible)
        .decisions
        .find(_.candidate.candidateId == candidate.candidateId)
        .getOrElse(fail("missing held-out decision"))
    val original = decision(inputs, visible = false)
    assertEquals(decision(changed, visible = false), original)
    assert(!original.features.keysIterator.exists(_.startsWith("orcid")))
    assertEquals(decision(inputs, visible = true).outcome, MatchOutcome.Accepted)
    assertEquals(decision(changed, visible = true).outcome, MatchOutcome.Conflict)
  }

  test("Hadoop normalization and ER tokenization preserve a mixed-script confusable distinction") {
    val composed = TextNorm.normalizeName("Éva Smith")
    val decomposed = TextNorm.normalizeName("E\u0301va Smith")
    val cyrillicInitial = TextNorm.normalizeName("\u0415va Smith")
    assertEquals(Text.sortedKey(composed), Text.sortedKey(decomposed))
    assertNotEquals(Text.sortedKey(composed), Text.sortedKey(cyrillicInitial))
    assertNotEquals(TextNorm.nameBlockKey(composed), TextNorm.nameBlockKey(cyrillicInitial))
  }
