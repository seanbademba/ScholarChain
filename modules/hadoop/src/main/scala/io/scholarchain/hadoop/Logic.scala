package io.scholarchain.hadoop

import scala.collection.immutable.SortedMap

import io.scholarchain.core.*

/** Job 2 map step: expand one publication team into its coauthor pair candidates.
  *
  * Input value: one `PublicationTeam` JSON line. Output: key `coauthor-pairs\u0001<source>\u0001
  * <workId>\u0001<mentionA>\u0001<mentionB>`, value = `CoauthorPairCandidate` JSON. A team with
  * more than `max-team-size` authors is NOT expanded: it is counted (`oversize_author_teams`,
  * `suppressed_pairs_oversize_teams`) and written as a reject record, never dropped silently.
  */
object PairProcessor:
  private val Stage = "pair-expansion"

  def process(line: String, p: JobParams): Out =
    val out = new Out
    out.tally.inc(Ctr.Input)
    out.tally.inc("input.publication-teams")
    Codec.parse[PublicationTeam](line) match
      case Left(errors) =>
        Rejects.add(
          out,
          p,
          SourceType.Derived.wire,
          Stage,
          s"nokey:${Hashing.textHash(line).take(12)}",
          Reason.SchemaFailure,
          Rejects.describe(errors),
          Some(line)
        )
      case Right(team) =>
        val source = team.provenance.sourceDataset
        if team.teamSize > p.maxTeamSize then
          out.tally.inc(Ctr.OversizeTeam)
          out.tally.inc(Ctr.PairsSuppressed, Pairs.expansionCount(team.teamSize))
          Rejects.add(
            out,
            p,
            source,
            Stage,
            team.workId,
            Reason.OversizeTeam,
            s"team of ${team.teamSize} authors exceeds max-team-size ${p.maxTeamSize}; " +
              s"${Pairs.expansionCount(team.teamSize)} pairs not expanded",
            Some(s"teamSize=${team.teamSize}")
          )
        else
          var n = 0L
          Pairs.candidates(team).foreach { c =>
            n += 1
            out.record(
              DatasetContracts.coauthorPairs,
              source,
              s"${c.workId}${Route.Sep}${c.mentionA}${Route.Sep}${c.mentionB}",
              c
            )
          }
          out.tally.inc(Ctr.Pairs, n)
    out

/** Job 1 and Job 2 reduce step: de-duplicate by dataset key, count duplicates and conflicts, and
  * expand a winning work into its author mentions and publication team.
  *
  * Input: key `<dataset>\u0001<source>\u0001<natural key>`, values = JSON lines. Rule: identical
  * values are duplicates (counted; the first is kept). Different values under one key are a
  * conflict (counted; the smallest JSON text is kept, so the choice does not depend on arrival
  * order). Dropped copies of works and pairs are written as reject records. Dimension datasets
  * (venues, institutions, topics) repeat by design: their duplicates and conflicts are counted
  * only.
  */
