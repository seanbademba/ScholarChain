package io.scholarchain.hadoop

import scala.collection.immutable.SortedMap

import io.scholarchain.core.*

/** A normalizer failure: (reject reason code, detail). */
type Failure = (String, String)

/** Parsed input of one JSON Lines enrichment line. */
object JsonLine:
  def parse(line: String): Either[Failure, ujson.Value] =
    try
      ujson.read(line) match
        case o: ujson.Obj => Right(o)
        case _ => Left((Reason.MalformedJson, "line is not a JSON object"))
    catch
      case e: Exception =>
        Left((Reason.MalformedJson, Option(e.getMessage).getOrElse("bad JSON").take(300)))

  /** A stable ID for a line that has no usable key: offset plus a short content hash. */
  def anonymousId(offset: Long, line: String): String =
    s"nokey:$offset:${Hashing.textHash(line).take(8)}"

/** Shared pieces of enrichment normalization. */
private object Enrich:
  def checked[A](a: A)(using c: RecordContract[A]): Either[Failure, A] =
    Validation
      .toValidated(a, c.validate(a))
      .left
      .map(e => (Reason.SchemaFailure, Rejects.describe(e)))

  def orcidOf(raw: Option[String], t: Tally): Option[String] =
    raw.flatMap { r =>
      Orcid.normalize(r) match
        case Right(o) => Some(o)
        case Left(_) =>
          t.inc("orcid_invalid")
          None
    }

  def seq[A](xs: Vector[Either[Failure, A]]): Either[Failure, Vector[A]] =
    xs.collectFirst { case Left(f) => f } match
      case Some(f) => Left(f)
      case None => Right(xs.collect { case Right(a) => a })

/** Crossref work normalizer. Input: the `message` object of `GET /works/{doi}`. */
object CrossrefNormalizer:
  val Source = SourceType.Crossref

  private def year(v: ujson.Value): Option[Int] =
    List("issued", "published", "published-print", "published-online").iterator
      .flatMap(k => J.get(v, k))
      .flatMap(d => J.arr(d, "date-parts").headOption)
      .flatMap {
        case a: ujson.Arr => a.value.headOption.flatMap(J.int)
        case _ => None
      }
      .find(y => y >= Validation.MinYear && y <= Validation.MaxYear)

  private def first(v: ujson.Value, k: String): Option[String] =
    J.arr(v, k).headOption.flatMap(J.str).orElse(J.str(v, k))

  def normalize(v: ujson.Value, p: JobParams, t: Tally): Either[Failure, WorkRecord] =
    for
      rawDoi <- J.str(v, "DOI").toRight((Reason.MissingKey, "Crossref record has no DOI"))
      doi <- WorkId.normalizeDoi(rawDoi).left.map(e => (Reason.SchemaFailure, Rejects.describe(e)))
      workId <- WorkId
        .of(Source.wire, doi)
        .left
        .map(e => (Reason.SchemaFailure, Rejects.describe(e)))
      title <- first(v, "title").toRight((Reason.MissingTitle, "Crossref record has no title"))
      mentions <- Enrich.seq {
        val named = J.arr(v, "author").flatMap { a =>
          val full = List(J.str(a, "given"), J.str(a, "family")).flatten.mkString(" ").trim
          val name = if full.nonEmpty then Some(full) else J.str(a, "name")
          if name.isEmpty then t.inc("author_without_name")
          name.map(n => (n, a))
        }
        named.zipWithIndex.map { (na, i) =>
          val (name, a) = na
          val pos = i + 1
          MentionId
            .of(workId, pos)
            .left
            .map(e => (Reason.SchemaFailure, Rejects.describe(e)))
            .flatMap { mid =>
              val aff = J.arr(a, "affiliation").flatMap(x => J.str(x, "name")).mkString("; ")
              Enrich.checked(
                AuthorMention(
                  mentionId = mid,
                  workId = workId,
                  position = pos,
                  rawName = name,
                  normalizedName = TextNorm.normalizeName(name),
                  orcid = Enrich.orcidOf(J.str(a, "ORCID"), t),
                  affiliationRaw = Option(aff).filter(_.nonEmpty),
                  provenance = p.prov(Source.wire, doi, SchemaVersions.AuthorMention)
                )
              )
            }
        }
      }
      work <- Enrich.checked(
        WorkRecord(
          workId = workId,
          source = Source,
          sourceRecordId = doi,
          title = title,
          normalizedTitle = TextNorm.normalizeTitle(title),
          year = year(v),
          venueId = None,
          venueName = first(v, "container-title"),
          workType = J.str(v, "type"),
          doi = Some(doi),
          arxivId = None,
          links = J.str(v, "URL").toVector,
          topicIds = Vector.empty,
          authors = mentions,
          abstractTextRef = None,
          provenance = p.prov(Source.wire, doi, SchemaVersions.Work)
        )
      )
    yield work

