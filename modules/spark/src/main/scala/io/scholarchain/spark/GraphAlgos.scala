package io.scholarchain.spark

import org.apache.spark.HashPartitioner
import org.apache.spark.rdd.RDD
import org.apache.spark.storage.StorageLevel

/** Distributed graph algorithms over RDDs of long vertex IDs. Nothing here collects the graph to
  * the driver: every step is a join, a `reduceByKey` or a filter; only counts (one number per
  * iteration) and bounded path results reach the driver.
  *
  * An undirected weighted edge is `(u, v, w)` with `u < v`, unique per pair, `w >= 1` (the joint
  * publication count). Algorithms emit both directions internally.
  *
  * Shuffle boundaries: every `join`/`reduceByKey` below is one shuffle. Adjacency and label RDDs
  * are hash-partitioned by vertex with the same partitioner (`parts`) and persisted, so the
  * label/adjacency join is co-partitioned (no re-shuffle of the adjacency) and only the messages
  * `(dst, label)` are shuffled once per iteration. Lineage is cut (checkpoint, or local checkpoint
  * when no checkpoint directory is set) every `CheckpointEvery` iterations.
  */
object GraphAlgos:

  type WEdge = (Long, Long, Long)

  val CheckpointEvery = 5

  private def part(parts: Int) = new HashPartitioner(parts)

  /** Both directions, keyed by the source vertex: `(u, (v, w))`. */
  def directed(edges: RDD[WEdge], parts: Int): RDD[(Long, (Long, Long))] =
    edges
      .flatMap((u, v, w) => Seq((u, (v, w)), (v, (u, w))))
      .partitionBy(part(parts))
      .persist(StorageLevel.MEMORY_AND_DISK)

  private def cut[T](rdd: RDD[T], iteration: Int): Unit =
    if iteration % CheckpointEvery == 0 then
      rdd.persist(StorageLevel.MEMORY_AND_DISK)
      if rdd.sparkContext.getCheckpointDir.isDefined then rdd.checkpoint()
      else rdd.localCheckpoint()
      rdd.count()

  /** Degree (distinct neighbors) and weighted degree (sum of weights) per vertex with at least one
    * edge. Vertices without edges are absent.
    */
  def degrees(edges: RDD[WEdge]): RDD[(Long, (Long, Long))] =
    edges
      .flatMap((u, v, w) => Seq((u, (1L, w)), (v, (1L, w))))
      .reduceByKey((a, b) => (a._1 + b._1, a._2 + b._2))

  /** Connected components by iterative minimum-label propagation: vertex -> smallest vertex ID of
    * its component. Converges after at most `diameter + 1` rounds. Isolated vertices label
    * themselves.
    */
  def components(vertices: RDD[Long], edges: RDD[WEdge], parts: Int): RDD[(Long, Long)] =
    val adj = directed(edges, parts)
    var labels =
      vertices.map(v => (v, v)).partitionBy(part(parts)).persist(StorageLevel.MEMORY_AND_DISK)
    var changed = 1L
    var i = 0
    while changed > 0 do
      i += 1
      val minMsg =
        adj.join(labels).map { case (_, ((dst, _), l)) => (dst, l) }.reduceByKey(math.min)
      val next = labels
        .leftOuterJoin(minMsg)
        .mapValues { case (l, m) => m.fold(l)(math.min(l, _)) }
        .persist(StorageLevel.MEMORY_AND_DISK)
      changed = next.join(labels).filter { case (_, (a, b)) => a != b }.count()
      labels.unpersist()
      labels = next
      cut(labels, i)
    labels

  /** Coreness by distributed peeling. For k = 1, 2, ...: repeatedly remove vertices whose degree
    * among the remaining vertices is below k; a vertex removed at level k has coreness k - 1. The
    * edge RDD shrinks with every removal round.
    */
  def coreness(vertices: RDD[Long], edges: RDD[WEdge], parts: Int): RDD[(Long, Int)] =
    var alive =
      vertices.map(v => (v, ())).partitionBy(part(parts)).persist(StorageLevel.MEMORY_AND_DISK)
    var live: RDD[(Long, Long)] = edges
      .flatMap((u, v, _) => Seq((u, v), (v, u)))
      .partitionBy(part(parts))
      .persist(StorageLevel.MEMORY_AND_DISK)
    var result: RDD[(Long, Int)] = vertices.sparkContext.emptyRDD[(Long, Int)]
    var k = 1
    var round = 0
    while !alive.isEmpty() do
      var again = true
      while again do
        round += 1
        val deg = live.map((u, _) => (u, 1)).reduceByKey(_ + _)
        val kk = k
        val removed = alive
          .leftOuterJoin(deg)
          .mapValues { case (_, d) => d.getOrElse(0) }
          .filter { case (_, d) => d < kk }
          .persist(StorageLevel.MEMORY_AND_DISK)
        if removed.isEmpty() then again = false
        else
          result = result.union(removed.map((v, _) => (v, kk - 1)))
          val nextAlive = alive.subtractByKey(removed).persist(StorageLevel.MEMORY_AND_DISK)
          val nextLive = live
            .join(nextAlive)
            .map { case (u, (v, _)) => (v, u) }
            .join(nextAlive)
            .map { case (v, (u, _)) => (u, v) }
            .partitionBy(part(parts))
            .persist(StorageLevel.MEMORY_AND_DISK)
          alive = nextAlive
          live = nextLive
          cut(live, round)
          cut(result, round)
      k += 1
    result.persist(StorageLevel.MEMORY_AND_DISK)

  /** Label propagation communities. Labels start as the vertex ID. Semi-synchronous: in step i only
    * vertices with `id % 2 == i % 2` update (this removes the oscillation of fully synchronous
    * propagation on bipartite structure). An updating vertex takes the neighbor label with the
    * largest total edge weight; a tie goes to the smallest label (deterministic). One configured
    * "iteration" is a pair of half steps (even then odd vertices). Stops when two consecutive half
    * steps change nothing, or after `2 * maxIterations` half steps.
    */
  def communities(
      vertices: RDD[Long],
      edges: RDD[WEdge],
      maxIterations: Int,
      parts: Int
  ): RDD[(Long, Long)] =
    val adj = directed(edges, parts)
    var labels =
      vertices.map(v => (v, v)).partitionBy(part(parts)).persist(StorageLevel.MEMORY_AND_DISK)
    var quiet = 0
    var step = 0
    while step < 2 * maxIterations && quiet < 2 do
      val parity = step % 2
      // for every edge u -> v: v receives (label(u), w)
      val votes = adj
        .join(labels)
        .map { case (_, ((dst, w), l)) => ((dst, l), w) }
        .reduceByKey(_ + _)
        .map { case ((dst, l), w) => (dst, (w, l)) }
        .reduceByKey((a, b) =>
          if a._1 > b._1 then a else if b._1 > a._1 then b else if a._2 <= b._2 then a else b
        )
      val next = labels
        .leftOuterJoin(votes)
        .map { case (v, (old, vote)) =>
          (v, if v % 2 == parity then vote.fold(old)(_._2) else old)
        }
        .persist(StorageLevel.MEMORY_AND_DISK)
      val changed = next.join(labels).filter { case (_, (a, b)) => a != b }.count()
      labels.unpersist()
      labels = next
      quiet = if changed == 0 then quiet + 1 else 0
      step += 1
      cut(labels, step)
    labels

  /** Participation coefficient of every vertex with an edge, given community labels:
    * `P_v = 1 - sum_c (w_vc / W_v)^2`, where `w_vc` is the weight of v's edges into community c and
    * `W_v` its weighted degree. Returns `(vertex, (P_v, distinctCommunitiesOfNeighbors))`. Exact,
    * deterministic, in [0, 1). 0 means all neighbors share one community.
    */
  def participation(
      edges: RDD[WEdge],
      labels: RDD[(Long, Long)],
      parts: Int
  ): RDD[(Long, (Double, Long))] =
    val perComm = directed(edges, parts)
      .map { case (u, (v, w)) => (v, (u, w)) }
      .join(labels)
      .map { case (_, ((u, w), c)) => ((u, c), w) }
      .reduceByKey(_ + _)
      .map { case ((u, c), w) => (u, (c, w)) }
    val total = perComm.mapValues(_._2).reduceByKey(_ + _)
    perComm
      .join(total)
      .map { case (u, ((_, w), tot)) =>
        val share = w.toDouble / tot.toDouble
        (u, (share * share, 1L))
      }
      .reduceByKey((a, b) => (a._1 + b._1, a._2 + b._2))
      .mapValues((sumSq, n) => (1.0 - sumSq, n))

  /** Bounded BFS from `src`: vertex -> (hop distance, predecessor) for every vertex within
    * `maxHops`. The predecessor is the smallest vertex ID of the previous frontier that reaches it,
    * so the path is deterministic. `adj` comes from [[directed]].
    */
  def bfs(
      adj: RDD[(Long, (Long, Long))],
      src: Long,
      maxHops: Int
  ): RDD[(Long, (Int, Long))] =
    val sc = adj.sparkContext
    var visited: RDD[(Long, (Int, Long))] =
      sc.parallelize(Seq((src, (0, src))), 1).persist(StorageLevel.MEMORY_AND_DISK)
    var frontier: RDD[(Long, Unit)] = sc.parallelize(Seq((src, ())), 1)
    var d = 0
    while d < maxHops && !frontier.isEmpty() do
      d += 1
      val dd = d
      val reached = adj
        .join(frontier)
        .map { case (u, ((v, _), _)) => (v, u) }
        .reduceByKey(math.min)
        .subtractByKey(visited)
        .persist(StorageLevel.MEMORY_AND_DISK)
      visited = visited.union(reached.mapValues(p => (dd, p))).persist(StorageLevel.MEMORY_AND_DISK)
      frontier = reached.mapValues(_ => ())
    visited

  /** Shortest path (vertex list from src to dst inclusive), or None when dst is farther than
    * `maxHops` or in another component. Only the path itself is collected (one lookup per hop).
    */
  def shortestPath(
      adj: RDD[(Long, (Long, Long))],
      src: Long,
      dst: Long,
      maxHops: Int
  ): Option[Vector[Long]] =
    val visited = bfs(adj, src, maxHops)
    def pred(v: Long): Option[(Int, Long)] =
      visited.filter(_._1 == v).map(_._2).collect().headOption
    pred(dst).map { _ =>
      var path = List(dst)
      var cur = dst
      while cur != src do
        cur = pred(cur).get._2
        path = cur :: path
      path.toVector
    }
