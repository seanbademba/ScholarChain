package io.scholarchain.er

import scala.collection.mutable

import io.scholarchain.core.*

/** One resolved cluster of mentions.
  *
  * @param members
  *   mention IDs, in canonical order (never empty)
  * @param orcid
  *   the one ORCID of the cluster, when an accepted decision anchored it to one
  * @param confidence
  *   the weakest accepted link that built the cluster (1.0 for a singleton, which makes no merge
  *   claim)
  */
final case class Cluster(members: Vector[String], orcid: Option[String], confidence: Double):
  /** The stable cluster key: the smallest mention ID in canonical order. */
  def clusterKey: String = members.head

/** @param blocked
  *   accepted decisions that were NOT applied, because merging would put two ORCIDs in one cluster
  * @param mentionConfidence
  *   per mention, the strongest accepted link that applied to it (1.0 when it has none)
  */
final case class ClusterResult(
    clusters: Vector[Cluster],
    blocked: Vector[Decided],
    mentionConfidence: Map[String, Double]
)

object Clustering:

  private val OrcidPrefix = "researcher:orcid:"

  /** Transitive closure over ACCEPTED decisions only.
    *
    * Nodes are mentions and ORCID researchers. An accepted mention-to-ORCID decision anchors a
    * mention to its ORCID. Edges are applied anchors first, then pair links strongest first. An
    * edge is skipped, and reported in `blocked`, when applying it would join two components that
    * carry ORCIDs. So a cluster never holds two distinct ORCIDs, however the accepted links chain.
    * Rejected, unresolved and conflict decisions never merge anything.
    */
  def cluster(
      mentionIds: Vector[String],
      decisions: Vector[Decided],
      mentionOrcids: Map[String, String]
  ): ClusterResult =
    val parent = mutable.Map.empty[String, String]
    val orcidOf = mutable.Map.empty[String, String] // root -> ORCID researcher ID
    def find(x: String): String =
      parent.getOrElseUpdate(x, x)
      var r = x
      while parent(r) != r do r = parent(r)
      var c = x
      while parent(c) != r do
        val n = parent(c)
        parent(c) = r
        c = n
      r

    val edgeLog = mutable.ArrayBuffer.empty[(String, String, Double)]
    val blocked = mutable.ArrayBuffer.empty[Decided]
    mentionIds.foreach(find)

    // E1: every mention that carries a valid ORCID of its own starts in the component of that
    // ORCID, whether or not an anchor candidate exists. The guard below therefore sees it.
    mentionIds.sorted(using PairOrder.ordering).foreach { m =>
      mentionOrcids.get(m).filter(Orcid.hasValidChecksum).foreach { o =>
        val node = OrcidPrefix + o
        val rootOfOrcid = find(node)
        orcidOf.getOrElseUpdate(rootOfOrcid, node)
        parent(find(m)) = rootOfOrcid
      }
    }

    val accepted = decisions.filter(d =>
      d.outcome == MatchOutcome.Accepted &&
        (d.candidate.kind == MatchCandidateKind.MentionToMention ||
          d.candidate.kind == MatchCandidateKind.MentionToExternalResearcher)
    )
    def anchorRank(d: Decided): Int =
      if d.candidate.kind == MatchCandidateKind.MentionToExternalResearcher then 0 else 1
    val ordered = accepted.sortBy(d =>
      (anchorRank(d), -d.confidence, d.candidate.leftId, d.candidate.rightId)
    )(using
      Ordering.Tuple4(
        Ordering.Int,
        Ordering.Double.TotalOrdering,
        PairOrder.ordering,
        PairOrder.ordering
      )
    )
    ordered.foreach { d =>
      val a = d.candidate.leftId
      val b = d.candidate.rightId
      List(a, b).filter(_.startsWith(OrcidPrefix)).foreach(n => orcidOf.getOrElseUpdate(find(n), n))
      val ra = find(a)
      val rb = find(b)
      val oa = orcidOf.get(ra)
      val ob = orcidOf.get(rb)
      if ra == rb then edgeLog += ((a, b, d.confidence))
      else if oa.isDefined && ob.isDefined then blocked += d
      else
        parent(rb) = ra
        oa.orElse(ob).foreach(o => orcidOf(ra) = o)
        orcidOf.remove(rb)
        edgeLog += ((a, b, d.confidence))
    }

    val mentionSet = mentionIds.toSet
    val grouped = mentionIds.groupBy(find)
    val edgesByRoot = edgeLog.groupBy(e => find(e._1))
    val clusters = grouped.toVector
      .map { (root, ms) =>
        val members = ms.sorted(using PairOrder.ordering)
        val conf = edgesByRoot.get(root).map(_.map(_._3).min).getOrElse(1.0)
        Cluster(members, orcidOf.get(root).map(_.stripPrefix(OrcidPrefix)), conf)
      }
      .sortBy(_.clusterKey)(using PairOrder.ordering)

    val perMention = mutable.Map.empty[String, Double]
    edgeLog.foreach { (a, b, c) =>
      List(a, b).filter(mentionSet.contains).foreach { m =>
        perMention(m) = math.max(perMention.getOrElse(m, 0.0), c)
      }
    }
    val conf = mentionIds.map(m => m -> perMention.getOrElse(m, 1.0)).toMap
    ClusterResult(clusters, blocked.toVector, conf)
