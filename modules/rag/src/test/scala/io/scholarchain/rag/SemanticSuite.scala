package io.scholarchain.rag

import io.scholarchain.core.*
import io.scholarchain.storage.*

import java.lang.reflect.{InvocationHandler, Method, Proxy}
import java.nio.charset.StandardCharsets.UTF_8
import java.nio.file.{Files, Path}
import scala.collection.immutable.SortedMap
import scala.collection.mutable
import scala.jdk.CollectionConverters.*
import scala.util.Using
import software.amazon.awssdk.core.SdkBytes
import software.amazon.awssdk.services.bedrockruntime.BedrockRuntimeClient
import software.amazon.awssdk.services.bedrockruntime.model.{
  InvokeModelRequest,
  InvokeModelResponse,
  ThrottlingException
}

final class SemanticSuite extends munit.FunSuite:
  import SemanticFixtures.*

  test("render source-backed templates in stable order and keep pipe IDs in typed paths") {
    withParts { parts =>
      val first = success(SemanticCorpus.render(parts))
      assertEquals(
        first,
        success(SemanticCorpus.render(parts.copy(graphNodes = parts.graphNodes.reverse)))
      )
      assertEquals(first.map(_.index).toSet, VectorIndex.values.toSet)
      val paper = first.find(_.index == VectorIndex.PaperAbstract).get
      assert(paper.text.contains("Bibliographic metadata only"))
      val path = first.find(_.index == VectorIndex.CollaborationPath).get
      assert(path.text.contains(workId))
      assert(path.text.contains("Scala Distributed Systems"))
      assert(!path.text.contains("hops"))
      assert(!first.exists(_.text.contains("crossCommunityEdges")))
      assertEquals(first.map(_.documentId).distinct.size, first.size)
    }
  }

  test("reject ambiguous legacy pipe evidence and unsupported path claims") {
    withParts { parts =>
      val file = parts.paths.head
      val path = ujson.read(Files.readString(file))
      path("workIdsPerHop") = ujson.Arr(ujson.Arr("work:dblp:scala", "appendix"))
      val _ = Files.writeString(file, ujson.write(path))
      assertEquals(
        SemanticCorpus.render(parts).swap.toOption.map(_.kind),
        Some(FailureKind.Invalid)
      )
    }
  }

  test("reject finished summary files from a different run or a mismatched row window") {
    withParts { parts =>
      val community = parts.communities.head
      val window = community.getParent
      val staleWindow = window.getParent
        .resolveSibling(s"run=v1-${"f" * 64}")
        .resolve(window.getFileName)
      val _ = Files.createDirectories(staleWindow)
      val _ = Files.createFile(staleWindow.resolve("_SUCCESS"))
      val stale = Files.copy(community, staleWindow.resolve(community.getFileName))
      val otherRun = parts.copy(communities = Vector(stale))
      assertEquals(
        SemanticCorpus.render(otherRun).swap.toOption.map(_.kind),
        Some(FailureKind.Invalid)
      )

      val path = parts.paths.head
      val wrongWindow = ujson.read(Files.readString(path))
      wrongWindow("windowStartYear") = ujson.Num(2019)
      wrongWindow("found") = ujson.Bool(false)
      val _ = Files.writeString(path, ujson.write(wrongWindow))
      assertEquals(
        SemanticCorpus.render(parts).swap.toOption.map(_.kind),
        Some(FailureKind.Invalid)
      )
    }
  }

  test("render each named related record with a direct reference under the shared limit") {
    withParts(
      parts => {
        val docs = success(SemanticCorpus.render(parts))
        val checks = Vector(
          docs
            .find(d =>
              d.index == VectorIndex.ResearcherProfile && d.researcherId.contains(researcherA)
            )
            .get -> Set("Work", "Institution"),
          docs
            .find(d => d.index == VectorIndex.PaperAbstract && d.source.recordId == workId)
            .get -> Set("Topic", "Venue"),
          docs.find(_.index == VectorIndex.CollaborationPath).get -> Set("Work")
        )
        checks.foreach { (doc, expected) =>
          val context = upickle.default.read[SemanticContext](doc.text)
          assertEquals(context.references.size, 9)
          val names = """Sourced(Work|Institution|Topic|Venue)([0-9]+)""".r
            .findAllMatchIn(context.excerpt)
            .toVector
          assertEquals(names.map(_.group(1)).toSet, expected)
          names.foreach { name =>
            val id = relatedId(name.group(1), name.group(2).toInt)
            assert(context.references.exists(_.recordId == id), s"missing source reference for $id")
          }
        }
      },
      extraRelated = true
    )
  }

  test("chunk approved Unicode text losslessly within a UTF-8 byte limit") {
    val text = "a😀é漢b"
    val chunks = success(SemanticCorpus.chunk(text, 5))
    assertEquals(chunks.mkString, text)
    assert(chunks.forall(_.getBytes(UTF_8).length <= 5))
    assert(SemanticCorpus.chunk("\uD800").isLeft)
    withParts { parts =>
      val licensed = LicensedAbstract(
        workId,
        "Permitted text with Unicode 😀",
        "CC-BY-4.0",
        ObjectSource("fixture-abstracts", snapshot, "abstract-1")
      )
      assert(SemanticCorpus.render(parts, Vector(licensed)).isLeft)
      val rendered = success(SemanticCorpus.render(parts, Vector(licensed), Set("CC-BY-4.0")))
      assert(rendered.exists(d => d.source == licensed.source && d.text.contains("Permitted text")))
    }
  }

  test("accept exactly 15,000 rendered graph documents and refuse 15,001") {
    val base = withParts(parts => success(SemanticCorpus.render(parts)).size)
    withParts(
      parts => assertEquals(success(SemanticCorpus.render(parts)).size, 15000),
      extraTopics = 15000 - base
    )
    withParts(
      parts =>
        assertEquals(
          SemanticCorpus.render(parts).swap.toOption.map(_.detail),
          Some("semantic corpus exceeds 15,000 documents")
        ),
      extraTopics = 15001 - base
    )
  }

  test("count licensed abstract chunks against the 15,000 document bound") {
    val base = withParts(parts => success(SemanticCorpus.render(parts)).size)
    def licensed(text: String) =
      LicensedAbstract(workId, text, "CC-BY-4.0", ObjectSource("fixture-abstracts", snapshot, "a"))
    withParts(
      { parts =>
        val oneChunk = Vector(licensed("Permitted text"))
        val twoChunks = Vector(licensed("a" * 2049))
        assertEquals(success(SemanticCorpus.chunk("a" * 2049)).size, 2)
        assertEquals(
          success(SemanticCorpus.render(parts, oneChunk, Set("CC-BY-4.0"))).size,
          15000
        )
        assertEquals(
          SemanticCorpus.render(parts, twoChunks, Set("CC-BY-4.0")).swap.toOption.map(_.detail),
          Some("semantic corpus exceeds 15,000 documents")
        )
      },
      extraTopics = 15000 - base - 1
    )
  }

  test("JSONL bounds are 128 MiB and 250,000 rows, and messages derive from the constants") {
    assertEquals(SemanticCorpus.MaxInputBytes, 134217728L)
    assertEquals(SemanticCorpus.MaxRows, 250000)
    assertEquals(SemanticCorpus.MaxDocuments, 15000)
    assertEquals(SemanticCorpus.MaxAbstractChars, 32L * 1024 * 1024)
    assertEquals(
      SemanticCorpus.byteBoundMessage(SemanticCorpus.DefaultJsonlBounds),
      "JSONL parts exceed the local byte bound of 134,217,728 bytes"
    )
    assertEquals(
      SemanticCorpus.rowBoundMessage(SemanticCorpus.DefaultJsonlBounds),
      "JSONL row bound of 250,000 rows exceeded"
    )
    assertEquals(SemanticCorpus.documentBoundMessage, "semantic corpus exceeds 15,000 documents")
    assertEquals(
      SemanticCorpus.byteBoundMessage(JsonlBounds(7L, 1)),
      "JSONL parts exceed the local byte bound of 7 bytes"
    )
  }

  test("JSONL byte bound accepts exactly the limit and refuses limit+1, per part and in total") {
    withTempLines { write =>
      val a = write("a.jsonl", "aaa\nbb\n") // 7 bytes
      val b = write("b.jsonl", "c\n") // 2 bytes
      val exact = JsonlBounds(7L, 10)
      assertEquals(SemanticCorpus.readLines(Vector(a), exact), Right(Vector("aaa", "bb")))
      val tooSmall = JsonlBounds(6L, 10)
      assertEquals(
        SemanticCorpus.readLines(Vector(a), tooSmall).swap.toOption.map(_.detail),
        Some(SemanticCorpus.byteBoundMessage(tooSmall))
      )
      assertEquals(
        SemanticCorpus.readLines(Vector(a, b), JsonlBounds(9L, 10)).map(_.size),
        Right(3)
      )
      val total = JsonlBounds(8L, 10)
      assertEquals(
        SemanticCorpus.readLines(Vector(a, b), total).swap.toOption.map(_.detail),
        Some(SemanticCorpus.byteBoundMessage(total))
      )
    }
  }

  test("JSONL row bound accepts exactly the limit and refuses limit+1 across parts") {
    withTempLines { write =>
      val a = write("a.jsonl", "1\n2\n")
      val b = write("b.jsonl", "3\n")
      val exact = JsonlBounds(1024L, 3)
      assertEquals(SemanticCorpus.readLines(Vector(a, b), exact), Right(Vector("1", "2", "3")))
      val one = JsonlBounds(1024L, 2)
      assertEquals(
        SemanticCorpus.readLines(Vector(a, b), one).swap.toOption.map(_.detail),
        Some(SemanticCorpus.rowBoundMessage(one))
      )
    }
  }

  test("Titan adapter sends configured request, reports tokens, and rejects malformed responses") {
    val config = TitanEmbeddingConfig("example.titan-embed-v2:fixture", "reviewed-revision", 256)
    val goodBody = ujson.Obj(
      "embedding" -> ujson.Arr.from(Vector.fill(256)(0.25)),
      "inputTextTokenCount" -> 3
    )
    val seen = mutable.ArrayBuffer.empty[InvokeModelRequest]
    val client = stub { request =>
      seen += request
      InvokeModelResponse.builder().body(SdkBytes.fromUtf8String(ujson.write(goodBody))).build()
    }
    val embedder = new TitanV2Embedder(client, config)
    val result = success(embedder.embedMeasured(Vector("one", "two")))
    assertEquals(result.reportedInputTokens, Some(6L))
    assertEquals(result.values.map(_.size), Vector(256, 256))
    assertEquals(seen.toVector.map(_.modelId()), Vector.fill(2)(config.modelId))
    assertEquals(
      seen.toVector.map(r => ujson.read(r.body().asUtf8String())("inputText").str),
      Vector("one", "two")
    )
    assertNotEquals(config.model, config.copy(revision = "new").model)
    assert(embedder.embed(Vector("a" * 8193)).isLeft)
    assertEquals(seen.size, 2)
    val malformed = new TitanV2Embedder(
      stub(_ => InvokeModelResponse.builder().body(SdkBytes.fromUtf8String("{}")).build()),
      config
    )
    assertEquals(malformed.embed(Vector("a")).swap.toOption.map(_.kind), Some(FailureKind.Rejected))
    val throttled = new TitanV2Embedder(
      stub(_ => throw ThrottlingException.builder().statusCode(429).build()),
      config
    )
    assertEquals(
      throttled.embed(Vector("a")).swap.toOption.map(_.kind),
      Some(FailureKind.Transient)
    )
  }

  private def stub(f: InvokeModelRequest => InvokeModelResponse): BedrockRuntimeClient =
    val handler = new InvocationHandler:
      def invoke(proxy: AnyRef, method: Method, args: Array[AnyRef]): AnyRef =
        require(method.getName == "invokeModel")
        f(args.head.asInstanceOf[InvokeModelRequest])
    Proxy
      .newProxyInstance(
        classOf[BedrockRuntimeClient].getClassLoader,
        Array[Class[?]](classOf[BedrockRuntimeClient]),
        handler
      )
      .asInstanceOf[BedrockRuntimeClient]

