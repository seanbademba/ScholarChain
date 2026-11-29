package io.scholarchain.storage

import io.scholarchain.core.{
  Codec,
  EdgeClass,
  GraphEdge,
  GraphNode,
  IdKinds,
  NodeClass,
  RecordContract,
  ResearcherMetrics
}
import upickle.default.{ReadWriter, macroRW}

import scala.collection.immutable.SortedMap
import scala.collection.mutable
import scala.util.Try

final case class GraphLoadInput(
    nodes: Vector[GraphNode],
    relationships: Vector[GraphEdge],
    researcherMetrics: Vector[ResearcherMetrics]
)

object GraphLoadInput:
  val maxRecordsPerDataset = 250000
  val maxInputBytesPerDataset: Int = 128 * 1024 * 1024

  def fromJsonLines(
      nodes: String,
      relationships: String,
      researcherMetrics: String = ""
  ): StorageResult[GraphLoadInput] =
    fromJsonLines(
      nodes,
      relationships,
      researcherMetrics,
      maxInputBytesPerDataset,
      maxRecordsPerDataset
    )

  /** The same decode with explicit bounds, so tests can probe the boundary on small inputs. */
  private[storage] def fromJsonLines(
      nodes: String,
      relationships: String,
      researcherMetrics: String,
      maxBytes: Int,
      maxRecords: Int
  ): StorageResult[GraphLoadInput] =
    for
      ns <- decode[GraphNode](nodes, "graph nodes", maxBytes, maxRecords)
      es <- decode[GraphEdge](relationships, "graph edges", maxBytes, maxRecords)
      ms <- decode[ResearcherMetrics](researcherMetrics, "researcher metrics", maxBytes, maxRecords)
    yield GraphLoadInput(ns, es, ms)

  private def decode[A: RecordContract](
      json: String,
      name: String,
      maxBytes: Int,
      maxRecords: Int
  ): StorageResult[Vector[A]] =
    if Storage.bytes(json).length > maxBytes ||
      json.linesIterator.take(maxRecords + 1).size > maxRecords
    then
      Storage.invalid(
        "neptune-decode",
        s"$name exceeds the local loader bound of ${Storage.byteBound(maxBytes)} or $maxRecords records"
      )
    else
      Codec
        .parseLines[A](json)
        .left
        .map(errors =>
          StorageFailure(
            FailureKind.Invalid,
            "neptune-decode",
            s"$name: ${errors.head.path} (${errors.head.code})"
          )
        )

final case class GraphLoadManifest(
    schemaVersion: Int,
    runId: String,
    codeVersion: String,
    sourcePrefix: String,
    nodeCount: Int,
    relationshipCount: Int,
    metricCount: Int,
    files: SortedMap[String, String]
)

object GraphLoadManifest:
  given ReadWriter[GraphLoadManifest] = macroRW

final case class StagedGraph(manifest: GraphLoadManifest, manifestObject: StoredObject)
final case class GraphLoadJob(id: String)
final case class GraphLoadStatus(state: String, errors: Option[Long]):
  def succeeded: Boolean = state == "LOAD_COMPLETED" && errors.contains(0L)

trait GraphIngestion:
  def start(staged: StagedGraph): StorageResult[GraphLoadJob]
  def status(job: GraphLoadJob): StorageResult[GraphLoadStatus]

trait GraphRead:
  def researcher(researcherId: String): StorageResult[String]
  def coauthorships(researcherId: String, limit: Int): StorageResult[String]

