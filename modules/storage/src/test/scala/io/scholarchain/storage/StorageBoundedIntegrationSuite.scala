package io.scholarchain.storage

import StorageFixtures.*

import scala.concurrent.duration.*

final class StorageBoundedIntegrationSuite extends munit.FunSuite:
  test("replay a bounded graph load through manifest, object store, and Neptune port") {
    val objects = new MemoryObjects
    val operational = new OperationalLoader(new MemoryOperational)
    val loader = new GraphLoader(
      new ObjectLoader(objects),
      new MemoryGraph,
      new LoadLedger(operational, runId)
    )
    val first = success(loader.stage(runId, graph))
    val replay = success(
      loader.stage(
        runId,
        graph.copy(nodes = graph.nodes.reverse, relationships = graph.relationships.reverse)
      )
    )
    assertEquals(first, replay)
    assertEquals(first.manifest.nodeCount, 3)
    assertEquals(first.manifest.relationshipCount, 3)
    assertEquals(objects.records.size, 5)
    val job = success(loader.start(first))
    assertEquals(success(loader.start(replay)), job)
    assert(success(loader.status(job)).succeeded)
  }

  test("bounded vector integration keeps bytes in objects and retries a staged batch") {
    val objects = new MemoryObjects
    val objectLoader = new ObjectLoader(objects)
    success(objectLoader.put(textKey, body, source, "text/plain"))
    val operational = new OperationalLoader(new MemoryOperational)
    val ledger = new LoadLedger(operational, runId)
    val vectors = new MemoryVectors(transientFailures = 1)
    val loader = new VectorLoader(
      vectors,
      objects,
      operational,
      ledger,
      VectorLoadPolicy(batchSize = 2, baseDelay = Duration.Zero),
      _ => ()
    )
    val embeddings = (1 to 4)
      .map(n => embedding.copy(metadata = metadata.copy(documentId = s"document-$n")))
      .toVector
    val report = success(loader.load(profile, embeddings))
    assertEquals(report, VectorLoadReport(4, Vector.empty))
    assertEquals(vectors.batches.toVector, Vector(2, 2, 2))
    assertEquals(vectors.records.size, 4)
    assertEquals(objects.records.size, 1)
    vectors.records.valuesIterator.foreach { entry =>
      assertEquals(entry.metadata.textKey, textKey)
      assert(!entry.metadata.fields.valuesIterator.contains("ScholarChain bounded fixture"))
    }
  }