/** OpenAlex work and author-profile normalizers. */
object OpenAlexNormalizer:
  val Source = SourceType.OpenAlex

  /** A work plus its dimension records (venue, institutions, topics). */
  final case class Normalized(
      work: WorkRecord,
      venues: Vector[Venue],
      institutions: Vector[Institution],
      topics: Vector[Topic]
  )

  private def institution(i: ujson.Value, p: JobParams): Option[Either[Failure, Institution]] =
    J.str(i, "id").map { id =>
      val local = J.tail(id)
      val ext = SortedMap.from(
        List("openalex" -> Some(local), "ror" -> J.str(i, "ror")).collect { case (k, Some(v)) =>
          k -> v
        }
      )
      val name = J.str(i, "display_name").getOrElse(local)
      Enrich.checked(
        Institution(
          institutionId = s"inst:openalex:$local",
          name = name,
          normalizedName = TextNorm.normalizeTitle(name),
          countryCode = J.str(i, "country_code"),
          externalIds = ext,
          provenance = p.prov(Source.wire, s"inst:openalex:$local", SchemaVersions.Institution)
        )
      )
    }

  private def venueOf(v: ujson.Value, p: JobParams): Either[Failure, Option[Venue]] =
    J.get(v, "primary_location")
      .flatMap(J.get(_, "source"))
      .flatMap(s => J.str(s, "id").map(sid => (s, sid))) match
      case None => Right(None)
      case Some((s, sid)) =>
        val name = J.str(s, "display_name").getOrElse(J.tail(sid))
        val vid = s"venue:openalex:${J.tail(sid)}"
        Enrich
          .checked(
            Venue(
              venueId = vid,
              name = name,
              normalizedName = TextNorm.normalizeTitle(name),
              acronym = None,
              venueType = J.str(s, "type"),
              provenance = p.prov(Source.wire, vid, SchemaVersions.Venue)
            )
          )
          .map(Some(_))

  def normalize(v: ujson.Value, p: JobParams, t: Tally): Either[Failure, Normalized] =
    for
      id <- J.str(v, "id").map(J.tail).toRight((Reason.MissingKey, "OpenAlex work has no id"))
      workId <- WorkId
        .of(Source.wire, id)
        .left
        .map(e => (Reason.SchemaFailure, Rejects.describe(e)))
      title <- J
        .str(v, "title")
        .orElse(J.str(v, "display_name"))
        .toRight((Reason.MissingTitle, "OpenAlex work has no title"))
      doi = J.str(v, "doi").orElse(J.get(v, "ids").flatMap(J.str(_, "doi"))).flatMap { d =>
        WorkId.normalizeDoi(d) match
          case Right(n) => Some(n)
          case Left(_) =>
            t.inc("doi_invalid")
            None
      }
      authorships = J.arr(v, "authorships")
      insts = authorships.flatMap(a => J.arr(a, "institutions")).flatMap(institution(_, p)).toVector
      institutions <- Enrich.seq(insts)
      mentions <- Enrich.seq(authorships.zipWithIndex.map { (a, i) =>
        val pos = i + 1
        val author = J.get(a, "author").getOrElse(ujson.Obj())
        val name = J.str(a, "raw_author_name").orElse(J.str(author, "display_name"))
        name.toRight((Reason.SchemaFailure, s"authorship $pos has no name")).flatMap { n =>
          MentionId
            .of(workId, pos)
            .left
            .map(e => (Reason.SchemaFailure, Rejects.describe(e)))
            .flatMap { mid =>
              val firstInst = J
                .arr(a, "institutions")
                .flatMap(J.str(_, "id"))
                .headOption
                .map(x => s"inst:openalex:${J.tail(x)}")
              val aff = J.arr(a, "raw_affiliation_strings").flatMap(J.str).mkString("; ")
              Enrich.checked(
                AuthorMention(
                  mentionId = mid,
                  workId = workId,
                  position = pos,
                  rawName = n,
                  normalizedName = TextNorm.normalizeName(n),
                  orcid = Enrich.orcidOf(J.str(author, "orcid").orElse(J.str(a, "raw_orcid")), t),
                  sourceAuthorId = J.str(author, "id").map(J.tail),
                  affiliationRaw = Option(aff).filter(_.nonEmpty),
                  institutionId = firstInst,
                  provenance = p.prov(Source.wire, id, SchemaVersions.AuthorMention)
                )
              )
            }
        }
      }.toVector)
      venue <- venueOf(v, p)
      topics <- Enrich.seq(
        (J.arr(v, "topics") ++ J.get(v, "primary_topic").toVector).flatMap { tp =>
          J.str(tp, "id").map { tid =>
            val local = J.tail(tid)
            val name = J.str(tp, "display_name").getOrElse(local)
            Enrich.checked(
              Topic(
                topicId = s"topic:openalex:$local",
                name = name,
                normalizedName = TextNorm.normalizeTitle(name),
                parentTopicId = None,
                provenance = p.prov(Source.wire, s"topic:openalex:$local", SchemaVersions.Topic)
              )
            )
          }
        }.toVector
      )
      links = List(
        J.str(v, "doi"),
        J.get(v, "primary_location").flatMap(J.str(_, "landing_page_url")),
        J.get(v, "open_access").flatMap(J.str(_, "oa_url"))
      ).flatten.distinct.toVector
      work <- Enrich.checked(
        WorkRecord(
          workId = workId,
          source = Source,
          sourceRecordId = id,
          title = title,
          normalizedTitle = TextNorm.normalizeTitle(title),
          year = J
            .get(v, "publication_year")
            .flatMap(J.int)
            .filter(y => y >= Validation.MinYear && y <= Validation.MaxYear),
          venueId = venue.map(_.venueId),
          venueName = venue.map(_.name),
          workType = J.str(v, "type"),
          doi = doi,
          arxivId = None,
          links = links,
          topicIds = topics.map(_.topicId).distinct,
          authors = mentions,
          abstractTextRef = None,
          provenance = p.prov(Source.wire, id, SchemaVersions.Work)
        )
      )
    yield Normalized(work, venue.toVector, institutions, topics.distinctBy(_.topicId))

  /** An OpenAlex author profile yields the institutions it names (there is no core record for a
    * profile itself; its ORCID reaches blocking through the works' author IDs and ORCIDs).
    */
  def normalizeAuthor(
      v: ujson.Value,
      p: JobParams,
      t: Tally
  ): Either[Failure, Vector[Institution]] =
    for
      _ <- J.str(v, "id").toRight((Reason.MissingKey, "OpenAlex author has no id"))
      _ = if J.str(v, "orcid").isDefined then t.inc("authors_with_orcid")
      raw = (J.arr(v, "last_known_institutions") ++
        J.arr(v, "affiliations").flatMap(a => J.get(a, "institution").toVector))
        .flatMap(institution(_, p))
      insts <- Enrich.seq(raw.toVector)
    yield insts.distinctBy(_.institutionId)

