package io.scholarchain.hadoop

import java.io.StringReader
import javax.xml.stream.{XMLInputFactory, XMLStreamConstants, XMLStreamException}

import io.scholarchain.core.*

final case class DblpAuthor(name: String, orcidRaw: Option[String])

/** One parsed DBLP record element, before normalization. */
final case class DblpRecord(
    recordType: String,
    key: Option[String],
    mdate: Option[String],
    authors: Vector[DblpAuthor],
    title: Option[String],
    year: Option[String],
    booktitle: Option[String],
    journal: Option[String],
    ees: Vector[String],
    url: Option[String]
)

/** StAX parser for one DBLP record element.
  *
  * The character entities of `dblp.dtd` (`&uuml;`, ...) are declared in an internal DTD subset
  * built here, so no external DTD is read and external entities stay off. An undeclared entity or
  * any other XML error gives `Left(reason)`; it never throws.
  */
object DblpParser:
  /** The Latin-1 entities of dblp.dtd as (name, code point). */
  private val Entities: String =
    ("reg:174,micro:181,times:215,Agrave:192,Aacute:193,Acirc:194,Atilde:195,Auml:196,Aring:197," +
      "AElig:198,Ccedil:199,Egrave:200,Eacute:201,Ecirc:202,Euml:203,Igrave:204,Iacute:205," +
      "Icirc:206,Iuml:207,ETH:208,Ntilde:209,Ograve:210,Oacute:211,Ocirc:212,Otilde:213," +
      "Ouml:214,Oslash:216,Ugrave:217,Uacute:218,Ucirc:219,Uuml:220,Yacute:221,THORN:222," +
      "szlig:223,agrave:224,aacute:225,acirc:226,atilde:227,auml:228,aring:229,aelig:230," +
      "ccedil:231,egrave:232,eacute:233,ecirc:234,euml:235,igrave:236,iacute:237,icirc:238," +
      "iuml:239,eth:240,ntilde:241,ograve:242,oacute:243,ocirc:244,otilde:245,ouml:246," +
      "oslash:248,ugrave:249,uacute:250,ucirc:251,uuml:252,yacute:253,thorn:254,yuml:255")
      .split(',')
      .map { e =>
        val Array(n, c) = e.split(':')
        s"""<!ENTITY $n "&#$c;">"""
      }
      .mkString("\n")

  private val Prefix = s"<!DOCTYPE dblp [\n$Entities\n]>\n<dblp>"
  private val Suffix = "</dblp>"

  private def factory: XMLInputFactory =
    val f = XMLInputFactory.newInstance()
    f.setProperty(XMLInputFactory.IS_COALESCING, true)
    f.setProperty(XMLInputFactory.SUPPORT_DTD, true)
    f.setProperty(XMLInputFactory.IS_SUPPORTING_EXTERNAL_ENTITIES, false)
    f.setProperty(XMLInputFactory.IS_REPLACING_ENTITY_REFERENCES, true)
    f

  def parse(xml: String): Either[String, DblpRecord] =
    // An XML declaration inside the wrapper would be illegal; the reader never includes one.
    val r =
      try Some(factory.createXMLStreamReader(new StringReader(Prefix + xml.trim + Suffix)))
      catch case _: XMLStreamException => None
    r match
      case None => Left("cannot create XML reader")
      case Some(sr) =>
        try
          var depth = 0
          var recordType: Option[String] = None
          var key, mdate: Option[String] = None
          val authors = Vector.newBuilder[DblpAuthor]
          val ees = Vector.newBuilder[String]
          var title, year, booktitle, journal, url: Option[String] = None
          var field: Option[String] = None
          var fieldOrcid: Option[String] = None
          val text = new StringBuilder
          var records = 0
          while sr.hasNext do
            sr.next() match
              case XMLStreamConstants.START_ELEMENT =>
                depth += 1
                if depth == 2 then
                  records += 1
                  if records == 1 then
                    recordType = Some(sr.getLocalName)
                    for i <- 0 until sr.getAttributeCount do
                      sr.getAttributeLocalName(i) match
                        case "key" => key = Some(sr.getAttributeValue(i))
                        case "mdate" => mdate = Some(sr.getAttributeValue(i))
                        case _ => ()
                else if depth == 3 && records == 1 then
                  field = Some(sr.getLocalName)
                  fieldOrcid = None
                  text.clear()
                  for i <- 0 until sr.getAttributeCount do
                    if sr.getAttributeLocalName(i) == "orcid" then
                      fieldOrcid = Some(sr.getAttributeValue(i))
              case XMLStreamConstants.CHARACTERS | XMLStreamConstants.SPACE =>
                if depth >= 3 && field.isDefined then text.append(sr.getText)
              case XMLStreamConstants.END_ELEMENT =>
                if depth == 3 && records == 1 then
                  val t = text.toString.trim
                  field.foreach {
                    case "author" => authors += DblpAuthor(t, fieldOrcid)
                    case "title" => title = Some(t)
                    case "year" => year = Some(t)
                    case "booktitle" => booktitle = Some(t)
                    case "journal" => journal = Some(t)
                    case "ee" => if t.nonEmpty then ees += t
                    case "url" => url = Some(t)
                    case _ => ()
                  }
                  field = None
                depth -= 1
              case _ => ()
          if records == 0 then Left("no record element")
          else if records > 1 then Left(s"$records elements where one record was expected")
          else
            Right(
              DblpRecord(
                recordType.get,
                key.map(_.trim).filter(_.nonEmpty),
                mdate,
                authors.result(),
                title.filter(_.nonEmpty),
                year.filter(_.nonEmpty),
                booktitle.filter(_.nonEmpty),
                journal.filter(_.nonEmpty),
                ees.result(),
                url.filter(_.nonEmpty)
              )
            )
        catch
          case e: XMLStreamException => Left(Option(e.getMessage).getOrElse("XML error").take(300))
          case e: RuntimeException =>
            Left(s"${e.getClass.getSimpleName}: ${e.getMessage}".take(300))
        finally sr.close()

