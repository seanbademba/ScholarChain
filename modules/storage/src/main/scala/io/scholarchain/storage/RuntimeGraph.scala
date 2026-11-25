package io.scholarchain.storage

import io.scholarchain.core.{
  CanonicalResearcher,
  GraphWindow,
  IdKinds,
  Provenance,
  ResearcherMetrics,
  SchemaVersions
}
import java.time.Duration
import scala.jdk.CollectionConverters.*
import scala.util.Try
import software.amazon.awssdk.awscore.AwsRequestOverrideConfiguration
import software.amazon.awssdk.core.document.Document
import software.amazon.awssdk.services.neptunedata.NeptunedataClient
import software.amazon.awssdk.services.neptunedata.model.ExecuteOpenCypherQueryRequest

final case class RuntimeHop(
    edgeId: String,
    from: String,
    to: String,
    jointPublicationCount: Long,
    firstYear: Int,
    lastYear: Int,
    workIds: Vector[String],
    window: GraphWindow,
    provenance: Provenance
)

final case class RuntimeWork(workId: String, title: String, provenance: Provenance)

final case class RuntimeScope(
    topic: Option[String] = None,
    venue: Option[String] = None,
    institution: Option[String] = None
)

final case class RuntimeCommunity(
    communityId: String,
    size: Long,
    crossCommunityEdges: Long,
    neighborIds: Vector[String],
    window: GraphWindow,
    provenance: Provenance
)

final case class RuntimeSnapshot(
    runId: String,
    window: GraphWindow,
    researchers: Vector[CanonicalResearcher],
    metrics: Vector[ResearcherMetrics],
    communities: Vector[RuntimeCommunity],
    scope: RuntimeScope = RuntimeScope()
)

trait RuntimeGraphRead:
  def coauthors(
      researcherId: String,
      window: GraphWindow,
      limit: Int
  ): StorageResult[Vector[RuntimeHop]]
  def shortestPath(
      from: String,
      to: String,
      window: GraphWindow,
      maxHops: Int
  ): StorageResult[Option[Vector[RuntimeHop]]]
  def works(workIds: Vector[String]): StorageResult[Vector[RuntimeWork]]

