package io.scholarchain.storage

import io.scholarchain.core.*
import scala.collection.immutable.SortedMap
import scala.collection.mutable

private object StorageFixtures:
  val runId = "run:v1:" + "1" * 64
  val researcherA = "researcher:sc:v1:" + "a" * 64
  val researcherB = "researcher:sc:v1:" + "b" * 64
  val workId = "work:dblp:conf/example/Smith2023"
  val coedgeId = "coedge:v1:" + "c" * 64
  val source = ObjectSource("dblp", "bounded-2024", workId)

  def success[A](result: StorageResult[A]): A =
    result.fold(error => throw new AssertionError(error.toString), identity)

  def provenance(id: String): Provenance = Provenance("dblp", id, "bounded-2024", runId, "abc", 1)

  private val nodeA =
    GraphNode(researcherA, NodeClass.Researcher, "Alice, \"A\"", SortedMap.empty, provenance("a"))
  private val nodeB =
    GraphNode(researcherB, NodeClass.Researcher, "Bob", SortedMap.empty, provenance("b"))
  private val work =
    GraphNode(
      workId,
      NodeClass.Work,
      "Publication",
      SortedMap("publicationYear" -> "2023"),
      provenance(workId)
    )

  private def authorship(id: String, suffix: String): GraphEdge =
    GraphEdge(
      "gedge:v1:" + suffix * 64,
      id,
      EdgeClass.Authored,
      workId,
      SortedMap.empty,
      provenance = provenance(workId)
    )

  val coauthored = GraphEdge(
    "gedge:v1:" + "c" * 64,
    researcherA,
    EdgeClass.CoauthoredWith,
    researcherB,
    SortedMap(
      "jointPublicationCount" -> "1",
      "firstCollaborationYear" -> "2023",
      "lastCollaborationYear" -> "2023",
      "coauthorEdgeId" -> coedgeId,
      "representativeWorkIds" -> workId
    ),
    Some(2020),
    Some(2024),
    provenance(coedgeId)
  )

  val graph = GraphLoadInput(
    Vector(nodeA, nodeB, work),
    Vector(authorship(researcherA, "a"), authorship(researcherB, "b"), coauthored),
    Vector.empty
  )

  val profile = VectorIndexConfig(VectorIndex.ResearcherProfile, 3)
  val body = Storage.bytes("ScholarChain bounded fixture")
  val textKey = success(ObjectKey.versioned(ObjectZone.SemanticContext, runId, "alice.txt"))
  val metadata = VectorMetadata(
    "alice",
    profile.index.documentType,
    "dblp",
    textKey,
    Storage.sha256(body),
    "fixture-v1",
    runId,
    Some(researcherA),
    Some(GraphWindow(2020, 2024))
  )
  val embedding = Embedding(metadata, Vector(0.1f, 0.2f, 0.3f))

  final class MemoryObjects extends ObjectStore:
    val records = mutable.Map.empty[ObjectKey, (Vector[Byte], ObjectSource, String)]

    def put(
        key: ObjectKey,
        payload: Array[Byte],
        source: ObjectSource,
        contentType: String
    ): StorageResult[WriteOutcome] =
      val value = (payload.toVector, source, contentType)
      records.get(key) match
        case None =>
          records(key) = value
          Right(WriteOutcome.Inserted)
        case Some(existing) if existing == value => Right(WriteOutcome.AlreadyPresent)
        case _ => Left(StorageFailure(FailureKind.Conflict, "fake-put", "conflict"))

    def get(key: ObjectKey, maxBytes: Int): StorageResult[Option[Array[Byte]]] =
      val bytes = records.get(key).map(_._1)
      if bytes.exists(_.size > maxBytes) then Storage.invalid("fake-get", "size exceeded")
      else Right(bytes.map(_.toArray))

  final class MemoryOperational extends OperationalStore:
    val records = mutable.Map.empty[(OperationalTable, TableKey), OperationalRecord]

    def put(table: OperationalTable, record: OperationalRecord): StorageResult[WriteOutcome] =
      val key = (table, record.key)
      records.get(key) match
        case None =>
          records(key) = record
          Right(WriteOutcome.Inserted)
        case Some(existing) if existing == record => Right(WriteOutcome.AlreadyPresent)
        case _ => Left(StorageFailure(FailureKind.Conflict, "fake-operational-put", "conflict"))

    def get(table: OperationalTable, key: TableKey): StorageResult[Option[OperationalRecord]] =
      Right(records.get((table, key)))

  final class MemoryGraph extends GraphIngestion:
    private val jobs = mutable.Map.empty[String, GraphLoadJob]

    def start(staged: StagedGraph): StorageResult[GraphLoadJob] =
      val prefix = staged.manifest.sourcePrefix
      Right(jobs.getOrElseUpdate(prefix, GraphLoadJob(s"fixture-${jobs.size + 1}")))

    def status(job: GraphLoadJob): StorageResult[GraphLoadStatus] =
      if jobs.valuesIterator.contains(job) then Right(GraphLoadStatus("LOAD_COMPLETED", Some(0)))
      else Left(StorageFailure(FailureKind.Missing, "fake-status", "unknown job"))

  final class MemoryVectors(var transientFailures: Int = 0) extends VectorIngestion:
    val bucketName = "local-vectors-fixture"
    val batches = mutable.ArrayBuffer.empty[Int]
    val records = mutable.Map.empty[String, Embedding]

    def createBucket(): StorageResult[WriteOutcome] = Right(WriteOutcome.Inserted)
    def createIndex(config: VectorIndexConfig): StorageResult[WriteOutcome] =
      require(config.dimension > 0)
      Right(WriteOutcome.Inserted)
    def put(index: VectorIndex, vectors: Vector[Embedding]): StorageResult[Unit] =
      require(vectors.forall(_.metadata.documentType == index.documentType))
      batches += vectors.size
      if transientFailures > 0 then
        transientFailures -= 1
        Left(StorageFailure(FailureKind.Transient, "fake-vector-put", "retryable"))
      else
        vectors.foreach(v => records(v.key) = v)
        Right(())
