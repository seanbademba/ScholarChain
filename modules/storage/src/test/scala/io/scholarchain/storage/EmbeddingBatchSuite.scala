package io.scholarchain.storage

import StorageFixtures.*

import io.scholarchain.core.GraphWindow
import scala.collection.mutable.ArrayBuffer
import scala.concurrent.duration.Duration

final class EmbeddingBatchSuite extends munit.FunSuite:
  private val model = EmbeddingModelSpec("fixture-embedding-v1", 3)
  private val anotherRun = "run:v1:" + "2" * 64
  private val document = SemanticDocument(
    VectorIndex.ResearcherProfile,
    researcherA,
    "Permitted fixture text about distributed systems.",
    source,
    researcherId = Some(researcherA),
    window = Some(GraphWindow(2020, 2024))
  )

  private class FixtureEmbedder(val model: EmbeddingModelSpec, var failures: Int = 0)
      extends BatchEmbedder:
    val batches = ArrayBuffer.empty[Vector[String]]
    def embed(texts: Vector[String]): StorageResult[Vector[Vector[Float]]] =
      batches += texts
      if failures > 0 then
        failures -= 1
        Left(StorageFailure(FailureKind.Transient, "fixture-embed", "retry"))
      else Right(texts.map(_ => Vector(0.25f, 0.5f, 0.75f)))

  private class Harness(vectorFailures: Int = 0, size: Int = 2):
    val objects = new MemoryObjects
    val operational = new MemoryOperational
    val vectors = new MemoryVectors(vectorFailures)
    val registry = new OperationalLoader(operational)
    val queue = new EmbeddingBatchQueue(
      objects,
      vectors,
      registry,
      VectorLoadPolicy(batchSize = size, maxAttempts = 2, baseDelay = Duration.Zero),
      _ => ()
    )
    def events(operation: String): Vector[Int] =
      operational.records.iterator
        .collect { case ((OperationalTable.RunLedger, _), record) =>
          ujson.read(record.json)
        }
        .filter(value => value.obj.get("operation").exists(_.str == operation))
        .map(value => value("attempt").num.toInt)
        .toVector
        .sorted

  test("durable manifest deduplicates and batches by index with retrievable verified text") {
    val h = new Harness
    val community = document.copy(
      index = VectorIndex.CollaborationCommunity,
      documentId = "fixture-community",
      researcherId = None,
      communityId = Some("fixture-group")
    )
    val stage =
      success(h.queue.stageWithReport(runId, model, Vector(document, community, document)))
    val first = stage.manifestKey
    assertEquals(stage, EmbeddingStageReport(first, 2, 2, true))
    assertEquals(
      success(h.queue.stageWithReport(runId, model, Vector(community, document, document))),
      EmbeddingStageReport(first, 2, 0, false)
    )
    val embedder = new FixtureEmbedder(model):
      override def embedMeasured(texts: Vector[String]): StorageResult[MeasuredEmbeddings] =
        embed(texts).map(MeasuredEmbeddings(_, Some(3L)))
    val report = success(h.queue.run(first, embedder))
    assertEquals(report.entries, 2)
    assertEquals(report.duplicates, 1)
    assertEquals(report.stagedObjects, 3)
    assertEquals(
      report.uploadedByIndex,
      Map(VectorIndex.ResearcherProfile -> 1, VectorIndex.CollaborationCommunity -> 1)
    )
    assertEquals(report.providerBatchAttempts, 2)
    assertEquals(report.providerTextsRequested, 2)
    assertEquals(report.reportedInputTokens, Some(6L))
    assertEquals(report.vectorBatchAttempts, 2)
    assertEquals(report.insertedCheckpointObjects, 2)
    assertEquals(h.objects.records.size, 5)
    h.vectors.records.valuesIterator.foreach { embedding =>
      val metadata = embedding.metadata
      val bytes = success(h.objects.get(metadata.textKey, 1024)).get
      assertEquals(Storage.sha256(bytes), metadata.textSha256)
      assertEquals(metadata.modelVersion, model.version)
      assertEquals(h.objects.records(metadata.textKey)._2, source)
      assert(!metadata.fields.valuesIterator.contains(document.text))
    }
  }

  test("skip identical text and version across runs and create immutable keys for revisions") {
    val h = new Harness
    val first = success(h.queue.stage(runId, model, Vector(document)))
    val embedder = new FixtureEmbedder(model)
    assertEquals(success(h.queue.run(first, embedder)).uploaded, 1)
    val original = h.vectors.records.valuesIterator.next()
    val revisedProvenance = document.copy(source = source.copy(snapshot = "updated-snapshot"))
    val next = success(h.queue.stage(anotherRun, model, Vector(revisedProvenance)))
    val unchanged = success(h.queue.run(next, embedder))
    assertEquals(unchanged.skipped, 1)
    assertEquals(unchanged.providerBatchAttempts, 0)
    assertEquals(unchanged.vectorBatchAttempts, 0)
    assertEquals(h.vectors.records(original.key), original)
    val changed = success(h.queue.stage(anotherRun, model, Vector(document.copy(text = "changed"))))
    assertEquals(success(h.queue.run(changed, embedder)).uploaded, 1)
    val newModel = model.copy(version = "fixture-embedding-v2")
    val modelManifest = success(h.queue.stage(anotherRun, newModel, Vector(revisedProvenance)))
    assertEquals(success(h.queue.run(modelManifest, new FixtureEmbedder(newModel))).uploaded, 1)
    assertEquals(h.vectors.records.size, 3)
    assertEquals(h.vectors.records(original.key), original)
  }

  test("failed delivery resumes from actual cached floats without new provider calls") {
    val h = new Harness(vectorFailures = 2)
    val provider = new FixtureEmbedder(model, failures = 1)
    val key = success(h.queue.stage(runId, model, Vector(document)))
    val failed = success(h.queue.run(key, provider))
    assertEquals(failed.uploaded, 0)
    assertEquals(failed.rejected.map(_.reason), Vector(FailureKind.Transient))
    assertEquals(failed.providerBatchAttempts, 2)
    assertEquals(failed.vectorBatchAttempts, 2)
    assertEquals(h.events("embedding-provider"), Vector(1))
    assertEquals(h.events("vector-put"), Vector(1, 2))
    assertEquals(h.events("vector-reject"), Vector(2))
    val key2 = success(h.queue.stage(anotherRun, model, Vector(document)))
    val resumed = success(h.queue.run(key2, provider))
    assertEquals(resumed.uploaded, 1)
    assertEquals(resumed.providerBatchAttempts, 0)
    assertEquals(resumed.vectorBatchAttempts, 1)
    assertEquals(h.vectors.records.valuesIterator.next().metadata.runId, runId)
    assertEquals(success(h.queue.run(key, provider)).skipped, 1)
  }

  test("work orders reject wrong model and corrupted text before calling the provider") {
    val h = new Harness
    val provider = new FixtureEmbedder(model)
    val key = success(h.queue.stage(runId, model, Vector(document)))
    assert(h.queue.run(key, new FixtureEmbedder(model.copy(dimension = 4))).isLeft)
    val textKey = h.objects.records.keysIterator.find(_.value.contains("/text/")).get
    val record = h.objects.records(textKey)
    h.objects.records(textKey) = (Storage.bytes("incorrect").toVector, record._2, record._3)
    assert(h.queue.run(key, provider).isLeft)
    assertEquals(provider.batches.size, 0)
    assertEquals(h.vectors.records.size, 0)
  }

  test("same key rejects changed indexed filters instead of silently returning a stale result") {
    val h = new Harness
    val provider = new FixtureEmbedder(model)
    val key = success(h.queue.stage(runId, model, Vector(document)))
    assertEquals(success(h.queue.run(key, provider)).uploaded, 1)
    val changed = success(
      h.queue.stage(anotherRun, model, Vector(document.copy(researcherId = Some(researcherB))))
    )
    assertEquals(h.queue.run(changed, provider).swap.toOption.get.kind, FailureKind.Conflict)
    val otherSourceRun = "run:v1:" + "3" * 64
    val otherSource = document.copy(source = source.copy(dataset = "openalex"))
    val otherSourceKey = success(h.queue.stage(otherSourceRun, model, Vector(otherSource)))
    assertEquals(h.queue.run(otherSourceKey, provider).swap.toOption.get.kind, FailureKind.Conflict)
    assertEquals(provider.batches.size, 1)
    assertEquals(h.vectors.records.valuesIterator.next().metadata.source, source.dataset)
  }

  test("staging and manifest replay accept exactly 15,000 documents and refuse 15,001") {
    assertEquals(EmbeddingBatchQueue.maxEntries, 15000)
    val h = new Harness
    // Identical documents keep the boundary check cheap: the cap counts input before dedup.
    val refused = h.queue.stageWithReport(runId, model, Vector.fill(15001)(document))
    assertEquals(refused.swap.toOption.get.kind, FailureKind.Invalid)
    assert(refused.swap.toOption.get.detail.contains("1–15,000 documents"))
    assertEquals(h.objects.records.size, 0)
    val stage = success(h.queue.stageWithReport(runId, model, Vector.fill(15000)(document)))
    val report = success(h.queue.run(stage.manifestKey, new FixtureEmbedder(model)))
    assertEquals(report.entries, 1)
    assertEquals(report.duplicates, 14999)
    assertEquals(report.uploaded, 1)
  }
