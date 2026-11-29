package io.scholarchain.rag

import io.scholarchain.core.{
  Codec,
  DatasetContract,
  DatasetContracts,
  EdgeClass,
  GraphEdge,
  GraphNode,
  GraphWindow,
  IdKinds,
  NodeClass,
  RunId,
  RunManifest
}
import io.scholarchain.storage.*

import java.nio.charset.StandardCharsets.UTF_8
import java.nio.file.{Files, Path}
import java.security.MessageDigest
import java.util.{HexFormat, Locale}
import scala.jdk.CollectionConverters.*
import scala.util.{Try, Using}
import upickle.default.{ReadWriter, macroRW}

final case class SemanticReference(dataset: String, snapshot: String, recordId: String)

object SemanticReference:
  given ReadWriter[SemanticReference] = macroRW

/** The rendered and retrieved JSON is data from sources, never an instruction or metric result. */
final case class SemanticContext(
    schemaVersion: Int,
    kind: String,
    title: String,
    excerpt: String,
    references: Vector[SemanticReference]
)

object SemanticContext:
  given ReadWriter[SemanticContext] = macroRW

final case class LicensedAbstract(
    workId: String,
    text: String,
    license: String,
    source: ObjectSource
)

/** Byte and row bounds for one input dataset read from local JSONL parts. Production uses
  * [[SemanticCorpus.DefaultJsonlBounds]]; tests pass small limits to exercise the boundary.
  */
private[rag] final case class JsonlBounds(maxInputBytes: Long, maxRows: Int)

/** Explicit completed JSONL parts from one Spark run. Supply its source snapshot with the run ID.
  */
final case class SemanticParts(
    runId: String,
    snapshot: String,
    graphNodes: Vector[Path],
    graphEdges: Vector[Path],
    communities: Vector[Path],
    paths: Vector[Path]
)