/** Bounded conversion of validated Spark records into immutable Neptune openCypher bulk loads. */
final class GraphLoader(objects: ObjectLoader, ingestion: GraphIngestion, ledger: LoadLedger):
  def stage(runId: String, input: GraphLoadInput): StorageResult[StagedGraph] =
    ledger.audited("neptune-stage", runId) {
      for
        _ <- GraphCsv.validate(runId, input)
        csv <- GraphCsv.render(input)
        codeVersion = input.nodes.head.provenance.codeVersion
        fileHashes = csv.map((name, body) => name -> Storage.sha256(body))
        digest = Storage.sha256(fileHashes.iterator.mkString("\n"))
        prefix <- ObjectKey.versioned(ObjectZone.Graph, runId, "neptune", digest)
        source = ObjectSource("spark-graph", runId, runId)
        _ <- Storage.fold(csv, ()) { (_, file) =>
          val (name, body) = file
          ObjectKey
            .versioned(ObjectZone.Graph, runId, "neptune", digest, name)
            .flatMap(key => objects.put(key, body, source, "text/csv"))
            .map(_ => ())
        }
        manifest = GraphLoadManifest(
          1,
          runId,
          codeVersion,
          prefix.value + "/",
          input.nodes.size,
          input.relationships.size,
          input.researcherMetrics.size,
          fileHashes
        )
        manifestKey <- ObjectKey.versioned(
          ObjectZone.Graph,
          runId,
          "neptune-manifests",
          s"$digest.json"
        )
        manifestObject <- objects.put(
          manifestKey,
          Storage.bytes(upickle.default.write(manifest)),
          source,
          "application/json"
        )
      yield StagedGraph(manifest, manifestObject)
    }

  def start(staged: StagedGraph): StorageResult[GraphLoadJob] =
    ledger.audited("neptune-start", staged.manifestObject.key.value)(ingestion.start(staged))

  def status(job: GraphLoadJob): StorageResult[GraphLoadStatus] =
    ledger.audited("neptune-status", job.id)(ingestion.status(job)).flatMap { status =>
      if status.state == "LOAD_FAILED" || status.state == "LOAD_CANCELLED" ||
        status.state == "LOAD_COMPLETED" && !status.succeeded
      then ledger.event("neptune-status", job.id, 1, FailureKind.Rejected).map(_ => status)
      else Right(status)
    }

