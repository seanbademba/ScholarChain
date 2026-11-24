package io.scholarchain.er

import io.scholarchain.core.*
import TestSupport.*

class ClusteringSuite extends munit.FunSuite:

  private val ms = (1 to 6).map(i => mention(workId(s"k$i"), 1, "ana lucic")).toVector
  private val ids = ms.map(_.mentionId)

  private def pair(i: Int, j: Int, o: MatchOutcome, conf: Double = 0.95) =
    decided(nameCandidate(ms(i), ms(j)), o, conf)
  private def anchor(i: Int, orcid: String) =
    decided(orcidCandidate(ms(i), orcid), MatchOutcome.Accepted, 0.99)

  // Most tests below use anchors only, so the mentions carry no ORCID of their own.
  extension (c: Clustering.type)
    def cluster(m: Vector[String], d: Vector[Decided]): ClusterResult =
      c.cluster(m, d, Map.empty[String, String])

  test("E1: an unanchored ORCID-bearing mention cannot chain through an ORCID-less one") {
    // m0 has ORCID A and m2 has ORCID B. Neither has an exact-orcid anchor. m1 has no ORCID and
    // two name-score accepts link m0-m1 and m1-m2.
    val ds = Vector(
      pair(0, 1, MatchOutcome.Accepted, 0.99),
      pair(1, 2, MatchOutcome.Accepted, 0.95)
    )
    val r = Clustering.cluster(ids, ds, Map(ids(0) -> OrcidA, ids(2) -> OrcidB))
    r.clusters.foreach(c => assert(c.orcid.size <= 1))
    assert(!r.clusters.exists(c => c.members.contains(ids(0)) && c.members.contains(ids(2))))
    assertEquals(r.blocked.map(_.candidate.candidateId), Vector(ds(1).candidate.candidateId))
    assertEquals(EntityResolution.guard(ds, r)(1).outcome, MatchOutcome.Conflict)
    // Without the seeding (the old behaviour) the three mentions would have merged.
    val old = Clustering.cluster(ids, ds)
    assert(old.clusters.exists(c => c.members.contains(ids(0)) && c.members.contains(ids(2))))
  }

  test("accepted links merge transitively") {
    val r = Clustering.cluster(
      ids,
      Vector(pair(0, 1, MatchOutcome.Accepted), pair(1, 2, MatchOutcome.Accepted))
    )
    val big = r.clusters.filter(_.members.size > 1)
    assertEquals(big.size, 1)
    assertEquals(big.head.members.toSet, Set(ids(0), ids(1), ids(2)))
    assertEquals(r.clusters.size, 4) // one merged cluster plus three singletons
  }

  test("rejected, unresolved and conflict decisions never merge anything") {
    val ds = Vector(
      pair(0, 1, MatchOutcome.Rejected),
      pair(1, 2, MatchOutcome.Unresolved),
      pair(2, 3, MatchOutcome.Conflict)
    )
    val r = Clustering.cluster(ids, ds)
    assertEquals(r.clusters.size, ids.size)
    assert(r.clusters.forall(_.members.size == 1))
  }

  test("transitive closure cannot join two ORCIDs: the weaker link is blocked and reported") {
    // m0 is Orcid A, m2 is Orcid B, and the name links chain m0-m1-m2.
    val ds = Vector(
      anchor(0, OrcidA),
      anchor(2, OrcidB),
      pair(0, 1, MatchOutcome.Accepted, 0.99),
      pair(1, 2, MatchOutcome.Accepted, 0.95)
    )
    val r = Clustering.cluster(ids, ds)
    assertEquals(r.blocked.map(_.candidate.candidateId), Vector(ds(3).candidate.candidateId))
    r.clusters.foreach(c => assert(c.orcid.size <= 1))
    val a = r.clusters.find(_.orcid.contains(OrcidA)).get
    val b = r.clusters.find(_.orcid.contains(OrcidB)).get
    assertEquals(a.members.toSet, Set(ids(0), ids(1)))
    assertEquals(b.members, Vector(ids(2)))
    // The blocked decision is turned into a conflict before emission.
    val guarded = EntityResolution.guard(ds, r)
    assertEquals(guarded(3).outcome, MatchOutcome.Conflict)
    assertEquals(guarded(3).reasons.head, "transitive_orcid_conflict")
    assertEquals(guarded(2).outcome, MatchOutcome.Accepted)
  }

  test("two mentions anchored to the same ORCID land in one cluster") {
    val r = Clustering.cluster(ids, Vector(anchor(0, OrcidA), anchor(3, OrcidA)))
    val c = r.clusters.find(_.orcid.contains(OrcidA)).get
    assertEquals(c.members.toSet, Set(ids(0), ids(3)))
    assertEquals(r.blocked, Vector.empty)
  }

  test("clusterKey is the smallest mention ID and is independent of the input order") {
    val ds = Vector(
      pair(0, 1, MatchOutcome.Accepted),
      pair(1, 2, MatchOutcome.Accepted),
      pair(3, 4, MatchOutcome.Accepted)
    )
    val a = Clustering.cluster(ids, ds)
    val b = Clustering.cluster(ids.reverse, ds.reverse)
    assertEquals(a.clusters, b.clusters)
    a.clusters.foreach(c => assertEquals(c.clusterKey, c.members.min(using PairOrder.ordering)))
    val key = a.clusters.find(_.members.contains(ids(0))).get.clusterKey
    assertEquals(key, Vector(ids(0), ids(1), ids(2)).min(using PairOrder.ordering))
  }

  test("cluster confidence is the weakest accepted link, a singleton makes no claim") {
    val r = Clustering.cluster(
      ids,
      Vector(pair(0, 1, MatchOutcome.Accepted, 0.97), pair(1, 2, MatchOutcome.Accepted, 0.93))
    )
    assertEquals(r.clusters.find(_.members.contains(ids(0))).get.confidence, 0.93)
    assertEquals(r.clusters.find(_.members == Vector(ids(5))).get.confidence, 1.0)
  }

  test("researcher IDs: the ORCID when anchored, otherwise researcher:sc:v1 of the clusterKey") {
    val cl = Cluster(Vector(ids(0)), Some(OrcidA), 0.99)
    assertEquals(ResearcherId.fromOrcid(OrcidA), Right(s"researcher:orcid:$OrcidA"))
    val sc =
      ResearcherId.scholarChain(Cluster(Vector(ids(1), ids(2)), None, 0.9).clusterKey).toOption.get
    assert(sc.startsWith("researcher:sc:v1:"))
    // Stable under a different order of the members: the key is the minimum.
    assertEquals(
      Cluster(ids.take(3).reverse.sorted(using PairOrder.ordering), None, 0.9).clusterKey,
      ids.take(3).min(using PairOrder.ordering)
    )
    assertEquals(cl.clusterKey, ids(0))
  }
