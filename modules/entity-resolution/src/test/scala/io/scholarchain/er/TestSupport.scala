package io.scholarchain.er

import java.nio.file.{Files, Path, Paths}

import scala.collection.immutable.SortedMap

import io.scholarchain.core.*

/** Builders for SYNTHETIC test records. Everything made here is hand-made for a test, never derived
  * from a data source.
  */
object TestSupport:

  val RunId0: String = "run:v1:" + "0" * 64
  val OrcidA = "0000-0002-1825-0097"
  val OrcidB = "0000-0001-5109-3700"
  val OrcidC = "0000-0002-9079-593X"

  /** The run token of the committed Hadoop-derived fixture (real sample output). */
  val FixtureToken = "v1-0fd85e212ba7e5583fb130def36704be3e6828ed7672b43059ed2651b8d2b891"

  val bundledPolicyFile: PolicyFile =
    PolicyFile.bundled.fold(e => throw new RuntimeException(e), identity)

  val policy: ErPolicy =
    ErPolicy.fromConfig(ErConfig("er-policy-v1", 0.92, 0.35, 50), bundledPolicyFile)

  def prov(src: String = "dblp"): Provenance =
    Provenance(src, "rec", "2026-11-24", RunId0, "test", 1)

  def workId(k: String): String = s"work:dblp:$k"

  def mention(
      w: String,
      pos: Int,
      name: String,
      orcid: Option[String] = None,
      src: String = "dblp",
      inst: Option[String] = None
  ): AuthorMention =
    AuthorMention(
      MentionId.of(w, pos).toOption.get,
      w,
      pos,
      name,
      name.toLowerCase,
      orcid,
      None,
      None,
      inst,
      prov(src)
    )

  def team(
      w: String,
      year: Option[Int],
      venue: Option[String],
      ms: Vector[AuthorMention]
  ): PublicationTeam =
    PublicationTeam(
      w,
      year,
      venue,
      ms.size,
      ms.map(m => TeamAuthor(m.position, m.mentionId, m.normalizedName, m.orcid)),
      prov()
    )

  def nameCandidate(a: AuthorMention, b: AuthorMention, blockSize: Int = 2): MatchCandidate =
    MatchCandidate
      .create(
        MatchCandidateKind.MentionToMention,
        a.mentionId,
        b.mentionId,
        "blk|x",
        BlockingKeyTypes.NameBlock,
        SortedMap.empty,
        Seq("dblp"),
        SortedMap.empty,
        blockSize,
        "hadoop-blocking/v1",
        prov("dblp")
      )
      .toOption
      .get

  def orcidCandidate(m: AuthorMention, orcid: String): MatchCandidate =
    MatchCandidate
      .create(
        MatchCandidateKind.MentionToExternalResearcher,
        m.mentionId,
        s"researcher:orcid:$orcid",
        orcid,
        BlockingKeyTypes.ExactOrcid,
        SortedMap("orcid" -> orcid, "orcid_registry" -> "false"),
        Seq("dblp"),
        SortedMap.empty,
        2,
        "hadoop-blocking/v1",
        prov("dblp")
      )
      .toOption
      .get

  /** A pair of mentions in two works, with the given coauthor names on each work. */
  def pairInputs(
      nameA: String,
      nameB: String,
      coA: Seq[String] = Nil,
      coB: Seq[String] = Nil,
      orcidA: Option[String] = None,
      orcidB: Option[String] = None,
      venueA: Option[String] = None,
      venueB: Option[String] = None,
      yearA: Option[Int] = None,
      yearB: Option[Int] = None,
      block: Int = 2,
      srcA: String = "dblp",
      srcB: String = "crossref"
  ): (ErInputs, MatchCandidate) =
    val wa = workId("a")
    val wb = workId("b")
    val ma = mention(wa, 1, nameA, orcidA, srcA)
    val mb = mention(wb, 1, nameB, orcidB, srcB)
    val cas = coA.zipWithIndex.map((n, i) => mention(wa, i + 2, n))
    val cbs = coB.zipWithIndex.map((n, i) => mention(wb, i + 2, n))
    val c = nameCandidate(ma, mb, block)
    val inputs = ErInputs(
      Vector(c),
      Vector(ma, mb) ++ cas ++ cbs,
      Vector(
        team(wa, yearA, venueA, ma +: cas.toVector),
        team(wb, yearB, venueB, mb +: cbs.toVector)
      ),
      Vector.empty
    )
    (inputs, c)

  def decide(
      inputs: ErInputs,
      p: ErPolicy = policy,
      adjudicator: Adjudicator = OfflineAbstainAdjudicator,
      useOrcid: Boolean = true
  ): Resolved = Resolver.decideAll(inputs, p, adjudicator, useOrcid)

  def decided(
      c: MatchCandidate,
      outcome: MatchOutcome,
      conf: Double = 0.95
  ): Decided =
    Decided(c, SortedMap.empty, outcome, conf, Vector("test"), Vector("test"), None)

  def fixtureRoot: Path = Paths.get(getClass.getResource("/hadoop-fixture").toURI)

  def loadedConfig: LoadedConfig = ConfigLoader.load(Map.empty, Map.empty).toOption.get

  def withEr(cfg: LoadedConfig, f: ErConfig => ErConfig): LoadedConfig =
    cfg.copy(config = cfg.config.copy(er = f(cfg.config.er)))

  def tempDir(prefix: String): Path = Files.createTempDirectory(prefix)

  def args(out: Path, nonce: String = "t1", createdAt: Option[String] = None): ErArgs =
    ErArgs(fixtureRoot.toString, FixtureToken, out.toString, nonce, createdAt)