object DedupProcessor:
  private val Stage = "dedup"
  private val Dimensions = Set(
    DatasetContracts.venues.name,
    DatasetContracts.institutions.name,
    DatasetContracts.topics.name
  )

  private[hadoop] val MaxDedupVariants = 1024
  private val MaxDedupChars = 16L * 1024 * 1024

  def reduce(key: String, values: Seq[String], p: JobParams): Out =
    reduceStream(key, values.iterator, p)

  private[hadoop] def reduceStream(key: String, values: Iterator[String], p: JobParams): Out =
    val out = new Out
    Route.parse(key) match
      case None => throw new IllegalStateException(s"unroutable key: ${key.take(80)}")
      case Some((ds, source, natural)) =>
        val variants = scala.collection.mutable.HashSet.empty[String]
        var distinctChars = 0L
        var dups = 0L
        values.foreach { value =>
          if variants.contains(value) then dups += 1
          else
            if variants.nonEmpty &&
              (variants.size >= MaxDedupVariants || value.length > MaxDedupChars - distinctChars)
            then throw new IllegalStateException(s"dedup variation limit exceeded for dataset $ds")
            variants += value
            distinctChars += value.length
        }
        val distinct = variants.toVector.sorted
        val conflicts = distinct.size - 1
        val winner = distinct.head
        out.tally.inc(Ctr.Duplicate, dups)
        out.tally.inc(s"duplicate.$ds", dups)
        out.tally.inc(Ctr.Conflict, conflicts)
        out.tally.inc(s"conflict.$ds", conflicts)
        val tracked = ds != DatasetContracts.rejects.name && !Dimensions.contains(ds)
        if tracked && dups > 0 then
          Rejects.add(
            out,
            p,
            source,
            Stage,
            natural,
            Reason.DuplicateKey,
            s"$dups identical copies dropped"
          )
        if tracked && conflicts > 0 then
          Rejects.add(
            out,
            p,
            source,
            Stage,
            natural,
            Reason.ConflictingDuplicate,
            s"$conflicts differing copies dropped; the smallest JSON text was kept",
            Some(Rejects.clip(distinct(1)))
          )
        if ds == DatasetContracts.normalizedWorks.name then expandWork(key, winner, source, out)
        else out.put(key, winner)
    out

  private def expandWork(key: String, json: String, source: String, out: Out): Unit =
    Codec.read[WorkRecord](json) match
      case Left(e) =>
        throw new IllegalStateException(s"unreadable work under $key: ${Rejects.describe(e)}")
      case Right(w) =>
        out.put(key, json)
        out.tally.inc(Ctr.Accepted)
        out.tally.inc(s"accepted.$source")
        out.tally.inc(Ctr.Works)
        w.authors.foreach(m => out.record(DatasetContracts.authorMentions, source, m.mentionId, m))
        out.tally.inc(Ctr.Mentions, w.authors.size)
        Teams.of(w) match
          case Some(t) =>
            out.record(DatasetContracts.publicationTeams, source, t.workId, t)
            out.tally.inc(Ctr.Teams)
          case None => out.tally.inc("works_without_authors")

/** Job 3: blocking.
  *
  * Map input: normalized works, author mentions (JSON lines) and the ORCID iD list. Map output: key
  * `<blocking type>\u0001<blocking key>`, value one of
  *   - `W\t<workId>\t<source>` (exact-doi, from a work with a DOI);
  *   - `M\t<mentionId>\t<source>` and `R` (exact-orcid: a mention with an ORCID, an iD in the ORCID
  *     list);
  *   - `N\t<mentionId>\t<workId>\t<source>\t<normalizedName>\t<rawName>\t<orcid or ->`
  *     (name-block).
  *
  * Reduce output: `MatchCandidate` records (never final decisions) and reject records. A block of
  * more than `max-block-size` members yields no candidates: it is counted and written as a reject.
  */