/** Reader for the Phase 7 graph export. Inject a Neptune data client with read-only IAM access. */
final class AwsRuntimeGraphRead(readOnlyClient: NeptunedataClient, runId: String)
    extends RuntimeGraphRead:
  private val operation = "neptune-runtime-query"
  private val maxHopsAllowed = 5
  private val maxCoauthors = 100
  private val maxWorks = 40
  private val maxRepresentativeWorks = 8
  private val deadline = AwsRequestOverrideConfiguration
    .builder()
    .apiCallTimeout(Duration.ofMillis(750))
    .apiCallAttemptTimeout(Duration.ofMillis(600))
    .build()
  private val timeoutHint = "USING QUERY:TIMEOUTMILLISECONDS 450 "

  def coauthors(
      researcherId: String,
      window: GraphWindow,
      limit: Int
  ): StorageResult[Vector[RuntimeHop]] =
    if !IdKinds.Researcher.isValid(researcherId) || !validWindow(
        window
      ) || limit < 1 || limit > maxCoauthors
    then invalid("invalid researcher, window, or coauthor limit")
    else
      val statement = "MATCH (a:Researcher)-[e:COAUTHORED_WITH]-(b:Researcher) " +
        s"WHERE id(a) = $$from AND id(a) <> id(b) AND ${edgeScope("e")} " +
        s"RETURN ${hop("a", "e", "b")} AS hop ORDER BY e.jointPublicationCount DESC, id(e) LIMIT $limit"
      for
        rows <- query(statement, scoped(window, "from" -> researcherId), limit)
        hops <- decode {
          val result = rows.map(row => readHop(row("hop"), window))
          require(
            result
              .forall(_.from == researcherId) && result.map(_.to).distinct.size == result.size &&
              result.map(_.edgeId).distinct.size == result.size
          )
          result.sortBy(h => (-h.jointPublicationCount, h.edgeId))
        }
      yield hops

  def shortestPath(
      from: String,
      to: String,
      window: GraphWindow,
      maxHops: Int
  ): StorageResult[Option[Vector[RuntimeHop]]] =
    if !IdKinds.Researcher.isValid(from) || !IdKinds.Researcher.isValid(to) || from == to ||
      !validWindow(window) || maxHops < 1 || maxHops > maxHopsAllowed
    then invalid("invalid endpoints, window, or path depth")
    else
      val params = scoped(window, "from" -> from, "to" -> to)
      def firstAt(depth: Int): StorageResult[Option[Vector[RuntimeHop]]] =
        query(pathStatement(depth), params, 1).flatMap {
          case Vector() if depth < maxHops => firstAt(depth + 1)
          case Vector() => Right(None)
          case Vector(row) =>
            decode {
              val hops = row("hops").asList().asScala.iterator.map(readHop(_, window)).toVector
              require(
                hops.size == depth && hops.head.from == from && hops.last.to == to &&
                  hops.zip(hops.drop(1)).forall((a, b) => a.to == b.from) &&
                  (hops.head.from +: hops.map(_.to)).distinct.size == depth + 1 &&
                  hops.map(_.edgeId).distinct.size == depth
              )
              Some(hops)
            }
          case _ => AwsCall.malformed(operation)
        }
      firstAt(1)

  def works(workIds: Vector[String]): StorageResult[Vector[RuntimeWork]] =
    if workIds.size > maxWorks || workIds.distinct != workIds ||
      workIds.exists(id => id.length > 512 || !IdKinds.Work.isValid(id))
    then invalid("invalid or unbounded work ID request")
    else if workIds.isEmpty then Right(Vector.empty)
    else
      val statement = "MATCH (w:Work) WHERE id(w) IN $workIds AND w.runId = $runId " +
        s"RETURN id(w) AS workId, w.displayLabel AS title, ${provenanceProjection("w")} AS provenance " +
        s"ORDER BY id(w) LIMIT $maxWorks"
      query(
        statement,
        ujson.Obj("runId" -> runId, "workIds" -> ujson.Arr.from(workIds)),
        workIds.size
      )
        .flatMap { rows =>
          decode {
            val records = rows.map { row =>
              val workId = field(row, "workId", 512)
              require(IdKinds.Work.isValid(workId))
              RuntimeWork(
                workId,
                field(row, "title", 512),
                readProvenance(row("provenance"), SchemaVersions.GraphNode.current)
              )
            }
            val byId = records.map(record => record.workId -> record).toMap
            require(byId.size == records.size && byId.keySet.subsetOf(workIds.toSet))
            workIds.flatMap(byId.get)
          }
        }

  private def pathStatement(depth: Int): String =
    val edges = (0 until depth).map(i => s"e$i")
    val chain = edges.zipWithIndex
      .map((edge, i) => s"-[$edge:COAUTHORED_WITH]-(n${i + 1}:Researcher)")
      .mkString
    val distinctNodes = for
      a <- 0 to depth
      b <- (a + 1) to depth
    yield s"id(n$a) <> id(n$b)"
    val conditions =
      Seq("id(n0) = $from", s"id(n$depth) = $$to") ++ edges.map(edgeScope) ++ distinctNodes
    val projection =
      edges.zipWithIndex.map((edge, i) => hop(s"n$i", edge, s"n${i + 1}")).mkString(", ")
    val order = edges.map(edge => s"id($edge)").mkString(", ")
    s"MATCH (n0:Researcher)$chain WHERE ${conditions.mkString(" AND ")} " +
      s"RETURN [$projection] AS hops ORDER BY $order LIMIT 1"

  private def edgeScope(edge: String): String =
    s"$edge.runId = $$runId AND $edge.windowStartYear = $$startYear AND $edge.windowEndYear = $$endYear"

  private def hop(from: String, edge: String, to: String): String =
    s"{fromId: id($from), toId: id($to), edgeId: id($edge), " +
      s"jointPublicationCount: $edge.jointPublicationCount, firstYear: $edge.firstCollaborationYear, " +
      s"lastYear: $edge.lastCollaborationYear, startYear: $edge.windowStartYear, endYear: $edge.windowEndYear, " +
      s"workIdsJson: $edge.representativeWorkIdsJson, evidencePointer: $edge.evidencePointer, " +
      s"provenance: ${provenanceProjection(edge)}}"

  private def provenanceProjection(name: String): String =
    s"{sourceDataset: $name.sourceDataset, sourceRecordId: $name.sourceRecordId, " +
      s"sourceSnapshot: $name.sourceSnapshot, runId: $name.runId, codeVersion: $name.codeVersion, " +
      s"schemaVersion: $name.schemaVersion}"

  private def scoped(window: GraphWindow, extra: (String, ujson.Value)*): ujson.Obj =
    ujson.Obj.from(
      Seq[(String, ujson.Value)](
        "runId" -> runId,
        "startYear" -> window.startYear,
        "endYear" -> window.endYear
      ) ++ extra
    )

  private def query(
      statement: String,
      parameters: ujson.Obj,
      limit: Int
  ): StorageResult[Vector[Document]] =
    if !IdKinds.Run.isValid(runId) then invalid("invalid graph run ID")
    else
      AwsCall(operation) {
        val request = ExecuteOpenCypherQueryRequest
          .builder()
          .openCypherQuery(timeoutHint + statement)
          .parameters(ujson.write(parameters))
          .overrideConfiguration(deadline)
          .build()
        val response = readOnlyClient.executeOpenCypherQuery(request)
        decode {
          val result = response.results().asList()
          require(result.size() <= limit)
          result.asScala.toVector
        }
      }

  private def readHop(raw: Document, window: GraphWindow): RuntimeHop =
    val from = field(raw, "fromId", 256)
    val to = field(raw, "toId", 256)
    val edgeId = field(raw, "edgeId", 128)
    val first = integer(raw, "firstYear")
    val last = integer(raw, "lastYear")
    val count = number(raw, "jointPublicationCount")
    val provenance = readProvenance(raw("provenance"), SchemaVersions.GraphEdge.current)
    val evidence = field(raw, "evidencePointer", 128)
    val works = ujson.read(field(raw, "workIdsJson", 8192)).arr.iterator.map(_.str).toVector
    require(
      IdKinds.Researcher.isValid(from) && IdKinds.Researcher.isValid(to) && from != to &&
        IdKinds.GraphEdge.isValid(edgeId) && IdKinds.CoauthorEdge.isValid(evidence) &&
        evidence == provenance.sourceRecordId && integer(raw, "startYear") == window.startYear &&
        integer(raw, "endYear") == window.endYear && first >= window.startYear &&
        last <= window.endYear && first <= last && works.nonEmpty && works.size <= maxRepresentativeWorks &&
        works.size <= count && works.distinct == works &&
        works.forall(id => id.length <= 512 && IdKinds.Work.isValid(id))
    )
    RuntimeHop(edgeId, from, to, count, first, last, works, window, provenance)

  private def readProvenance(raw: Document, schema: Int): Provenance =
    val value = Provenance(
      field(raw, "sourceDataset", 256),
      field(raw, "sourceRecordId", 512),
      field(raw, "sourceSnapshot", 256),
      field(raw, "runId", 128),
      field(raw, "codeVersion", 256),
      integer(raw, "schemaVersion")
    )
    require(value.runId == runId && value.schemaVersion == schema)
    value

  extension (value: Document) private def apply(name: String): Document = value.asMap().get(name)

  private def number(row: Document, name: String): Long =
    new java.math.BigDecimal(row(name).asNumber().toString).longValueExact()

  private def integer(row: Document, name: String): Int = Math.toIntExact(number(row, name))

  private def field(row: Document, name: String, max: Int): String =
    val value = row(name).asString()
    require(value.nonEmpty && value.length <= max && !value.isBlank)
    value

  private def validWindow(window: GraphWindow): Boolean =
    GraphWindow.validate("window", window).isEmpty

  private def decode[A](body: => A): StorageResult[A] =
    Try(body).toOption.toRight(
      StorageFailure(FailureKind.Rejected, operation, "malformed graph response")
    )

  private def invalid[A](detail: String): StorageResult[A] = Storage.invalid(operation, detail)
