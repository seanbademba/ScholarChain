package io.scholarchain.storage

import io.scholarchain.core.{Codec, InputSnapshot, RunManifest}
import StorageFixtures.*

import scala.collection.immutable.SortedMap
import scala.concurrent.duration.*

final class StorageContractSuite extends munit.FunSuite:
  test("versioned object keys cover every zone and reject traversal") {
    ObjectZone.values.foreach { zone =>
      val key = success(ObjectKey.versioned(zone, runId, "source", "table.jsonl"))
      assertEquals(key.value, s"${zone.prefix}/v1/$runId/source/table.jsonl")
      assertEquals(ObjectKey.parse(key.value), Right(key))
    }
    assert(ObjectKey.versioned(ObjectZone.Raw, runId, "..", "table.jsonl").isLeft)
    assert(ObjectKey.parse("raw/v1/a/b").isLeft)
  }

  test("object loader preserves immutable bytes, checksums and provenance") {
    val store = new MemoryObjects
    val loader = new ObjectLoader(store)
    val first = success(loader.put(textKey, body, source, "text/plain"))
    val second = success(loader.put(textKey, body, source, "text/plain"))
    assertEquals(first, second)
    assertEquals(first.sha256, Storage.sha256(body))
    assertEquals(first.source, source)
    assert(loader.put(textKey, Storage.bytes("changed"), source, "text/plain").isLeft)
  }

  test("ordinary S3 run manifest round-trips through the existing core contract") {
    val run = RunManifest
      .create(
        "storage",
        "abc",
        "d" * 64,
        "fixture",
        Vector(InputSnapshot("dblp", "bounded-2024", "e" * 64)),
        "2026-11-24T00:00:00Z"
      )
      .toOption
      .get
    val store = new MemoryObjects
    val placed = success(new ObjectLoader(store).putRunManifest(ObjectZone.Reports, run))
    val bytes = success(store.get(placed.key, 4096)).get
    assertEquals(
      Codec.parse[RunManifest](String(bytes, java.nio.charset.StandardCharsets.UTF_8)),
      Right(run)
    )
  }

  test("operational composite keys and conditional writes handle insert, replay and conflict") {
    val store = new OperationalLoader(new MemoryOperational)
    val table = OperationalTable.RunLedger
    val item = OperationalRecord(TableKey.event(runId, "first"), """{"status":"loaded"}""")
    assertEquals(store.put(table, item), Right(WriteOutcome.Inserted))
    assertEquals(store.put(table, item), Right(WriteOutcome.AlreadyPresent))
    assertEquals(store.get(table, item.key), Right(Some(item)))
    assert(store.put(table, item.copy(json = """{"status":"changed"}""")).isLeft)
    assertEquals(store.get(table, TableKey.run(runId)), Right(None))
  }

  test("only disposable entity-link cache records allow TTL") {
    val store = new OperationalLoader(new MemoryOperational)
    val item = OperationalRecord(TableKey.entityLink("policy-1", "candidate"), "{}", Some(99))
    assertEquals(store.put(OperationalTable.EntityLinkCache, item), Right(WriteOutcome.Inserted))
    OperationalTable.values.filterNot(_ == OperationalTable.EntityLinkCache).foreach { table =>
      assert(store.put(table, item).isLeft)
    }
  }

  test("graph JSONL and Neptune manifest round-trip with Spark IDs") {
    val input = success(
      GraphLoadInput.fromJsonLines(
        graph.nodes.map(Codec.write(_)).mkString("\n"),
        graph.relationships.map(Codec.write(_)).mkString("\n")
      )
    )
    assertEquals(input, graph)
    val objects = new MemoryObjects
    val loader = graphLoader(objects)
    val staged = success(loader.stage(runId, input))
    val saved = success(objects.get(staged.manifestObject.key, 8192)).get
    assertEquals(upickle.default.read[GraphLoadManifest](saved), staged.manifest)
    val files = objects.records.iterator
      .map((key, record) =>
        key.value -> String(record._1.toArray, java.nio.charset.StandardCharsets.UTF_8)
      )
      .toMap
    val coedges = files(staged.manifest.sourcePrefix + "edges-coauthored_with.csv")
    val researchers = files(staged.manifest.sourcePrefix + "nodes-researcher.csv")
    assert(coedges.contains("jointPublicationCount:Long"))
    assert(coedges.contains(coedgeId))
    assert(coedges.contains(workId))
    assert(coedges.contains(researcherA))
    assert(researchers.contains("\"Alice, \"\"A\"\"\""))
  }

  test("graph load rejects missing endpoints, supporting works and swapped provenance") {
    val objects = new MemoryObjects
    val loader = graphLoader(objects)
    val invalidInputs = Vector(
      graph.copy(nodes = graph.nodes.filterNot(_.nodeId == researcherB)),
      graph.copy(relationships =
        graph.relationships.filterNot(e => e.fromId == researcherB && e.toId == workId)
      ),
      graph.copy(relationships =
        graph.relationships.init :+ coauthored.copy(
          properties = coauthored.properties.updated("representativeWorkIds", "work:dblp:other")
        )
      ),
      graph.copy(relationships =
        graph.relationships.init :+ coauthored.copy(
          provenance = provenance("other-coauthor-pointer")
        )
      )
    )
    invalidInputs.foreach(input => assert(loader.stage(runId, input).isLeft))
    assertEquals(objects.records.size, 0)
  }

  test("graph load prefers a strict evidence array and preserves IDs containing pipes") {
    val delimited = "work:dblp:2023|record"
    val nodes = graph.nodes.map(node =>
      if node.nodeId == workId then node.copy(nodeId = delimited)
      else node
    )
    val edges = graph.relationships.map(edge =>
      if edge.toId == workId then edge.copy(toId = delimited)
      else edge
    )
    val edge = coauthored.copy(properties =
      coauthored.properties
        .updated("representativeWorkIds", delimited)
        .updated("representativeWorkIdsJson", ujson.write(ujson.Arr(delimited)))
    )
    val objects = new MemoryObjects
    val loader = graphLoader(objects)
    val result =
      success(loader.stage(runId, graph.copy(nodes = nodes, relationships = edges.init :+ edge)))
    val file = result.manifest.sourcePrefix + "edges-coauthored_with.csv"
    val bytes = success(objects.get(success(ObjectKey.parse(file)), 4096)).get
    val csv = String(bytes, java.nio.charset.StandardCharsets.UTF_8)
    assert(csv.contains("representativeWorkIdsJson:String"))
    assert(csv.contains(s"[\"\"$delimited\"\"]"))
    val invalid = edge.copy(properties =
      edge.properties
        .updated("representativeWorkIds", workId)
        .updated("representativeWorkIdsJson", "[1]")
    )
    assert(
      loader.stage(runId, graph.copy(relationships = graph.relationships.init :+ invalid)).isLeft
    )
  }

  test("graph CSV rejects a rectangular union wider than 64 dynamic properties") {
    val objects = new MemoryObjects
    val loader = graphLoader(objects)
    val first =
      graph.nodes(0).copy(properties = SortedMap.from((1 to 33).map(i => s"col$i" -> "x")))
    val second =
      graph.nodes(1).copy(properties = SortedMap.from((34 to 65).map(i => s"col$i" -> "x")))
    val failed = loader.stage(runId, graph.copy(nodes = Vector(first, second, graph.nodes.last)))
    assert(failed.left.toOption.get.detail.contains("property columns in a class"))
    assertEquals(objects.records.size, 0)
  }

  test("graph CSV bounds UTF-8 bytes during rendering across classes") {
    // Small explicit bound instead of the 256 MiB production bound: the text fits the bound when
    // counted in characters and each class fits alone, but the UTF-8 bytes of both classes do not.
    val property = SortedMap("testText" -> ("漢" * 1000))
    val researchers = (1 to 4)
      .map(i => graph.nodes.head.copy(nodeId = f"researcher:sc:v1:$i%064x", properties = property))
      .toVector
    val works = (1 to 4)
      .map(i => graph.nodes.last.copy(nodeId = s"work:dblp:test-$i", properties = property))
      .toVector
    val input = GraphLoadInput(researchers ++ works, Vector.empty, Vector.empty)
    val bound = 20000
    val perClass = success(GraphCsv.render(input, Int.MaxValue)).values.map(_.length)
    assert(perClass.forall(_ < bound) && perClass.sum > bound)
    val chars = success(GraphCsv.render(input, Int.MaxValue)).values
      .map(bytes => String(bytes, java.nio.charset.StandardCharsets.UTF_8).length)
    assert(chars.sum < bound)
    val failed = GraphCsv.render(input, bound)
    assert(failed.left.toOption.get.detail.contains("CSV output exceeds the 20000 bytes"))
  }

  test("vector metadata round-trips and rejects missing, malformed or unexpected fields") {
    assertEquals(VectorMetadata.parse(metadata.fields), Right(metadata))
    val malformed = Vector(
      metadata.fields - "textKey",
      metadata.fields.updated("textSha256", "no hash"),
      metadata.fields.updated("windowEndYear", "old"),
      metadata.fields - "windowEndYear",
      metadata.fields.updated("documentType", "other"),
      metadata.fields.updated("body", "long text"),
      metadata.fields.updated("textKey", s"raw/v1/$runId/alice.txt")
    )
    malformed.foreach(fields => assert(VectorMetadata.parse(fields).isLeft))
  }

  test("duplicate vector keys deduplicate identical data and reject conflicting data") {
    val (loader, vectors, _) = vectorLoader()
    assertEquals(
      success(loader.load(profile, Vector(embedding, embedding))),
      VectorLoadReport(1, Vector.empty)
    )
    assertEquals(vectors.records.size, 1)
    val changed = embedding.copy(values = Vector(0.9f, 0.8f, 0.7f))
    val report = success(loader.load(profile, Vector(embedding, changed)))
    assertEquals(
      report,
      VectorLoadReport(0, Vector(RejectedVector(embedding.key, FailureKind.Conflict)))
    )
    assertEquals(vectors.records(embedding.key), embedding)
  }

  test("durable vector claims prevent an overwrite across loader runs") {
    val (loader, vectors, _) = vectorLoader()
    success(loader.load(profile, Vector(embedding)))
    val changed = embedding.copy(values = Vector(0.9f, 0.8f, 0.7f))
    val report = success(loader.load(profile, Vector(changed)))
    assertEquals(report.rejected.map(_.reason), Vector(FailureKind.Conflict))
    assertEquals(vectors.records(embedding.key), embedding)
  }

  test("vector load bounds retries and records each attempt and rejection") {
    val (loader, vectors, audit) = vectorLoader(transientFailures = 5)
    val report = success(loader.load(profile, Vector(embedding)))
    assertEquals(vectors.batches.toVector, Vector(1, 1, 1))
    assertEquals(report.rejected, Vector(RejectedVector(embedding.key, FailureKind.Transient)))
    val events = audit.records.iterator.collect { case ((OperationalTable.RunLedger, _), record) =>
      ujson.read(record.json)
    }.toVector
    val retries = events.filter(_("operation").str == "vector-put").map(_("attempt").num.toInt)
    assertEquals(retries.sorted, Vector(1, 2, 3))
    assertEquals(events.count(_("operation").str == "vector-reject"), 1)
  }

  test("vector loader accepts exactly 15,000 vectors per run and refuses 15,001") {
    assertEquals(VectorLoader.maxRunVectors, 15000)
    val (loader, vectors, _) = vectorLoader()
    // Identical entries keep the boundary check cheap: the cap counts input before dedup.
    val refused = loader.load(profile, Vector.fill(15001)(embedding))
    assertEquals(refused.swap.toOption.get.kind, FailureKind.Invalid)
    assert(refused.swap.toOption.get.detail.contains("run exceeds 15,000 local vectors"))
    assertEquals(vectors.records.size, 0)
    assertEquals(
      success(loader.load(profile, Vector.fill(15000)(embedding))),
      VectorLoadReport(1, Vector.empty)
    )
    assertEquals(vectors.records.size, 1)
  }

  private def graphLoader(objects: MemoryObjects): GraphLoader =
    val store = new OperationalLoader(new MemoryOperational)
    new GraphLoader(new ObjectLoader(objects), new MemoryGraph, new LoadLedger(store, runId))

  private def vectorLoader(
      transientFailures: Int = 0
  ): (VectorLoader, MemoryVectors, MemoryOperational) =
    val objects = new MemoryObjects
    success(new ObjectLoader(objects).put(textKey, body, source, "text/plain"))
    val operational = new MemoryOperational
    val store = new OperationalLoader(operational)
    val vectors = new MemoryVectors(transientFailures)
    val loader = new VectorLoader(
      vectors,
      objects,
      store,
      new LoadLedger(store, runId),
      VectorLoadPolicy(baseDelay = Duration.Zero),
      _ => ()
    )
    (loader, vectors, operational)