object Blocking:
  val PolicyVersion = "hadoop-blocking/v1"
  private val Stage = "blocking"
  private val S = Route.Sep

  def blockKey(blockingType: String, key: String): String = s"$blockingType$S$key"

  /** Map a work line. */
  def mapWork(line: String, p: JobParams): Out =
    val out = new Out
    out.tally.inc(Ctr.Input)
    out.tally.inc("input.normalized-works")
    Codec.read[WorkRecord](line) match
      case Left(e) =>
        Rejects.add(
          out,
          p,
          SourceType.Derived.wire,
          Stage,
          s"nokey:${Hashing.textHash(line).take(12)}",
          Reason.SchemaFailure,
          Rejects.describe(e),
          Some(line)
        )
      case Right(w) =>
        w.doi.foreach(d =>
          out.put(blockKey(BlockingKeyTypes.ExactDoi, d), s"W\t${w.workId}\t${w.source.wire}")
        )
    out

  /** Map a mention line. */
  def mapMention(line: String, p: JobParams): Out =
    val out = new Out
    out.tally.inc(Ctr.Input)
    out.tally.inc("input.author-mentions")
    Codec.read[AuthorMention](line) match
      case Left(e) =>
        Rejects.add(
          out,
          p,
          SourceType.Derived.wire,
          Stage,
          s"nokey:${Hashing.textHash(line).take(12)}",
          Reason.SchemaFailure,
          Rejects.describe(e),
          Some(line)
        )
      case Right(m) =>
        val src = m.provenance.sourceDataset
        m.orcid.foreach(o =>
          out.put(blockKey(BlockingKeyTypes.ExactOrcid, o), s"M\t${m.mentionId}\t$src")
        )
        TextNorm.nameBlockKey(m.normalizedName) match
          case Some(k) =>
            out.put(
              blockKey(BlockingKeyTypes.NameBlock, k),
              List(
                "N",
                m.mentionId,
                m.workId,
                src,
                TextNorm.flat(m.normalizedName),
                TextNorm.flat(m.rawName),
                m.orcid.getOrElse("-")
              ).mkString("\t")
            )
          case None => out.tally.inc("name_block_key_missing")
    out

  /** Map one line of the ORCID iD list. */
  def mapOrcid(offset: Long, line: String, p: JobParams): Out =
    val out = new Out
    if line.trim.nonEmpty then
      out.tally.inc(Ctr.Input)
      out.tally.inc("input.orcid")
      OrcidNormalizer.normalize(line) match
        case Right(o) =>
          out.tally.inc(Ctr.Normalized)
          out.tally.inc("normalized.orcid")
          out.put(blockKey(BlockingKeyTypes.ExactOrcid, o), "R")
        case Left((reason, detail)) =>
          Rejects.add(
            out,
            p,
            SourceType.Orcid.wire,
            "orcid-normalize",
            JsonLine.anonymousId(offset, line),
            reason,
            detail,
            Some(line)
          )
    out

  private def sourceOf(sources: Seq[String]): String =
    sources.distinct.sorted match
      case Seq(one) => one
      case _ => SourceType.Derived.wire

  private def make(
      out: Out,
      p: JobParams,
      kind: MatchCandidateKind,
      left: String,
      right: String,
      key: String,
      btype: String,
      evidence: SortedMap[String, String],
      sources: Seq[String],
      features: SortedMap[String, Double],
      blockSize: Int
  ): Unit =
    val ds = sources.distinct.sorted
    val prov = p.prov(sourceOf(ds), s"$btype:$key", SchemaVersions.MatchCandidate)
    MatchCandidate.create(
      kind,
      left,
      right,
      key,
      btype,
      evidence,
      ds,
      features,
      blockSize,
      PolicyVersion,
      prov
    ) match
      case Right(c) =>
        out.record(DatasetContracts.matchCandidates, prov.sourceDataset, c.candidateId, c)
        out.tally.inc(Ctr.Candidates)
        out.tally.inc(s"candidates.$btype")
        out.max(s"block.$btype", blockSize.toLong)
      case Left(e) =>
        Rejects.add(
          out,
          p,
          prov.sourceDataset,
          Stage,
          s"$btype:$key",
          Reason.SchemaFailure,
          Rejects.describe(e)
        )

  private def oversize(out: Out, p: JobParams, btype: String, key: String, size: Int): Unit =
    out.tally.inc(Ctr.OversizeBlock)
    out.tally.inc(s"oversize_block.$btype")
    out.max(s"block.$btype", size.toLong)
    Rejects.add(
      out,
      p,
      SourceType.Derived.wire,
      Stage,
      s"$btype:$key",
      Reason.OversizeBlock,
      s"block of $size exceeds max-block-size ${p.maxBlockSize}; no candidates emitted",
      Some(s"blockSize=$size")
    )

  /** Reduce one block from a materialized value list. Same result as [[reduceStream]]. */
  def reduce(key: String, values: Seq[String], p: JobParams): Out =
    reduceStream(key, values.iterator, p)

  /** Reduce one block. Input: key `<type>\u0001<blocking key>`, values in shuffle order. Output:
    * candidates or one oversize reject, plus counters (and the block-size maximum).
    *
    * Memory is bounded. The values are streamed. Distinct members (the unit the cap applies to) are
    * counted as they arrive, and at most `cap + 1` of them are ever buffered. Once the distinct
    * member count exceeds the cap, the buffer is dropped, the remaining values are only counted,
    * and the oversize reject carries that count. Within the cap, every value is held and the block
    * is processed exactly as before (`distinct.sorted`, then the same pairing), so the output is
    * byte-identical and independent of arrival order; the dedup tie-break `distinctBy(mentionId)`
    * keeps the first of the sorted values, as it always did. The oversize decision is exact. The
    * reported oversize size is exact unless the mappers emitted the same member again after the cap
    * was passed (it cannot be told apart without storing every member), in which case it is an
    * upper bound.
    */
  def reduceStream(key: String, values: Iterator[String], p: JobParams): Out =
    val out = new Out
    key.split(S.toString, 2) match
      case Array(btype, bkey) =>
        out.tally.inc(s"blocks.$btype")
        if btype != BlockingKeyTypes.ExactDoi && btype != BlockingKeyTypes.ExactOrcid &&
          btype != BlockingKeyTypes.NameBlock
        then throw new IllegalStateException(s"unknown blocking type '$btype'")
        // oversize when the block size exceeds the cap; the ORCID block also counts the researcher
        val limit =
          if btype == BlockingKeyTypes.ExactOrcid then p.maxBlockSize - 1 else p.maxBlockSize
        def identity(v: String): Option[String] = btype match
          case BlockingKeyTypes.ExactDoi => pair("W", v).map(_ => v)
          case BlockingKeyTypes.ExactOrcid => pair("M", v).map(_ => v)
          case _ => member(v).map(_.mentionId)
        val ids = scala.collection.mutable.HashSet.empty[String]
        val buf = scala.collection.mutable.LinkedHashSet.empty[String]
        var n = 0L
        var overflow = false
        while values.hasNext do
          val v = values.next()
          if overflow then
            if identity(v).isDefined then n += 1
          else if btype == BlockingKeyTypes.ExactOrcid && v == "R" then buf += v
          else
            identity(v).foreach { id =>
              buf += v
              if ids.add(id) then n += 1
              if n > limit then
                overflow = true
                ids.clear()
                buf.clear()
            }
        if overflow then
          val size = if btype == BlockingKeyTypes.ExactOrcid then n + 1 else n
          oversize(out, p, btype, bkey, math.min(size, Int.MaxValue.toLong).toInt)
        else
          val vs = buf.toVector.sorted
          btype match
            case BlockingKeyTypes.ExactDoi => doiBlock(out, p, bkey, vs)
            case BlockingKeyTypes.ExactOrcid => orcidBlock(out, p, bkey, vs)
            case _ => nameBlock(out, p, bkey, vs)
      case _ => throw new IllegalStateException(s"bad block key: ${key.take(80)}")
    out

  private def doiBlock(out: Out, p: JobParams, doi: String, vs: Seq[String]): Unit =
    val works = vs
      .flatMap(v => pair("W", v))
      .distinct
      .sortBy(_._1)(using PairOrder.ordering)
    if works.size < 2 then out.tally.inc(s"singleton_blocks.${BlockingKeyTypes.ExactDoi}")
    else if works.size > p.maxBlockSize then
      oversize(out, p, BlockingKeyTypes.ExactDoi, doi, works.size)
    else
      for
        i <- works.indices
        j <- (i + 1) until works.size
      do
        val (a, sa) = works(i)
        val (b, sb) = works(j)
        make(
          out,
          p,
          MatchCandidateKind.WorkToWork,
          a,
          b,
          doi,
          BlockingKeyTypes.ExactDoi,
          SortedMap("doi" -> doi),
          List(sa, sb),
          SortedMap("doi_equal" -> 1.0, "same_source" -> (if sa == sb then 1.0 else 0.0)),
          works.size
        )

  private def orcidBlock(out: Out, p: JobParams, orcid: String, vs: Seq[String]): Unit =
    val registry = vs.contains("R")
    val mentions = vs
      .flatMap(v => pair("M", v))
      .distinct
      .sortBy(_._1)(using PairOrder.ordering)
    if mentions.isEmpty then out.tally.inc("orcid_registry_without_mentions")
    else
      // The block holds the mentions and the ORCID-identified researcher, so its size is mentions + 1.
      val size = mentions.size + 1
      if size > p.maxBlockSize then oversize(out, p, BlockingKeyTypes.ExactOrcid, orcid, size)
      else
        ResearcherId.fromOrcid(orcid) match
          case Left(e) =>
            Rejects.add(
              out,
              p,
              SourceType.Derived.wire,
              Stage,
              s"exact-orcid:$orcid",
              Reason.SchemaFailure,
              Rejects.describe(e)
            )
          case Right(rid) =>
            mentions.foreach { (mid, src) =>
              make(
                out,
                p,
                MatchCandidateKind.MentionToExternalResearcher,
                mid,
                rid,
                orcid,
                BlockingKeyTypes.ExactOrcid,
                SortedMap("orcid" -> orcid, "orcid_registry" -> registry.toString),
                List(src),
                SortedMap(
                  "orcid_equal" -> 1.0,
                  "orcid_registry_present" -> (if registry then 1.0 else 0.0)
                ),
                size
              )
            }

  private[hadoop] final case class NameMember(
      mentionId: String,
      workId: String,
      source: String,
      norm: String,
      raw: String,
      orcid: Option[String]
  )

  private def pair(tag: String, v: String): Option[(String, String)] =
    v.split("\t", -1) match
      case Array(t, id, src) if t == tag => Some((id, src))
      case _ => None

  private def member(v: String): Option[NameMember] =
    v.split("\t", -1) match
      case Array("N", mid, wid, src, norm, raw, orcid) =>
        Some(NameMember(mid, wid, src, norm, raw, Some(orcid).filter(_ != "-")))
      case _ => None

  private def tokens(s: String): Set[String] = s.split(' ').filter(_.nonEmpty).toSet

  private[hadoop] def nameFeatures(x: NameMember, y: NameMember): SortedMap[String, Double] =
    val tx = tokens(x.norm)
    val ty = tokens(y.norm)
    val union = (tx ++ ty).size
    val jac = if union == 0 then 0.0 else (tx intersect ty).size.toDouble / union
    val sx = TextNorm.homonymSuffix(x.raw)
    val sy = TextNorm.homonymSuffix(y.raw)
    val bothOrcid = x.orcid.isDefined && y.orcid.isDefined
    SortedMap(
      "dblp_suffix_conflict" -> (if sx.isDefined && sy.isDefined && sx != sy then 1.0 else 0.0),
      "name_exact" -> (if x.norm == y.norm then 1.0 else 0.0),
      "orcid_conflict" -> (if bothOrcid && x.orcid != y.orcid then 1.0 else 0.0),
      "orcid_equal" -> (if bothOrcid && x.orcid == y.orcid then 1.0 else 0.0),
      "same_source" -> (if x.source == y.source then 1.0 else 0.0),
      "token_jaccard" -> jac
    )

  private def nameBlock(out: Out, p: JobParams, bkey: String, vs: Seq[String]): Unit =
    val members = vs
      .flatMap(v => member(v))
      .distinctBy(_.mentionId)
      .sortBy(_.mentionId)(using PairOrder.ordering)
    if members.size < 2 then out.tally.inc(s"singleton_blocks.${BlockingKeyTypes.NameBlock}")
    else if members.size > p.maxBlockSize then
      oversize(out, p, BlockingKeyTypes.NameBlock, bkey, members.size)
    else
      for
        i <- members.indices
        j <- (i + 1) until members.size
        x = members(i)
        y = members(j)
        if x.workId != y.workId
      do
        make(
          out,
          p,
          MatchCandidateKind.MentionToMention,
          x.mentionId,
          y.mentionId,
          bkey,
          BlockingKeyTypes.NameBlock,
          SortedMap.empty[String, String],
          List(x.source, y.source),
          nameFeatures(x, y),
          members.size
        )
