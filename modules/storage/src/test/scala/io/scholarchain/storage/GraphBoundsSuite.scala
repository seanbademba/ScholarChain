package io.scholarchain.storage

import StorageFixtures.*
import io.scholarchain.core.Codec

/** Boundary tests for the graph loader bounds. Bounds are passed explicitly so that small synthetic
  * inputs exercise exactly-at-limit and limit-plus-one without allocating the production sizes.
  */
final class GraphBoundsSuite extends munit.FunSuite:
  private val nodesJson = graph.nodes.map(Codec.write(_)).mkString("\n")
  private val unbounded = Int.MaxValue

  private def detail[A](result: StorageResult[A]): String =
    result.left.toOption.map(_.detail).getOrElse(fail(s"expected a failure, got $result"))

  test("production graph bounds are 128 MiB, 250,000 records and 256 MiB of CSV") {
    assertEquals(GraphLoadInput.maxInputBytesPerDataset, 128 * 1024 * 1024)
    assertEquals(GraphLoadInput.maxRecordsPerDataset, 250000)
    assertEquals(GraphCsv.csvByteBound, 256 * 1024 * 1024)
    assertEquals(Storage.byteBound(GraphLoadInput.maxInputBytesPerDataset), "128 MiB")
    assertEquals(Storage.byteBound(GraphCsv.csvByteBound), "256 MiB")
    assertEquals(Storage.byteBound(1000), "1000 bytes")
  }

  test("JSONL byte bound accepts exactly the limit and refuses limit + 1") {
    val size = Storage.bytes(nodesJson).length
    val atLimit = GraphLoadInput.fromJsonLines(nodesJson, "", "", size, unbounded)
    assertEquals(atLimit.map(_.nodes), Right(graph.nodes))
    val over = GraphLoadInput.fromJsonLines(nodesJson, "", "", size - 1, unbounded)
    assertEquals(over.left.toOption.map(_.kind), Some(FailureKind.Invalid))
    assertEquals(
      detail(over),
      s"graph nodes exceeds the local loader bound of ${size - 1} bytes or $unbounded records"
    )
  }

  test("JSONL record bound accepts exactly the limit and refuses limit + 1") {
    val records = graph.nodes.size
    assert(records >= 2)
    val atLimit = GraphLoadInput.fromJsonLines(nodesJson, "", "", unbounded, records)
    assertEquals(atLimit.map(_.nodes), Right(graph.nodes))
    val over = GraphLoadInput.fromJsonLines(nodesJson, "", "", unbounded, records - 1)
    assertEquals(
      detail(over),
      s"graph nodes exceeds the local loader bound of $unbounded bytes or ${records - 1} records"
    )
  }

  test("graph validation record bound accepts exactly the limit and refuses limit + 1") {
    val largest =
      Seq(graph.nodes.size, graph.relationships.size, graph.researcherMetrics.size).max
    assertEquals(GraphCsv.validate(runId, graph, largest), Right(()))
    assertEquals(
      detail(GraphCsv.validate(runId, graph, largest - 1)),
      s"expected a nonempty graph with at most ${largest - 1} records per dataset"
    )
  }

  test("CSV byte bound accepts output of exactly the limit and refuses limit + 1") {
    val total = success(GraphCsv.render(graph, unbounded)).valuesIterator.map(_.length).sum
    val atLimit = success(GraphCsv.render(graph, total))
    assertEquals(atLimit.valuesIterator.map(_.length).sum, total)
    assertEquals(
      detail(GraphCsv.render(graph, total - 1)),
      s"CSV output exceeds the ${total - 1} bytes local bound"
    )
  }