final class SemanticBoundedIntegrationSuite extends munit.FunSuite:
  import SemanticFixtures.*

  test(
    "local fixture batch and nearest-neighbor retrieval fetch the original S3-compatible pointer"
  ) {
    withParts { parts =>
      val docs = success(SemanticCorpus.render(parts))
      val objects = new FixtureObjects
      val vectors = new FixtureVectors
      val queue =
        new EmbeddingBatchQueue(objects, vectors, new OperationalLoader(new FixtureOperational))
      val embedder = new FixtureEmbedder
      val stage = success(queue.stageWithReport(parts.runId, embedder.model, docs))
      val first = success(queue.run(stage.manifestKey, embedder))
      assertEquals(first.uploaded, docs.size)
      assertEquals(first.uploadedByIndex.keySet, VectorIndex.values.toSet)
      assertEquals(success(queue.run(stage.manifestKey, embedder)).skipped, docs.size)

      val valid = vectors.records.valuesIterator
        .find(e =>
          e.metadata.researcherId.contains(researcherA) &&
            e.metadata.documentType == VectorIndex.ResearcherProfile.documentType
        )
        .get
      val otherModel = valid.copy(metadata = valid.metadata.copy(modelVersion = "fixture-other"))
      vectors.records.update((VectorIndex.ResearcherProfile, otherModel.key), otherModel)

      val service = new SemanticRetrieval(vectors, objects, embedder)
      val hits = success(service.search(VectorIndex.ResearcherProfile, "scala", 2))
      assertEquals(hits.head.context.title, "Ada Scala")
      assertEquals(hits.head.metadata.researcherId, Some(researcherA))
      assert(hits.forall(_.metadata.modelVersion == embedder.model.version))
      assertEquals(hits.size, 2)
      assertEquals(hits.head.metadata.textKey, valid.metadata.textKey)

      objects.records.update(valid.metadata.textKey, "tampered".getBytes(UTF_8))
      assertEquals(
        service.search(VectorIndex.ResearcherProfile, "scala", 1).swap.toOption.map(_.kind),
        Some(FailureKind.Invalid)
      )
    }
  }

