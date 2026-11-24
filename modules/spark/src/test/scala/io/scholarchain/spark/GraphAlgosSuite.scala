package io.scholarchain.spark

import org.apache.spark.rdd.RDD

/** Known-graph tests with hand-verified answers. Vertex IDs are small longs; edge (u, v) has u < v.
  */
class GraphAlgosSuite extends munit.FunSuite:

  private def sc = TestSupport.spark.sparkContext
  private val parts = 4

  private def verts(vs: Long*): RDD[Long] = sc.parallelize(vs, 2)
  private def edgesOf(es: (Long, Long)*): RDD[GraphAlgos.WEdge] =
    sc.parallelize(es.map((u, v) => (u, v, 1L)), 2)
  private def clique(vs: Long*): Seq[(Long, Long)] =
    for
      i <- vs.indices
      j <- (i + 1) until vs.size
    yield (vs(i), vs(j))

  test("triangle plus tail: one component, degrees, coreness 2,2,2,1") {
    val v = verts(1, 2, 3, 4)
    val e = edgesOf((1, 2), (2, 3), (1, 3), (3, 4))
    assertEquals(GraphAlgos.components(v, e, parts).collectAsMap().values.toSet, Set(1L))
    assertEquals(
      GraphAlgos.degrees(e).collectAsMap().toMap,
      Map(1L -> (2L, 2L), 2L -> (2L, 2L), 3L -> (3L, 3L), 4L -> (1L, 1L))
    )
    assertEquals(
      GraphAlgos.coreness(v, e, parts).collectAsMap().toMap,
      Map(1L -> 2, 2L -> 2, 3L -> 2, 4L -> 1)
    )
  }

  test("two components and an isolated vertex") {
    val v = verts(1, 2, 3, 4, 5, 6)
    val e = edgesOf((1, 2), (2, 3), (4, 5))
    val c = GraphAlgos.components(v, e, parts).collectAsMap().toMap
    assertEquals(c, Map(1L -> 1L, 2L -> 1L, 3L -> 1L, 4L -> 4L, 5L -> 4L, 6L -> 6L))
    assertEquals(GraphAlgos.coreness(v, e, parts).collectAsMap()(6L), 0)
  }

  test("star: centre degree 4, every coreness 1") {
    val v = verts(0, 1, 2, 3, 4)
    val e = edgesOf((0, 1), (0, 2), (0, 3), (0, 4))
    assertEquals(GraphAlgos.degrees(e).collectAsMap()(0L), (4L, 4L))
    assertEquals(GraphAlgos.coreness(v, e, parts).collectAsMap().values.toSet, Set(1))
  }

  test("k-core: K4 with a pendant path and a separate triangle") {
    val v = verts(1, 2, 3, 4, 5, 6, 7, 8, 9)
    val e = edgesOf(clique(1, 2, 3, 4) ++ Seq((4L, 5L), (5L, 6L)) ++ clique(7, 8, 9)*)
    assertEquals(
      GraphAlgos.coreness(v, e, parts).collectAsMap().toMap,
      Map(1L -> 3, 2L -> 3, 3L -> 3, 4L -> 3, 5L -> 1, 6L -> 1, 7L -> 2, 8L -> 2, 9L -> 2)
    )
  }

  test("path graph: BFS distances and shortest path") {
    val e = edgesOf((1, 2), (2, 3), (3, 4), (4, 5))
    val adj = GraphAlgos.directed(e, parts)
    val d = GraphAlgos.bfs(adj, 1, 10).mapValues(_._1).collectAsMap().toMap
    assertEquals(d, Map(1L -> 0, 2L -> 1, 3L -> 2, 4L -> 3, 5L -> 4))
    assertEquals(GraphAlgos.shortestPath(adj, 1, 5, 10), Some(Vector(1L, 2L, 3L, 4L, 5L)))
    assertEquals(GraphAlgos.shortestPath(adj, 5, 2, 10), Some(Vector(5L, 4L, 3L, 2L)))
    assertEquals(GraphAlgos.shortestPath(adj, 1, 5, 3), None) // 4 hops needed, bound is 3
    assertEquals(GraphAlgos.shortestPath(adj, 1, 99, 10), None)
  }

  test("shortest path picks the fewest hops and a deterministic route") {
    // 1-2-4 and 1-3-4 are both two hops; the smallest predecessor (2) wins
    val adj = GraphAlgos.directed(edgesOf((1, 2), (1, 3), (2, 4), (3, 4), (4, 5)), parts)
    assertEquals(GraphAlgos.shortestPath(adj, 1, 5, 5), Some(Vector(1L, 2L, 4L, 5L)))
  }

  test("two cliques joined by one edge: two communities, bridge highest on the joining nodes") {
    val a = Seq(1L, 2L, 3L, 4L)
    val b = Seq(5L, 6L, 7L, 8L)
    val v = verts((a ++ b)*)
    val e = edgesOf(clique(a*) ++ clique(b*) ++ Seq((4L, 5L))*)
    val comm = GraphAlgos.communities(v, e, 10, parts).collectAsMap().toMap
    assertEquals(a.map(comm).toSet.size, 1)
    assertEquals(b.map(comm).toSet.size, 1)
    assertNotEquals(comm(1L), comm(5L))
    val br = GraphAlgos
      .participation(e, GraphAlgos.communities(v, e, 10, parts), parts)
      .collectAsMap()
      .toMap
    // vertex 4: three neighbors in its community (weight 3) and one in the other (weight 1): 1 - (9/16 + 1/16)
    assertEqualsDouble(br(4L)._1, 0.375, 1e-12)
    assertEqualsDouble(br(5L)._1, 0.375, 1e-12)
    assertEquals(br(4L)._2, 2L)
    List(1L, 2L, 3L, 6L, 7L, 8L).foreach { x =>
      assertEqualsDouble(br(x)._1, 0.0, 1e-12)
      assertEquals(br(x)._2, 1L)
    }
  }

  test("label propagation is deterministic and converges on a triangle and a bipartite graph") {
    val tri = GraphAlgos.communities(verts(1, 2, 3), edgesOf((1, 2), (2, 3), (1, 3)), 10, parts)
    assertEquals(tri.collectAsMap().values.toSet.size, 1)
    val k22 = edgesOf((1, 3), (1, 4), (2, 3), (2, 4))
    val r1 = GraphAlgos.communities(verts(1, 2, 3, 4), k22, 10, parts).collectAsMap().toMap
    val r2 = GraphAlgos.communities(verts(1, 2, 3, 4), k22, 10, parts).collectAsMap().toMap
    assertEquals(r1, r2)
  }

  test("weights count: a heavy edge outvotes two light ones") {
    val e = sc.parallelize(Seq((1L, 2L, 5L), (2L, 3L, 1L), (2L, 4L, 1L)), 2)
    val c = GraphAlgos.communities(verts(1, 2, 3, 4), e, 10, parts).collectAsMap().toMap
    assertEquals(c(2L), c(1L))
  }