/** DBLP record to normalized works. */
object DblpNormalizer:
  /** Record types that become works. `www` and `data` are people and data entries, not works. */
  val WorkTypes: Set[String] =
    Set(
      "article",
      "inproceedings",
      "proceedings",
      "book",
      "incollection",
      "phdthesis",
      "mastersthesis"
    )

  private val DoiLink = "(?i)^https?://(dx\\.)?doi\\.org/.+".r
  private val ArxivLink = "(?i)^https?://arxiv\\.org/abs/(.+)$".r
  private val KeyAttr = "key=\"([^\"]*)\"".r

  def quickKey(xml: String): Option[String] =
    KeyAttr.findFirstMatchIn(xml.take(500)).map(_.group(1)).filter(_.trim.nonEmpty)

  def venueIdOf(key: String): Option[String] =
    val parts = key.split('/')
    if parts.length >= 3 then Some(s"venue:dblp:${parts(0)}/${parts(1)}") else None

  /** Normalize one parsed record into a work and optionally a venue. Counts side facts in `t`. */
  def normalize(
      rec: DblpRecord,
      p: JobParams,
      t: Tally
  ): Either[(String, String), (WorkRecord, Option[Venue])] =
    val key = rec.key.getOrElse("")
    for
      title <- rec.title.toRight((Reason.MissingTitle, "record has no title"))
      workId <- WorkId.dblp(key).left.map(e => (Reason.SchemaFailure, Rejects.describe(e)))
      mentions <- mentionsOf(rec, workId, p, t)
      work <- {
        val year = rec.year
          .flatMap(_.toIntOption)
          .filter(y => y >= Validation.MinYear && y <= Validation.MaxYear)
        if rec.year.isDefined && year.isEmpty then t.inc("year_invalid")
        val doi = rec.ees
          .collectFirst { case l @ DoiLink(_*) => l }
          .flatMap(WorkId.normalizeDoi(_).toOption)
        val arxiv = rec.ees.collectFirst { case ArxivLink(id) => id.trim }
        val venueName = rec.booktitle.orElse(rec.journal)
        val venueId = venueName.flatMap(_ => venueIdOf(key))
        val links =
          (rec.ees ++ rec.url.map(u => s"https://dblp.org/${u.stripPrefix("/")}")).distinct
        val w = WorkRecord(
          workId = workId,
          source = SourceType.Dblp,
          sourceRecordId = key,
          title = title,
          normalizedTitle = TextNorm.normalizeTitle(title),
          year = year,
          venueId = venueId,
          venueName = venueName,
          workType = Some(rec.recordType),
          doi = doi,
          arxivId = arxiv,
          links = links,
          topicIds = Vector.empty,
          authors = mentions,
          abstractTextRef = None,
          provenance = p.prov(SourceType.Dblp.wire, key, SchemaVersions.Work)
        )
        Validation
          .toValidated(w, WorkRecord.validate(w))
          .left
          .map(e => (Reason.SchemaFailure, Rejects.describe(e)))
      }
      venue <- venueOf(rec, work, p)
    yield (work, venue)

  private def venueOf(
      rec: DblpRecord,
      w: WorkRecord,
      p: JobParams
  ): Either[(String, String), Option[Venue]] =
    (w.venueId, w.venueName) match
      case (Some(id), Some(name)) =>
        val v = Venue(
          venueId = id,
          name = name,
          normalizedName = TextNorm.normalizeTitle(name),
          acronym = None,
          venueType = if rec.recordType == "article" then Some("journal") else Some("conference"),
          provenance = p.prov(SourceType.Dblp.wire, id, SchemaVersions.Venue)
        )
        Validation
          .toValidated(v, Venue.validate(v))
          .map(Some(_))
          .left
          .map(e => (Reason.SchemaFailure, Rejects.describe(e)))
      case _ => Right(None)

  private def mentionsOf(
      rec: DblpRecord,
      workId: String,
      p: JobParams,
      t: Tally
  ): Either[(String, String), Vector[AuthorMention]] =
    val built = rec.authors.zipWithIndex.map { (a, i) =>
      val pos = i + 1
      MentionId.of(workId, pos).left.map(e => (Reason.SchemaFailure, Rejects.describe(e))).map {
        mid =>
          val orcid = a.orcidRaw.flatMap { raw =>
            Orcid.normalize(raw) match
              case Right(o) => Some(o)
              case Left(_) =>
                t.inc("orcid_invalid")
                None
          }
          AuthorMention(
            mentionId = mid,
            workId = workId,
            position = pos,
            rawName = a.name,
            normalizedName = TextNorm.normalizeName(a.name),
            orcid = orcid,
            provenance =
              p.prov(SourceType.Dblp.wire, rec.key.getOrElse(""), SchemaVersions.AuthorMention)
          )
      }
    }
    built.collectFirst { case Left(e) => e } match
      case Some(e) => Left(e)
      case None => Right(built.collect { case Right(m) => m })