private object SemanticFixtures:
  val snapshot = "fixture-snapshot"
  private val manifest = RunManifest
    .create(
      "spark-analytics",
      "a" * 40,
      "b" * 64,
      "fixture",
      Vector(
        InputSnapshot("hadoop-run-manifest", snapshot, "c" * 64),
        InputSnapshot("er-run-manifest", snapshot, "d" * 64)
      ),
      "2026-11-24T00:00:00Z"
    )
    .toOption
    .get
  val run = manifest.runId
  val researcherA = "researcher:sc:v1:" + "a" * 64
  val researcherB = "researcher:sc:v1:" + "b" * 64
  val workId = "work:dblp:scala|appendix"

  def success[A](value: StorageResult[A]): A =
    value.fold(error => throw new AssertionError(s"fixture failed: $error"), identity)

  def relatedId(kind: String, i: Int): String = kind match
    case "Work" => s"work:dblp:sourced-$i"
    case "Institution" => s"inst:fixture:sourced-$i"
    case "Topic" => s"topic:fixture:sourced-$i"
    case "Venue" => s"venue:fixture:sourced-$i"
    case _ => throw new IllegalArgumentException("unknown fixture kind")

  def withParts[A](
      f: SemanticParts => A,
      extraRelated: Boolean = false,
      extraTopics: Int = 0
  ): A =
    val dir = Files.createTempDirectory("scholarchain-rag-fixture-")
    val token = RunId.pathToken(run).toOption.get
    def completedDirectory(relative: String): Path =
      val directory = Files.createDirectories(dir.resolve(relative))
      val marker = directory.resolve("_SUCCESS")
      if !Files.exists(marker) then
        val _ = Files.createFile(marker)
      directory
    def part(relative: String, number: String, records: Vector[String]): Path =
      val directory = completedDirectory(relative)
      Files.writeString(directory.resolve(s"part-$number.jsonl"), records.mkString("\n") + "\n")
    def origin(id: String, schema: Int): Provenance =
      Provenance("fixture-dblp", id, snapshot, run, "a" * 40, schema)
    def node(id: String, kind: NodeClass, title: String): GraphNode =
      GraphNode(id, kind, title, SortedMap.empty, origin(id, SchemaVersions.GraphNode.current))
    def edge(n: Int, from: String, kind: EdgeClass, to: String): GraphEdge =
      val id = f"gedge:v1:$n%064x"
      GraphEdge(
        id,
        from,
        kind,
        to,
        SortedMap.empty,
        None,
        None,
        origin(id, SchemaVersions.GraphEdge.current)
      )
    val topic = "topic:fixture:distributed"
    val institution = "inst:fixture:university"
    val graphNodes = s"curated/graph-nodes/v1/run=$token"
    val graphEdges = s"curated/graph-edges/v1/run=$token"
    val sources = if extraRelated then (1 to 8).toVector else Vector.empty
    val extraNodes = sources.flatMap(i =>
      Vector(
        "Work" -> NodeClass.Work,
        "Institution" -> NodeClass.Institution,
        "Topic" -> NodeClass.Topic,
        "Venue" -> NodeClass.Venue
      ).map { (kind, nodeClass) =>
        node(relatedId(kind, i), nodeClass, s"Sourced$kind$i")
      }
    )
    val extraEdges = sources.flatMap { i =>
      val id = 10 * i
      val paper = relatedId("Work", i)
      Vector(
        edge(id, researcherA, EdgeClass.Authored, paper),
        edge(id + 1, researcherB, EdgeClass.Authored, paper),
        edge(id + 2, researcherA, EdgeClass.AffiliatedWith, relatedId("Institution", i)),
        edge(id + 3, workId, EdgeClass.HasTopic, relatedId("Topic", i)),
        edge(id + 4, workId, EdgeClass.PublishedIn, relatedId("Venue", i))
      )
    }
    try
      val manifestDir = completedDirectory(s"manifests/run-manifests/v1/run=$token")
      val _ = Files.writeString(manifestDir.resolve("manifest.json"), Codec.write(manifest))
      val first = part(
        graphNodes,
        "00000",
        Vector(
          node(researcherA, NodeClass.Researcher, "Ada Scala"),
          node(workId, NodeClass.Work, "Scala Distributed Systems"),
          node(topic, NodeClass.Topic, "Distributed Systems")
        ).map(Codec.write(_))
      )
      val second = part(
        graphNodes,
        "00001",
        (Vector(
          node(researcherB, NodeClass.Researcher, "Bo Graph"),
          node(institution, NodeClass.Institution, "Fixture University")
        ) ++ extraNodes ++ (1 to extraTopics).map(i =>
          node(f"topic:fixture:bulk-$i%05d", NodeClass.Topic, s"Bulk topic $i")
        )).map(Codec.write(_))
      )
      val edges = part(
        graphEdges,
        "00000",
        (Vector(
          edge(1, researcherA, EdgeClass.Authored, workId),
          edge(2, researcherB, EdgeClass.Authored, workId),
          edge(3, researcherA, EdgeClass.AffiliatedWith, institution),
          edge(4, workId, EdgeClass.HasTopic, topic)
        ) ++ extraEdges).map(Codec.write(_))
      )
      val communities = part(
        s"curated/graph-communities/v1/run=$token/window=2020-2024",
        "00000",
        Vector(
          ujson.write(
            ujson.Obj(
              "communityId" -> ("community:" + researcherA),
              "windowStartYear" -> 2020,
              "windowEndYear" -> 2024,
              "size" -> 2,
              "crossCommunityEdges" -> 17
            )
          )
        )
      )
      val paths = part(
        s"curated/graph-paths/v1/run=$token/window=2020-2024",
        "00000",
        Vector(
          ujson.write(
            ujson.Obj(
              "windowStartYear" -> 2020,
              "windowEndYear" -> 2024,
              "from" -> researcherA,
              "to" -> researcherB,
              "maxHops" -> 3,
              "found" -> true,
              "hops" -> 1,
              "researchers" -> ujson.Arr(researcherA, researcherB),
              "workIdsPerHop" -> ujson.Arr(
                ujson.Arr.from(
                  workId +:
                    sources.map(i => relatedId("Work", i))
                )
              )
            )
          )
        )
      )
      f(
        SemanticParts(
          run,
          snapshot,
          Vector(first, second),
          Vector(edges),
          Vector(communities),
          Vector(paths)
        )
      )
    finally
      Using.resource(Files.walk(dir)) { paths =>
        paths.iterator().asScala.toVector.sortBy(-_.getNameCount).foreach { path =>
          val _ = Files.deleteIfExists(path)
        }
      }

  /** Small synthetic JSONL parts for bound tests; `write` returns the created file. */
  def withTempLines[A](f: ((String, String) => Path) => A): A =
    val dir = Files.createTempDirectory("scholarchain-rag-bounds-")
    try f((name, content) => Files.writeString(dir.resolve(name), content, UTF_8))
    finally
      Using.resource(Files.walk(dir)) { paths =>
        paths.iterator().asScala.toVector.sortBy(-_.getNameCount).foreach { path =>
          val _ = Files.deleteIfExists(path)
        }
      }

  /** Deliberate deterministic test vectors. The keyword rule is not a real embedding provider. */
  class FixtureEmbedder extends BatchEmbedder:
    val model = EmbeddingModelSpec("fixture-neighbors-v1", 2)
    def embed(texts: Vector[String]): StorageResult[Vector[Vector[Float]]] = Right(texts.map { t =>
      if t == "scala" || t.contains("Ada Scala") then Vector(1f, 0f)
      else Vector(0f, 1f)
    })

  class FixtureObjects extends ObjectStore:
    val records = mutable.Map.empty[ObjectKey, Array[Byte]]
    def put(
        key: ObjectKey,
        payload: Array[Byte],
        source: ObjectSource,
        contentType: String
    ): StorageResult[WriteOutcome] = records.get(key) match
      case Some(bytes) if bytes.sameElements(payload) => Right(WriteOutcome.AlreadyPresent)
      case Some(_) => Left(StorageFailure(FailureKind.Conflict, "fixture-put", "bytes changed"))
      case None =>
        records.update(key, payload.clone())
        Right(WriteOutcome.Inserted)
    def get(key: ObjectKey, maxBytes: Int): StorageResult[Option[Array[Byte]]] =
      Right(records.get(key).filter(_.length <= maxBytes).map(_.clone()))

  class FixtureOperational extends OperationalStore:
    private val records = mutable.Map.empty[(OperationalTable, TableKey), OperationalRecord]
    def put(table: OperationalTable, record: OperationalRecord): StorageResult[WriteOutcome] =
      val key = (table, record.key)
      records.get(key) match
        case Some(existing) if existing == record => Right(WriteOutcome.AlreadyPresent)
        case Some(_) =>
          Left(StorageFailure(FailureKind.Conflict, "fixture-ledger", "record changed"))
        case None =>
          records.update(key, record)
          Right(WriteOutcome.Inserted)
    def get(table: OperationalTable, key: TableKey): StorageResult[Option[OperationalRecord]] =
      Right(records.get((table, key)))

  class FixtureVectors extends VectorIngestion with VectorRead:
    val records = mutable.Map.empty[(VectorIndex, String), Embedding]
    val bucketName = "fixture-vectors"
    def createBucket(): StorageResult[WriteOutcome] = Right(WriteOutcome.AlreadyPresent)
    def createIndex(config: VectorIndexConfig): StorageResult[WriteOutcome] =
      Right(WriteOutcome.AlreadyPresent)
    def put(index: VectorIndex, vectors: Vector[Embedding]): StorageResult[Unit] =
      vectors.foreach(value => records.update((index, value.key), value))
      Right(())
    def query(config: VectorIndexConfig, search: VectorSearch): StorageResult[Vector[VectorHit]] =
      Right(
        records.iterator
          .collect {
            case ((index, key), value)
                if index == config.index &&
                  search.equalsFilters.forall((field, filter) =>
                    value.metadata.fields.get(field.field).contains(filter)
                  ) =>
              val distance = 1.0 - value.values.zip(search.values).map((a, b) => a * b).sum
              VectorHit(key, distance, value.metadata)
          }
          .toVector
          .sortBy(hit => (hit.distance, hit.key))
          .take(search.topK)
      )