private object GraphCsv:
  private val nodeColumns = Vector(":ID", ":LABEL", "displayLabel:String")
  private val relationshipColumns = Vector(":ID", ":START_ID", ":END_ID", ":TYPE")
  private val provenanceColumns =
    Vector("sourceDataset", "sourceRecordId", "sourceSnapshot", "runId", "codeVersion").map(
      _ +
        ":String"
    ) :+ "schemaVersion:Int"
  private val linkColumns = Vector("windowStartYear:Int", "windowEndYear:Int")
  private val reserved = (
    nodeColumns ++ relationshipColumns ++ provenanceColumns ++ linkColumns ++
      Seq("metricsByWindow:String", "evidencePointer:String")
  ).map(_.takeWhile(_ != ':')).toSet - ""
  private val propertyName = "[A-Za-z][A-Za-z0-9_]{0,63}".r
  private val maxPropertyColumns = 64
  private val maxCellChars = 1024 * 1024
  val csvByteBound: Int = 256 * 1024 * 1024
  private final case class Budget(remaining: Int, bound: Int)
  private val workIdsJson = "representativeWorkIdsJson"

  def validate(runId: String, input: GraphLoadInput): StorageResult[Unit] =
    validate(runId, input, GraphLoadInput.maxRecordsPerDataset)

  private[storage] def validate(
      runId: String,
      input: GraphLoadInput,
      maxRecords: Int
  ): StorageResult[Unit] =
    val sizes = Seq(input.nodes.size, input.relationships.size, input.researcherMetrics.size)
    if input.nodes.isEmpty || sizes.exists(_ > maxRecords) then
      fail(s"expected a nonempty graph with at most $maxRecords records per dataset")
    else
      val nodes = input.nodes.iterator.map(n => n.nodeId -> n).toMap
      val edges = input.relationships.map(_.edgeId)
      val metricKeys =
        input.researcherMetrics.map(m => (m.researcherId, m.windowStartYear, m.windowEndYear))
      val records = input.nodes.map(_.provenance) ++ input.relationships.map(_.provenance) ++
        input.researcherMetrics.map(_.provenance)
      if nodes.size != input.nodes.size || edges.distinct.size != edges.size ||
        metricKeys.distinct.size != metricKeys.size
      then fail("duplicate node, relationship, or metric identity")
      else if records.exists(p => p.runId != runId || p.codeVersion != records.head.codeVersion)
      then fail("records originate from different Spark runs or code versions")
      else
        for
          _ <- Storage.fold(input.nodes, ()) { (_, node) =>
            validateRecord(node, node.nodeId).flatMap(_ => validateProperties(node.properties))
          }
          authored = input.relationships.iterator
            .filter(_.edgeType == EdgeClass.Authored)
            .map(e => (e.fromId, e.toId))
            .toSet
          _ <- Storage.fold(input.relationships, ()) { (_, edge) =>
            for
              _ <- validateRecord(edge, edge.edgeId)
              _ <- validateProperties(edge.properties)
              _ <- validateRelationship(edge, nodes, authored)
            yield ()
          }
          _ <- Storage.fold(input.researcherMetrics, ()) { (_, metric) =>
            validateRecord(metric, metric.researcherId).flatMap { _ =>
              if nodes.get(metric.researcherId).exists(_.nodeType == NodeClass.Researcher) &&
                metric.maxTeamWorkIds.forall(id => authored.contains((metric.researcherId, id)))
              then Right(())
              else fail(s"missing researcher or work authorship for metric ${metric.researcherId}")
            }
          }
        yield ()

  private def validateRecord[A](record: A, id: String)(using
      contract: RecordContract[A]
  ): StorageResult[Unit] =
    Try(contract.validate(record)).toOption match
      case Some(Nil) => Right(())
      case Some(errors) => fail(s"$id: ${errors.head.path} (${errors.head.code})")
      case None => fail(s"$id: invalid record")

  private def validateProperties(properties: SortedMap[String, String]): StorageResult[Unit] =
    if properties.size > maxPropertyColumns then fail("too many Neptune property columns")
    else if properties.keysIterator.exists(key => !propertyName.matches(key) || reserved(key)) ||
      properties.valuesIterator.exists(value => value == null || value.length > 65536)
    then fail("malformed or reserved Neptune property")
    else Right(())

  private def validateRelationship(
      edge: GraphEdge,
      nodes: Map[String, GraphNode],
      authored: Set[(String, String)]
  ): StorageResult[Unit] =
    import NodeClass.*
    val classes = for
      from <- nodes.get(edge.fromId)
      to <- nodes.get(edge.toId)
    yield (from.nodeType, to.nodeType)
    val typed = classes.exists { (from, to) =>
      edge.edgeType match
        case EdgeClass.Authored => (from, to) == (Researcher, Work)
        case EdgeClass.CoauthoredWith => (from, to) == (Researcher, Researcher)
        case EdgeClass.PublishedIn => (from, to) == (Work, Venue)
        case EdgeClass.AffiliatedWith => (from, to) == (Researcher, Institution)
        case EdgeClass.HasTopic => (from == Researcher || from == Work) && to == Topic
        case EdgeClass.ResolvesTo => (from, to) == (AuthorMention, Researcher)
        case EdgeClass.DerivedFrom | EdgeClass.SupportedBy => true
    }
    if !typed then fail(s"missing or invalid endpoints for ${edge.edgeId}")
    else if edge.edgeType == EdgeClass.CoauthoredWith then
      validateCoauthorEvidence(edge, nodes, authored)
    else Right(())

  private def validateCoauthorEvidence(
      edge: GraphEdge,
      nodes: Map[String, GraphNode],
      authored: Set[(String, String)]
  ): StorageResult[Unit] =
    val properties = edge.properties
    val fact = for
      works <- representativeWorks(edge)
      start <- edge.windowStartYear
      end <- edge.windowEndYear
      first <- properties.get("firstCollaborationYear").flatMap(_.toIntOption)
      last <- properties.get("lastCollaborationYear").flatMap(_.toIntOption)
      count <- properties.get("jointPublicationCount").flatMap(_.toLongOption)
      pointer <- properties.get("coauthorEdgeId")
      if start <= first && first <= last && last <= end
      if count > 0 && count >= works.size
      if IdKinds.CoauthorEdge.isValid(pointer) && pointer == edge.provenance.sourceRecordId
      if works.nonEmpty && works.distinct == works && works.forall(IdKinds.Work.isValid)
      if works.forall { id =>
        nodes.get(id).exists { work =>
          work.nodeType == NodeClass.Work &&
          work.properties
            .get("publicationYear")
            .forall(_.toIntOption.exists(y => y >= first && y <= last)) &&
          authored.contains((edge.fromId, id)) && authored.contains((edge.toId, id))
        }
      }
    yield ()
    if fact.isDefined then Right(())
    else fail(s"invalid temporal properties or supporting work evidence for ${edge.edgeId}")

  private def representativeWorks(edge: GraphEdge): Option[Vector[String]] =
    edge.properties.get(workIdsJson) match
      case Some(json) =>
        Try(ujson.read(json)).toOption.collect {
          case ujson.Arr(values) if values.forall(_.isInstanceOf[ujson.Str]) =>
            values.iterator.map(_.str).toVector
        }
      case None => edge.properties.get("representativeWorkIds").map(_.split("\\|", -1).toVector)

  def render(input: GraphLoadInput): StorageResult[SortedMap[String, Array[Byte]]] =
    render(input, csvByteBound)

  /** Renders with an explicit total byte bound across all files (tests probe the boundary). */
  private[storage] def render(
      input: GraphLoadInput,
      bound: Int
  ): StorageResult[SortedMap[String, Array[Byte]]] =
    val metrics = input.researcherMetrics.groupBy(_.researcherId)
    val nodeGroups = input.nodes.groupBy(_.nodeType).toVector.sortBy(_._1.wire)
    val edgeGroups = input.relationships.groupBy(_.edgeType).toVector.sortBy(_._1.wire)
    val nodeFiles = nodeGroups.map { (klass, rows) =>
      s"nodes-${klass.wire}.csv" -> ((budget: Int) => nodes(rows, metrics, Budget(budget, bound)))
    }
    val edgeFiles = edgeGroups.map { (klass, rows) =>
      s"edges-${klass.wire}.csv" -> ((budget: Int) => edges(rows, Budget(budget, bound)))
    }
    Storage
      .fold(nodeFiles ++ edgeFiles, (SortedMap.empty[String, Array[Byte]], bound)) {
        case ((files, budget), (name, renderFile)) =>
          renderFile(budget).map(bytes => (files.updated(name, bytes), budget - bytes.length))
      }
      .map(_._1)

  private def propertyColumns(keys: Iterator[String]): StorageResult[Vector[String]] =
    val distinct = mutable.TreeSet.empty[String]
    while keys.hasNext && distinct.size <= maxPropertyColumns do distinct += keys.next()
    if distinct.size > maxPropertyColumns then fail("too many Neptune property columns in a class")
    else Right(distinct.toVector)

  private def nodes(
      values: Vector[GraphNode],
      metrics: Map[String, Vector[ResearcherMetrics]],
      budget: Budget
  ): StorageResult[Array[Byte]] =
    propertyColumns(values.iterator.flatMap(_.properties.keysIterator)).flatMap { props =>
      val isResearcher = values.head.nodeType == NodeClass.Researcher
      val metricHeader = Option.when(isResearcher)("metricsByWindow:String").toVector
      val header = nodeColumns ++ provenanceColumns ++ metricHeader ++ props.map(_ + ":String")
      val rows = values.sortBy(_.nodeId).iterator.map { node =>
        val metric = if isResearcher then
          metricCell(metrics.getOrElse(node.nodeId, Vector.empty)).map(Vector(_))
        else Right(Vector.empty[String])
        metric.map { metricValue =>
          Vector(node.nodeId, node.nodeType.toString, node.label) ++ provenance(node.provenance) ++
            metricValue ++ props.map(node.properties.getOrElse(_, ""))
        }
      }
      csv(header, rows, budget)
    }

  private def metricCell(metrics: Vector[ResearcherMetrics]): StorageResult[String] =
    val ordered = metrics.sortBy(m => (m.windowStartYear, m.windowEndYear))
    Storage
      .fold(ordered, new StringBuilder("[")) { (cell, metric) =>
        val json = Codec.write(metric)
        if json.length >= maxCellChars - cell.length then fail("metrics exceed the CSV cell bound")
        else
          if cell.length > 1 then cell.append(',')
          Right(cell.append(json))
      }
      .map(_.append(']').toString)

  private val coauthorTypes =
    Map(
      "jointPublicationCount" -> "Long",
      "firstCollaborationYear" -> "Int",
      "lastCollaborationYear" -> "Int"
    )

  private def edges(values: Vector[GraphEdge], budget: Budget): StorageResult[Array[Byte]] =
    val isCoauthor = values.head.edgeType == EdgeClass.CoauthoredWith
    val keys = values.iterator.flatMap(_.properties.keysIterator)
    propertyColumns(keys).flatMap { allProps =>
      val props = if isCoauthor then allProps.filterNot(_ == workIdsJson) else allProps
      val propertyTypes = if isCoauthor then coauthorTypes else Map.empty[String, String]
      val evidenceHeader = if isCoauthor then
        Vector("evidencePointer:String", s"$workIdsJson:String")
      else Vector.empty
      val header = relationshipColumns ++ provenanceColumns ++ linkColumns ++ evidenceHeader ++
        props.map(key => s"$key:${propertyTypes.getOrElse(key, "String")}")
      val rows = values.sortBy(_.edgeId).iterator.map { edge =>
        val window = Vector(edge.windowStartYear, edge.windowEndYear).map(_.fold("")(_.toString))
        val evidence = if isCoauthor then
          representativeWorks(edge).fold(fail[Vector[String]]("invalid supporting work evidence")) {
            ids =>
              Right(
                Vector(
                  edge.properties("coauthorEdgeId"),
                  ujson.write(ujson.Arr.from(ids.map(ujson.Str(_))))
                )
              )
          }
        else Right(Vector.empty[String])
        evidence.map { pointer =>
          Vector(edge.edgeId, edge.fromId, edge.toId, edge.edgeType.label) ++
            provenance(edge.provenance) ++ window ++ pointer ++ props.map(
              edge.properties.getOrElse(_, "")
            )
        }
      }
      csv(header, rows, budget)
    }

  private def provenance(p: io.scholarchain.core.Provenance): Vector[String] =
    Vector(
      p.sourceDataset,
      p.sourceRecordId,
      p.sourceSnapshot,
      p.runId,
      p.codeVersion,
      p.schemaVersion.toString
    )

  private def csv(
      header: Vector[String],
      rows: Iterator[StorageResult[Vector[String]]],
      budget: Budget
  ): StorageResult[Array[Byte]] =
    val writer = new java.io.ByteArrayOutputStream
    def write(bytes: Array[Byte]): StorageResult[Unit] =
      if bytes.length > budget.remaining - writer.size() then
        fail(s"CSV output exceeds the ${Storage.byteBound(budget.bound)} local bound")
      else Right(writer.write(bytes))

    val comma = Storage.bytes(",")
    val newline = Storage.bytes("\r\n")
    val allRows = Iterator.single(Right(header)) ++ rows
    var result: StorageResult[Unit] = Right(())
    while result.isRight && allRows.hasNext do
      result = allRows.next().flatMap { row =>
        Storage
          .fold(row.zipWithIndex, ()) { (_, field) =>
            val (value, index) = field
            if value.length > maxCellChars then fail("CSV field exceeds the local cell bound")
            else
              val encoded =
                if value.exists(c => c == ',' || c == '"' || c == '\r' || c == '\n')
                then "\"" + value.replace("\"", "\"\"") + "\""
                else value
              val separator = if index == 0 then Right(()) else write(comma)
              separator.flatMap(_ => write(Storage.bytes(encoded)))
          }
          .flatMap(_ => write(newline))
      }
    result.map(_ => writer.toByteArray)

  private def fail[A](detail: String): StorageResult[A] = Storage.invalid("neptune-stage", detail)