/** Pure map-side step for one DBLP record. */
object DblpProcessor:
  private val Source = SourceType.Dblp.wire
  private val Stage = "dblp-parse"

  def process(offset: Long, bytes: Array[Byte], oversize: Boolean, p: JobParams): Out =
    val out = new Out
    out.tally.inc(Ctr.Input)
    out.tally.inc(s"input.$Source")
    val xml = new String(bytes, java.nio.charset.Charset.forName(p.dblpEncoding))
    val id = DblpNormalizer.quickKey(xml).getOrElse(s"offset:$offset")
    if oversize then
      Rejects.add(
        out,
        p,
        Source,
        Stage,
        id,
        Reason.OversizeRecord,
        s"record longer than ${p.maxRecordBytes} bytes",
        Some(xml)
      )
    else
      DblpParser.parse(xml) match
        case Left(msg) =>
          Rejects.add(out, p, Source, Stage, id, Reason.MalformedXml, msg, Some(xml))
        case Right(rec) if !DblpNormalizer.WorkTypes.contains(rec.recordType) =>
          Rejects.add(
            out,
            p,
            Source,
            Stage,
            rec.key.getOrElse(id),
            Reason.UnsupportedType,
            s"record type '${rec.recordType}' is not a publication",
            Some(xml)
          )
        case Right(rec) if rec.key.isEmpty =>
          Rejects.add(
            out,
            p,
            Source,
            Stage,
            id,
            Reason.MissingKey,
            "record has no key attribute",
            Some(xml)
          )
        case Right(rec) =>
          DblpNormalizer.normalize(rec, p, out.tally) match
            case Left((reason, detail)) =>
              Rejects.add(out, p, Source, Stage, id, reason, detail, Some(xml))
            case Right((work, venue)) =>
              out.tally.inc(Ctr.Normalized)
              out.tally.inc(s"normalized.$Source")
              out.record(DatasetContracts.normalizedWorks, Source, work.workId, work)
              venue.foreach(v => out.record(DatasetContracts.venues, Source, v.venueId, v))
    out