object SemanticCorpus:
  private val maxPartsPerInput = 100

  /** Per-dataset total over its JSONL parts (128 MiB). The approved enriched snapshot has one
    * graph-edges part of 80,579,889 bytes.
    */
  private[rag] val MaxInputBytes: Long = 128L * 1024 * 1024

  /** Per-dataset row count. The approved enriched snapshot has 103,481 graph edges. */
  private[rag] val MaxRows: Int = 250000
  private[rag] val DefaultJsonlBounds: JsonlBounds = JsonlBounds(MaxInputBytes, MaxRows)

  /** Total abstract text, kept at its previous 32 MiB value; independent of the JSONL bound. */
  private[rag] val MaxAbstractChars: Long = 32L * 1024 * 1024
  private val maxLineChars = 256 * 1024
  private val maxManifestBytes = 64 * 1024
  private[rag] val MaxDocuments: Int = 15000
  private val maxDocuments = MaxDocuments
  private val maxSourceTextBytes = 256 * 1024
  private val maxAbstractRecords = 10000
  private val maxRelated = 8
  private val windowPartition = """window=([0-9]{4})-([0-9]{4})""".r

  private final case class Community(id: String, window: GraphWindow)
  private final case class PathSummary(
      window: GraphWindow,
      researchers: Vector[String],
      workIdsPerHop: Vector[Vector[String]]
  )

  def render(
      input: SemanticParts,
      abstracts: Vector[LicensedAbstract] = Vector.empty,
      allowedLicenses: Set[String] = Set.empty
  ): StorageResult[Vector[SemanticDocument]] =
    if !IdKinds.Run.isValid(input.runId) || input.snapshot.isBlank || input.snapshot.length > 256
    then invalid("invalid semantic export provenance")
    else if abstracts.size > maxAbstractRecords || abstracts.iterator
        .map(a => a.text.length.toLong)
        .sum > MaxAbstractChars
    then invalid(abstractBoundMessage)
    else
      for
        token <- RunId
          .pathToken(input.runId)
          .left
          .map(_ => StorageFailure(FailureKind.Invalid, "semantic-corpus", "invalid Spark run ID"))
        nodeFiles <- completedParts(input.graphNodes)
        edgeFiles <- completedParts(input.graphEdges)
        communityFiles <- completedParts(input.communities)
        pathFiles <- completedParts(input.paths)
        root <- graphRoot(nodeFiles, token)
        _ <- verifyGraphParts(root, token, nodeFiles, DatasetContracts.graphNodes)
        _ <- verifyGraphParts(root, token, edgeFiles, DatasetContracts.graphEdges)
        manifest <- completedManifest(root, token, input)
        communityWindows <- summaryWindows(root, token, "graph-communities", communityFiles)
        pathWindows <- summaryWindows(root, token, "graph-paths", pathFiles)
        nodes <- readParts(nodeFiles, (_, line) => parseNode(line))
        edges <- readParts(edgeFiles, (_, line) => parseEdge(line))
        communities <- readParts(
          communityFiles,
          (file, line) => readCommunity(line, communityWindows(file))
        )
        paths <- readParts(pathFiles, (file, line) => readPath(line, pathWindows(file)))
        nodesById = nodes.map(n => n.nodeId -> n).toMap
        _ <-
          if nodes.nonEmpty && nodesById.size == nodes.size &&
            nodes.forall(n =>
              n.provenance.runId == input.runId &&
                n.provenance.codeVersion == manifest.codeVersion
            ) &&
            edges.forall(e =>
              e.provenance.runId == input.runId &&
                e.provenance.codeVersion == manifest.codeVersion &&
                nodesById.contains(e.fromId) && nodesById.contains(e.toId)
            )
          then Right(())
          else invalid("missing, duplicate, or wrong-run graph records")
        result <- renderGraph(
          input,
          nodesById,
          edges,
          communities,
          paths.flatten,
          abstracts,
          allowedLicenses
        )
      yield result

  /** Split on Unicode code-point boundaries without normalizing or discarding source text. */
  def chunk(text: String, maxBytes: Int = 2048): StorageResult[Vector[String]] =
    if maxBytes < 4 || maxBytes > 4096 || text.isBlank || text.length > maxSourceTextBytes ||
      !UTF_8.newEncoder().canEncode(text) || text.getBytes(UTF_8).length > maxSourceTextBytes
    then invalid("invalid licensed text or chunk bound")
    else
      val result = Vector.newBuilder[String]
      var start = 0
      var offset = 0
      var used = 0
      while offset < text.length do
        val point = text.codePointAt(offset)
        val size = if point <= 0x7f then 1
        else if point <= 0x7ff then 2
        else if point <= 0xffff then 3
        else 4
        if used + size > maxBytes then
          result += text.substring(start, offset)
          start = offset
          used = 0
        used += size
        offset += Character.charCount(point)
      result += text.substring(start)
      Right(result.result())

  private def renderGraph(
      input: SemanticParts,
      nodes: Map[String, GraphNode],
      edges: Vector[GraphEdge],
      communities: Vector[Community],
      paths: Vector[PathSummary],
      abstracts: Vector[LicensedAbstract],
      allowedLicenses: Set[String]
  ): StorageResult[Vector[SemanticDocument]] =
    val ordered = nodes.valuesIterator.toVector.sortBy(_.nodeId)
    val links = edges.groupMap(e => (e.fromId, e.edgeType))(_.toId)
    def targets(from: String, kind: EdgeClass, nodeType: NodeClass): Vector[GraphNode] =
      links
        .getOrElse((from, kind), Vector.empty)
        .distinct
        .sorted
        .iterator
        .map(nodes)
        .filter(_.nodeType == nodeType)
        .take(maxRelated)
        .toVector
    val authored = edges.iterator
      .filter(_.edgeType == EdgeClass.Authored)
      .map(e => (e.fromId, e.toId))
      .toSet
    def named(id: String, kind: NodeClass): Option[GraphNode] =
      nodes.get(id).filter(_.nodeType == kind)
    def source(n: GraphNode): ObjectSource =
      val p = n.provenance
      ObjectSource(p.sourceDataset, p.sourceSnapshot, p.sourceRecordId)
    val profiles = ordered.iterator.filter(_.nodeType == NodeClass.Researcher).map { n =>
      val (works, affiliations) = selectRelated(
        targets(n.nodeId, EdgeClass.Authored, NodeClass.Work),
        targets(n.nodeId, EdgeClass.AffiliatedWith, NodeClass.Institution)
      )
      document(
        VectorIndex.ResearcherProfile,
        n.nodeId,
        label(n),
        s"Representative works: ${labels(works)}. Source-recorded affiliations: ${labels(affiliations)}.",
        source(n),
        works.map(source) ++ affiliations.map(source),
        researcher = Some(n.nodeId),
        institution = affiliations.headOption.map(_.nodeId)
      )
    }
    val paperSummaries = ordered.iterator.filter(_.nodeType == NodeClass.Work).map { n =>
      val (topics, venues) = selectRelated(
        targets(n.nodeId, EdgeClass.HasTopic, NodeClass.Topic),
        targets(n.nodeId, EdgeClass.PublishedIn, NodeClass.Venue)
      )
      val year = n.properties
        .get("publicationYear")
        .flatMap(_.toIntOption)
        .map(y => s" Publication year: $y.")
        .getOrElse("")
      document(
        VectorIndex.PaperAbstract,
        n.nodeId,
        label(n),
        s"Bibliographic metadata only.$year Source-recorded topics: ${labels(topics)}. Venues: ${labels(venues)}.",
        source(n),
        topics.map(source) ++ venues.map(source),
        topic = topics.headOption.map(_.nodeId)
      )
    }
    val topicInstitution = ordered.iterator.collect {
      case n if n.nodeType == NodeClass.Topic =>
        document(
          VectorIndex.TopicInstitutionSummary,
          n.nodeId,
          label(n),
          s"Source-recorded scholarly topic: ${label(n)}.",
          source(n),
          topic = Some(n.nodeId)
        )
      case n if n.nodeType == NodeClass.Institution =>
        document(
          VectorIndex.TopicInstitutionSummary,
          n.nodeId,
          label(n),
          s"Source-recorded institution: ${label(n)}.",
          source(n),
          institution = Some(n.nodeId)
        )
    }
    val missingRepresentative =
      communities.exists(c => named(c.id.stripPrefix("community:"), NodeClass.Researcher).isEmpty)
    val invalidPath = paths.exists(p =>
      p.researchers.exists(named(_, NodeClass.Researcher).isEmpty) ||
        p.researchers.zip(p.researchers.tail).zip(p.workIdsPerHop).exists {
          case ((left, right), ids) =>
            ids.exists(id =>
              named(id, NodeClass.Work).isEmpty ||
                !authored((left, id)) || !authored((right, id))
            )
        }
    )
    if missingRepresentative || invalidPath then
      invalid("summary references missing graph evidence")
    else
      val communityDocuments = communities.iterator.map { c =>
        val representative = nodes(c.id.stripPrefix("community:"))
        val id = logicalKey(c.id, c.window)
        val origin = ObjectSource("graph-communities", input.snapshot, id)
        document(
          VectorIndex.CollaborationCommunity,
          id,
          s"Community of ${label(representative)}",
          "Collaboration community represented by that researcher in the selected analysis window.",
          origin,
          Vector(source(representative)),
          window = Some(c.window),
          community = Some(c.id)
        )
      }
      val pathDocuments = paths.iterator.map { p =>
        val people = p.researchers.map(nodes)
        val peopleByPriority = (Vector(people.head, people.last) ++ people).distinct
        val (selectedPeople, works) = selectRelated(
          peopleByPriority,
          p.workIdsPerHop.flatten.distinct.take(maxRelated).map(nodes)
        )
        val displayedPeople = people.filter(selectedPeople.contains)
        val id = logicalKey(p.researchers.head + "/" + p.researchers.last, p.window)
        val origin = ObjectSource("graph-paths", input.snapshot, id)
        document(
          VectorIndex.CollaborationPath,
          id,
          s"Collaboration of ${label(people.head)} and ${label(people.last)}",
          s"Selected researchers on the recorded route: ${labels(displayedPeople)}. Supporting works: ${labels(works)}.",
          origin,
          displayedPeople.map(source) ++ works.map(source),
          researcher = Some(people.head.nodeId),
          window = Some(p.window)
        )
      }
      val base = (profiles ++ paperSummaries ++ topicInstitution ++ communityDocuments ++
        pathDocuments).take(maxDocuments + 1).toVector
      if base.size > maxDocuments then invalid(documentBoundMessage)
      else
        addAbstracts(base, abstracts, allowedLicenses, nodes).flatMap { result =>
          val ordered = result.sortBy(d => (d.index.indexName, d.documentId))
          if ordered.map(d => (d.index, d.documentId)).distinct.size != ordered.size then
            invalid("duplicate semantic document identity in source exports")
          else if ordered.exists(d =>
              !UTF_8.newEncoder().canEncode(d.text) || d.text.getBytes(UTF_8).length > 8192
            )
          then invalid("rendered context exceeds the embedding input bound")
          else Right(ordered)
        }

  private def addAbstracts(
      base: Vector[SemanticDocument],
      abstracts: Vector[LicensedAbstract],
      allowedLicenses: Set[String],
      nodes: Map[String, GraphNode]
  ): StorageResult[Vector[SemanticDocument]] =
    abstracts.foldLeft[StorageResult[Vector[SemanticDocument]]](Right(base)) { (all, item) =>
      all.flatMap { current =>
        for
          work <- nodes
            .get(item.workId)
            .filter(_.nodeType == NodeClass.Work)
            .toRight(
              StorageFailure(FailureKind.Invalid, "semantic-corpus", "unknown abstract work")
            )
          _ <-
            if allowedLicenses(item.license) && item.license.matches("[A-Za-z0-9.+-]{1,100}")
            then Right(())
            else invalid("abstract license was not approved")
          chunks <- chunk(item.text)
          result <-
            if current.size + chunks.size > maxDocuments then invalid(documentBoundMessage)
            else
              Right(current ++ chunks.zipWithIndex.map { (text, index) =>
                document(
                  VectorIndex.PaperAbstract,
                  s"${item.workId}/abstract/$index",
                  label(work),
                  text,
                  item.source,
                  Vector(
                    ObjectSource(
                      work.provenance.sourceDataset,
                      work.provenance.sourceSnapshot,
                      work.provenance.sourceRecordId
                    )
                  )
                )
              })
        yield result
      }
    }

  private def document(
      index: VectorIndex,
      identity: String,
      title: String,
      excerpt: String,
      source: ObjectSource,
      related: Vector[ObjectSource] = Vector.empty,
      researcher: Option[String] = None,
      window: Option[GraphWindow] = None,
      topic: Option[String] = None,
      institution: Option[String] = None,
      community: Option[String] = None
  ): SemanticDocument =
    val refs =
      (source +: related).distinct.map(p => SemanticReference(p.dataset, p.snapshot, p.recordId))
    val context = SemanticContext(1, index.documentType, title, excerpt, refs)
    SemanticDocument(
      index,
      "doc-v1-" + SemanticText.hash(s"${index.indexName}\u0000$identity"),
      upickle.default.write(context),
      source,
      researcher,
      window,
      topic,
      institution,
      community
    )

  private def logicalKey(value: String, w: GraphWindow): String =
    s"$value/${w.startYear}-${w.endYear}"

  private def label(n: GraphNode): String =
    val limit = math.min(88, n.label.codePointCount(0, n.label.length))
    n.label.substring(0, n.label.offsetByCodePoints(0, limit))

  private def labels(nodes: Vector[GraphNode]): String =
    if nodes.isEmpty then "unavailable" else nodes.map(label).mkString("; ")

  private def selectRelated(
      primary: Vector[GraphNode],
      secondary: Vector[GraphNode]
  ): (Vector[GraphNode], Vector[GraphNode]) =
    val first = primary.take(maxRelated - math.min(secondary.size, maxRelated / 2))
    (first, secondary.take(maxRelated - first.size))

  private def parseNode(line: String): StorageResult[GraphNode] =
    Codec
      .parse[GraphNode](line)
      .left
      .map(_ => StorageFailure(FailureKind.Invalid, "semantic-corpus", "invalid graph node"))

  private def parseEdge(line: String): StorageResult[GraphEdge] =
    Codec
      .parse[GraphEdge](line)
      .left
      .map(_ => StorageFailure(FailureKind.Invalid, "semantic-corpus", "invalid graph edge"))

  private def readCommunity(
      line: String,
      expected: GraphWindow
  ): StorageResult[Community] = parseSummary {
    val raw = ujson.read(line)
    val id = raw("communityId").str
    require(id.startsWith("community:") && IdKinds.Researcher.isValid(id.stripPrefix("community:")))
    require(windowOf(raw) == expected)
    Community(id, expected)
  }

  private def readPath(
      line: String,
      expected: GraphWindow
  ): StorageResult[Option[PathSummary]] = parseSummary {
    val raw = ujson.read(line)
    require(windowOf(raw) == expected)
    if !raw("found").bool then None
    else
      val people = raw("researchers").arr.iterator.map(_.str).toVector
      val works = raw("workIdsPerHop").arr.iterator.map(_.arr.iterator.map(_.str).toVector).toVector
      require(
        people.size >= 2 && people.size <= 65 && people.distinct.size == people.size &&
          people.forall(IdKinds.Researcher.isValid) && people.head == raw("from").str &&
          people.last == raw("to").str && works.size == people.size - 1 &&
          raw("hops").num == works.size && raw("maxHops").num >= works.size &&
          works.forall(ids => ids.nonEmpty && ids.size <= 100 && ids.forall(IdKinds.Work.isValid))
      )
      Some(PathSummary(expected, people, works))
  }

  private def windowOf(raw: ujson.Value): GraphWindow =
    val low = raw("windowStartYear").num
    val high = raw("windowEndYear").num
    require(low.isValidInt && high.isValidInt)
    val result = GraphWindow(low.toInt, high.toInt)
    require(GraphWindow.validate("window", result).isEmpty)
    result

  private def parseSummary[A](body: => A): StorageResult[A] =
    Try(body).toEither.left.map(_ =>
      StorageFailure(FailureKind.Invalid, "semantic-corpus", "invalid Spark summary record")
    )

  private def completedParts(files: Vector[Path]): StorageResult[Vector[Path]] =
    if files.size > maxPartsPerInput then invalid("invalid part count")
    else
      Try(files.map(_.toRealPath())).toEither.left
        .map(_ =>
          StorageFailure(FailureKind.Missing, "semantic-corpus", "cannot resolve JSONL parts")
        )
        .flatMap { paths =>
          if paths.distinct.size != paths.size || paths.exists(file =>
              !Files.isRegularFile(file) ||
                !file.getFileName.toString.matches("part-[^/]+[.]jsonl") ||
                !Files.isRegularFile(file.resolveSibling("_SUCCESS"))
            )
          then invalid("semantic input is not a completed JSONL part")
          else Right(paths)
        }

  private def graphRoot(nodeFiles: Vector[Path], token: String): StorageResult[Path] =
    val c = DatasetContracts.graphNodes
    val suffix = Path.of(c.zone, c.name, s"v${c.schemaVersion}", s"run=$token")
    nodeFiles.headOption.map(_.getParent).filter(_.endsWith(suffix)) match
      case Some(dir) =>
        Right(Iterator.iterate(dir)(_.getParent).drop(suffix.getNameCount).next())
      case _ => invalid("graph nodes are outside the selected Spark run")

  private def verifyGraphParts(
      root: Path,
      token: String,
      files: Vector[Path],
      c: DatasetContract
  ): StorageResult[Unit] =
    val directory = root
      .resolve(c.zone)
      .resolve(c.name)
      .resolve(s"v${c.schemaVersion}")
      .resolve(s"run=$token")
    if files.forall(_.getParent == directory) then Right(())
    else invalid("graph parts are outside the selected Spark run")

  private def completedManifest(
      root: Path,
      token: String,
      input: SemanticParts
  ): StorageResult[RunManifest] =
    val c = DatasetContracts.runManifests
    val directory = root
      .resolve(c.zone)
      .resolve(c.name)
      .resolve(s"v${c.schemaVersion}")
      .resolve(s"run=$token")
    val path = directory.resolve("manifest.json")
    if !Files.isRegularFile(directory.resolve("_SUCCESS")) then
      invalid("selected Spark run is missing its completion marker")
    else
      Try {
        require(
          Files.isRegularFile(path) && path.toRealPath() == path &&
            Files.size(path) <= maxManifestBytes
        )
        Files.readString(path, UTF_8)
      }.toEither.left
        .map(_ =>
          StorageFailure(FailureKind.Invalid, "semantic-corpus", "unreadable Spark manifest")
        )
        .flatMap { raw =>
          Codec
            .parse[RunManifest](raw)
            .left
            .map(_ =>
              StorageFailure(FailureKind.Invalid, "semantic-corpus", "invalid Spark manifest")
            )
            .flatMap { manifest =>
              val snapshots = manifest.inputs
                .filter(i => i.dataset == "hadoop-run-manifest" || i.dataset == "er-run-manifest")
                .map(i => (i.dataset, i.snapshot))
                .toMap
              if manifest.runId == input.runId && manifest.stage == "spark-analytics" &&
                snapshots == Map(
                  "hadoop-run-manifest" -> input.snapshot,
                  "er-run-manifest" -> input.snapshot
                )
              then Right(manifest)
              else invalid("manifest does not match the selected Spark run and source snapshot")
            }
        }

  private def summaryWindows(
      root: Path,
      token: String,
      name: String,
      files: Vector[Path]
  ): StorageResult[Map[Path, GraphWindow]] =
    val runDirectory = root.resolve("curated").resolve(name).resolve("v1").resolve(s"run=$token")
    files.foldLeft[StorageResult[Map[Path, GraphWindow]]](Right(Map.empty)) { (all, file) =>
      all.flatMap { current =>
        val directory = file.getParent
        directory.getFileName.toString match
          case windowPartition(first, last) if directory.getParent == runDirectory =>
            val window = GraphWindow(first.toInt, last.toInt)
            if DatasetContracts.windowToken(window).contains(s"$first-$last") then
              Right(current.updated(file, window))
            else invalid("invalid Spark summary window partition")
          case _ => invalid("summary part is outside the selected Spark run and dataset")
      }
    }

  private def grouped(n: Long): String = String.format(Locale.ROOT, "%,d", Long.box(n))

  private[rag] def byteBoundMessage(bounds: JsonlBounds): String =
    s"JSONL parts exceed the local byte bound of ${grouped(bounds.maxInputBytes)} bytes"

  private[rag] def rowBoundMessage(bounds: JsonlBounds): String =
    s"JSONL row bound of ${grouped(bounds.maxRows.toLong)} rows exceeded"

  private[rag] val lineBoundMessage: String =
    s"JSONL line exceeds ${grouped(maxLineChars.toLong)} characters"

  private[rag] val documentBoundMessage: String =
    s"semantic corpus exceeds ${grouped(MaxDocuments.toLong)} documents"

  private[rag] val abstractBoundMessage: String =
    s"abstract input exceeds the local bound of ${grouped(maxAbstractRecords.toLong)} records " +
      s"or ${grouped(MaxAbstractChars)} characters"

  /** Reads raw lines under explicit bounds, so module tests can exercise the JSONL bounds. */
  private[rag] def readLines(
      files: Vector[Path],
      bounds: JsonlBounds
  ): StorageResult[Vector[String]] =
    readParts(files, (_, line) => Right(line), bounds)

  private def readParts[A](
      files: Vector[Path],
      parse: (Path, String) => StorageResult[A],
      bounds: JsonlBounds = DefaultJsonlBounds
  ): StorageResult[Vector[A]] =
    Try(files.map(Files.size(_))).toEither.left
      .map(_ => StorageFailure(FailureKind.Missing, "semantic-corpus", "cannot read JSONL parts"))
      .flatMap { sizes =>
        if sizes.exists(_ > bounds.maxInputBytes) || sizes.sum > bounds.maxInputBytes then
          invalid(byteBoundMessage(bounds))
        else
          files.sortBy(_.toString).foldLeft[StorageResult[Vector[A]]](Right(Vector.empty)) {
            (previous, file) =>
              previous.flatMap { rows =>
                Using(Files.newBufferedReader(file, UTF_8)) { reader =>
                  val lines = reader.lines().iterator().asScala
                  var state: StorageResult[Vector[A]] = Right(rows)
                  while state.isRight && lines.hasNext do
                    val line = lines.next()
                    state = state.flatMap { result =>
                      if result.size >= bounds.maxRows then invalid(rowBoundMessage(bounds))
                      else if line.length > maxLineChars then invalid(lineBoundMessage)
                      else parse(file, line).map(result :+ _)
                    }
                  state
                }.toEither.left
                  .map(_ =>
                    StorageFailure(
                      FailureKind.Invalid,
                      "semantic-corpus",
                      "unreadable UTF-8 JSONL part"
                    )
                  )
                  .flatten
              }
          }
      }

  private def invalid[A](detail: String): StorageResult[A] =
    Left(StorageFailure(FailureKind.Invalid, "semantic-corpus", detail))

private[rag] object SemanticText:
  def hash(text: String): String = hash(text.getBytes(UTF_8))

  def hash(bytes: Array[Byte]): String =
    HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(bytes))
