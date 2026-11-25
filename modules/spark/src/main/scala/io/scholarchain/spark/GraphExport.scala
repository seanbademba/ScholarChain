package io.scholarchain.spark

import java.nio.file.Path

import scala.collection.immutable.SortedMap
import scala.reflect.ClassTag

import org.apache.spark.SparkContext
import org.apache.spark.rdd.RDD
import org.apache.spark.storage.StorageLevel

import io.scholarchain.core.*

/** Source-backed additions to the run-level graph. No graph data is collected to the driver. */
private[spark] object GraphExport:
  private val C = DatasetContracts

  final case class Inputs(
      works: Vector[Path],
      venues: Vector[Path],
      institutions: Vector[Path],
      topics: Vector[Path]
  )

  final case class Output(nodes: RDD[GraphNode], edges: RDD[GraphEdge], cached: Seq[RDD[?]]):
    def release(): Unit = cached.foreach(_.unpersist())

  def inputs(in: InputRuns): Either[String, Inputs] =
    def files(c: DatasetContract): Either[String, Vector[Path]] =
      SparkIo.inputFiles(in.hadoopRoot, c, in.hadoopToken, allowMissing = true).map(_._1)
    for
      works <- files(C.normalizedWorks)
      venues <- files(C.venues)
      institutions <- files(C.institutions)
      topics <- files(C.topics)
    yield Inputs(works, venues, institutions, topics)

  private final case class ExportContext(runId: String, codeVersion: String, policy: String):
    def provenance(
        upstream: Provenance,
        dataset: String,
        id: String,
        family: SchemaFamily
    ): Provenance =
      Provenance(dataset, id, upstream.sourceSnapshot, runId, codeVersion, family.current)

    def node(
        id: String,
        kind: NodeClass,
        label: String,
        fields: SortedMap[String, String],
        dataset: String,
        upstream: Provenance
    ): GraphNode =
      GraphNode(
        id,
        kind,
        label,
        fields.updated("upstreamRunId", upstream.runId),
        provenance(upstream, dataset, id, SchemaVersions.GraphNode)
      )

    def edge(
        kind: EdgeClass,
        from: String,
        to: String,
        evidence: String,
        dataset: String,
        upstream: Provenance,
        fields: SortedMap[String, String] = SortedMap.empty
    ): GraphEdge =
      GraphEdge
        .create(
          kind,
          from,
          to,
          fields.updated("upstreamRunId", upstream.runId),
          None,
          policy,
          Seq(evidence),
          provenance(upstream, dataset, evidence, SchemaVersions.GraphEdge)
        )
        .fold(es => throw new IllegalStateException(es.mkString("; ")), identity)

  private def records[A: ClassTag](
      sc: SparkContext,
      files: Vector[Path],
      parse: String => Validated[A]
  ): RDD[A] =
    SparkIo.readRecords(
      sc,
      files,
      line => parse(line).fold(es => throw new IllegalStateException(es.mkString("; ")), identity)
    )

  private def canonical[A: ClassTag](records: RDD[A])(
      id: A => String,
      order: A => String
  ): RDD[(String, A)] =
    records.keyBy(id).reduceByKey((a, b) => if PairOrder.lt(order(b), order(a)) then b else a)

  def build(
      sc: SparkContext,
      files: Inputs,
      teams: RDD[PublicationTeam],
      authorships: RDD[AuthorshipRecord],
      researchers: RDD[CanonicalResearcher],
      analyticsResearchers: RDD[String],
      snapshot: String,
      manifest: RunManifest,
      policy: String
  ): Output =
    val ctx = ExportContext(manifest.runId, manifest.codeVersion, policy)
    val fallbackResearcherOrigin =
      Provenance(C.canonicalResearchers.name, "", snapshot, manifest.runId, manifest.codeVersion, 1)
    val people = canonical(researchers)(_.researcherId, r => Codec.write(r))
      .persist(StorageLevel.MEMORY_AND_DISK)
    val researcherNodes = analyticsResearchers
      .union(people.keys)
      .distinct()
      .map((_, ()))
      .leftOuterJoin(people)
      .map { case (id, (_, person)) =>
        val label = person.fold(id)(_.displayName)
        ctx.node(
          id,
          NodeClass.Researcher,
          label,
          SortedMap("displayName" -> label),
          C.canonicalResearchers.name,
          person.fold(fallbackResearcherOrigin)(_.provenance)
        )
      }

    val workRecords =
      canonical(records(sc, files.works, Codec.parse[WorkRecord](_)))(_.workId, w => Codec.write(w))
        .persist(StorageLevel.MEMORY_AND_DISK)
    val teamRecords = canonical(teams)(_.workId, t => Codec.write(t))
    val workNodes = workRecords
      .fullOuterJoin(teamRecords)
      .map { case (id, (work, team)) =>
        // Legacy runs have teams but no normalized-works partition. Preserve the recorded work ID
        // and year; the work ID serves as the label when there is no source title.
        val year = work.flatMap(_.year).orElse(team.flatMap(_.year))
        val origin = work.map(_.provenance).getOrElse(team.get.provenance)
        val fields = SortedMap("sourcePartition" -> origin.sourceDataset) ++
          year.map(y => "publicationYear" -> y.toString) ++ work
            .map(w => "sourceKey" -> w.sourceRecordId)
        val dataset = if work.isDefined then C.normalizedWorks else C.publicationTeams
        ctx.node(id, NodeClass.Work, work.fold(id)(_.title), fields, dataset.name, origin)
      }
      .persist(StorageLevel.MEMORY_AND_DISK)

    val venues =
      canonical(records(sc, files.venues, Codec.parse[Venue](_)))(_.venueId, v => Codec.write(v))
    val institutions =
      canonical(records(sc, files.institutions, Codec.parse[Institution](_)))(
        _.institutionId,
        i => Codec.write(i)
      )
    val topics =
      canonical(records(sc, files.topics, Codec.parse[Topic](_)))(_.topicId, t => Codec.write(t))
    val venueNodes = venues.values.map(v =>
      ctx.node(v.venueId, NodeClass.Venue, v.name, SortedMap.empty, C.venues.name, v.provenance)
    )
    val institutionNodes = institutions.values.map(i =>
      ctx.node(
        i.institutionId,
        NodeClass.Institution,
        i.name,
        SortedMap.empty,
        C.institutions.name,
        i.provenance
      )
    )
    val topicNodes = topics.values.map(t =>
      ctx.node(t.topicId, NodeClass.Topic, t.name, SortedMap.empty, C.topics.name, t.provenance)
    )

    val mentions =
      canonical(workRecords.values.flatMap(_.authors))(_.mentionId, m => Codec.write(m))
        .persist(StorageLevel.MEMORY_AND_DISK)
    val mentionNodes = mentions.values.map(m =>
      ctx
        .node(
          m.mentionId,
          NodeClass.AuthorMention,
          m.rawName,
          SortedMap("position" -> m.position.toString),
          C.normalizedWorks.name,
          m.provenance
        )
        .copy(provenance =
          ctx.provenance(m.provenance, C.normalizedWorks.name, m.workId, SchemaVersions.GraphNode)
        )
    )

    val recordedAuthorships = authorships
      .keyBy(_.workId)
      .join(workNodes.keyBy(_.nodeId))
      .values
      .map(_._1)
      .persist(StorageLevel.MEMORY_AND_DISK)
    val authored = recordedAuthorships.map(a =>
      ctx.edge(
        EdgeClass.Authored,
        a.researcherId,
        a.workId,
        a.mentionId,
        C.authorships.name,
        a.provenance,
        SortedMap(
          "position" -> a.position.toString,
          "matchConfidence" -> a.matchConfidence.toString
        )
      )
    )
    val resolved = recordedAuthorships.keyBy(_.mentionId).join(mentions).values.map { (a, _) =>
      ctx.edge(
        EdgeClass.ResolvesTo,
        a.mentionId,
        a.researcherId,
        a.mentionId,
        C.authorships.name,
        a.provenance,
        SortedMap("matchConfidence" -> a.matchConfidence.toString)
      )
    }
    val publishedIn = workRecords.values
      .flatMap(w => w.venueId.map(_ -> w))
      .join(venues)
      .map { case (venueId, (w, _)) =>
        ctx.edge(
          EdgeClass.PublishedIn,
          w.workId,
          venueId,
          w.workId,
          C.normalizedWorks.name,
          w.provenance
        )
      }
    val hasTopic = workRecords.values
      .flatMap(w => w.topicIds.distinct.map(_ -> w))
      .join(topics)
      .map { case (topicId, (w, _)) =>
        ctx.edge(
          EdgeClass.HasTopic,
          w.workId,
          topicId,
          w.workId,
          C.normalizedWorks.name,
          w.provenance
        )
      }
    val affiliatedWith = people.values
      .flatMap(r => r.institutionIds.distinct.map(_ -> r))
      .join(institutions)
      .map { case (institutionId, (r, _)) =>
        ctx.edge(
          EdgeClass.AffiliatedWith,
          r.researcherId,
          institutionId,
          r.researcherId,
          C.canonicalResearchers.name,
          r.provenance
        )
      }
    val supportedBy = mentions.values.map(m =>
      ctx.edge(
        EdgeClass.SupportedBy,
        m.workId,
        m.mentionId,
        m.workId,
        C.normalizedWorks.name,
        m.provenance,
        SortedMap("evidenceKind" -> "author-position")
      )
    )

    val workSources = workNodes.map { work =>
      val p = work.provenance
      val id = "snapshot:hadoop:" + Hashing.idHash(
        "graph/dataset-snapshot/v1",
        Seq(
          p.sourceDataset,
          work.properties("sourcePartition"),
          p.sourceSnapshot,
          work.properties("upstreamRunId")
        )
      )
      (id, work)
    }
    val snapshotNodes = canonical(workSources)(_._1, _._2.nodeId).values.map { (id, work) =>
      val p = work.provenance
      val upstreamRun = work.properties("upstreamRunId")
      val source = work.properties("sourcePartition")
      ctx
        .node(
          id,
          NodeClass.DatasetSnapshot,
          s"${p.sourceDataset}/$source @ ${p.sourceSnapshot}",
          SortedMap("datasetName" -> p.sourceDataset, "sourcePartition" -> source),
          p.sourceDataset,
          p.copy(runId = upstreamRun)
        )
        .copy(provenance = p.copy(sourceRecordId = upstreamRun))
    }
    val derivedFrom = workSources.map { (id, work) =>
      val p = work.provenance
      ctx.edge(
        EdgeClass.DerivedFrom,
        work.nodeId,
        id,
        work.nodeId,
        p.sourceDataset,
        p.copy(runId = work.properties("upstreamRunId"))
      )
    }

    val nodes = sc.union(
      Seq(
        researcherNodes,
        workNodes,
        venueNodes,
        institutionNodes,
        topicNodes,
        mentionNodes,
        snapshotNodes
      )
    )
    val edges = canonical(
      sc.union(
        Seq(authored, resolved, publishedIn, hasTopic, affiliatedWith, supportedBy, derivedFrom)
      )
    )(_.edgeId, e => Codec.write(e)).values
    Output(nodes, edges, Seq(people, workRecords, workNodes, mentions, recordedAuthorships))