/** ORCID iD list normalizer: one iD per line. */
object OrcidNormalizer:
  def normalize(line: String): Either[Failure, String] =
    Orcid.normalize(line).left.map(e => (Reason.InvalidOrcid, Rejects.describe(e)))

/** Pure map-side steps of the enrichment sources. */
object EnrichmentProcessor:
  private def finish[A](
      out: Out,
      p: JobParams,
      source: SourceType,
      stage: String,
      id: String,
      line: String
  )(
      r: Either[Failure, A]
  )(ok: A => Unit): Unit =
    r match
      case Left((reason, detail)) =>
        Rejects.add(out, p, source.wire, stage, id, reason, detail, Some(line))
      case Right(a) =>
        out.tally.inc(Ctr.Normalized)
        out.tally.inc(s"normalized.${source.wire}")
        ok(a)

  private def begin(source: SourceType): Out =
    val out = new Out
    out.tally.inc(Ctr.Input)
    out.tally.inc(s"input.${source.wire}")
    out

  def crossref(offset: Long, line: String, p: JobParams): Out =
    val out = begin(SourceType.Crossref)
    val stage = "crossref-normalize"
    JsonLine.parse(line) match
      case Left((reason, detail)) =>
        Rejects.add(
          out,
          p,
          "crossref",
          stage,
          JsonLine.anonymousId(offset, line),
          reason,
          detail,
          Some(line)
        )
      case Right(v) =>
        val id = J.str(v, "DOI").getOrElse(JsonLine.anonymousId(offset, line))
        finish(out, p, SourceType.Crossref, stage, id, line)(
          CrossrefNormalizer.normalize(v, p, out.tally)
        ) { w =>
          out.record(DatasetContracts.normalizedWorks, "crossref", w.workId, w)
        }
    out

  def openAlexWork(offset: Long, line: String, p: JobParams): Out =
    val out = begin(SourceType.OpenAlex)
    val stage = "openalex-normalize"
    JsonLine.parse(line) match
      case Left((reason, detail)) =>
        Rejects.add(
          out,
          p,
          "openalex",
          stage,
          JsonLine.anonymousId(offset, line),
          reason,
          detail,
          Some(line)
        )
      case Right(v) =>
        val id = J.str(v, "id").map(J.tail).getOrElse(JsonLine.anonymousId(offset, line))
        finish(out, p, SourceType.OpenAlex, stage, id, line)(
          OpenAlexNormalizer.normalize(v, p, out.tally)
        ) { n =>
          out.record(DatasetContracts.normalizedWorks, "openalex", n.work.workId, n.work)
          n.venues.foreach(x => out.record(DatasetContracts.venues, "openalex", x.venueId, x))
          n.institutions.foreach(x =>
            out.record(DatasetContracts.institutions, "openalex", x.institutionId, x)
          )
          n.topics.foreach(x => out.record(DatasetContracts.topics, "openalex", x.topicId, x))
        }
    out

  def openAlexAuthor(offset: Long, line: String, p: JobParams): Out =
    val out = begin(SourceType.OpenAlex)
    out.tally.inc("input.openalex-authors")
    val stage = "openalex-authors-normalize"
    JsonLine.parse(line) match
      case Left((reason, detail)) =>
        Rejects.add(
          out,
          p,
          "openalex",
          stage,
          JsonLine.anonymousId(offset, line),
          reason,
          detail,
          Some(line)
        )
      case Right(v) =>
        val id = J.str(v, "id").map(J.tail).getOrElse(JsonLine.anonymousId(offset, line))
        finish(out, p, SourceType.OpenAlex, stage, id, line)(
          OpenAlexNormalizer.normalizeAuthor(v, p, out.tally)
        ) { is =>
          is.foreach(x => out.record(DatasetContracts.institutions, "openalex", x.institutionId, x))
        }
    out
