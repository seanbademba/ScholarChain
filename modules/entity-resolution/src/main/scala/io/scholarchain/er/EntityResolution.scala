package io.scholarchain.er

import java.nio.charset.StandardCharsets
import java.nio.file.{Files, Path, Paths}

import scala.collection.immutable.SortedMap

import io.scholarchain.core.*

/** Arguments of one entity-resolution run.
  *
  * @param inputRoot
  *   root of the persisted Hadoop datasets
  * @param inputRunToken
  *   path token (`v1-<hex>`) of the input Hadoop run
  * @param outputRoot
  *   root under which the ER datasets and run manifest are written
  * @param nonce
  *   run nonce; part of the run ID
  * @param createdAt
  *   deterministic creation time; defaults to the input run manifest's `createdAt`. The wall clock
  *   is never read.
  */
final case class ErArgs(
    inputRoot: String,
    inputRunToken: String,
    outputRoot: String,
    nonce: String = "er-run",
    createdAt: Option[String] = None,
    policyFile: Option[String] = None
)

final case class ErRunResult(
    manifest: RunManifest,
    outputToken: String,
    inputs: ErInputs,
    policy: ErPolicy,
    decisions: Vector[MatchDecision],
    researchers: Vector[CanonicalResearcher],
    authorships: Vector[AuthorshipRecord],
    resolved: Resolved,
    clusters: ClusterResult,
    counters: ujson.Obj
)

/** The entity-resolution stage: read the Hadoop datasets, decide, cluster and persist.
  *
  * Data flow: `match-candidates`, `author-mentions`, `publication-teams`, `normalized-works` (JSON
  * Lines, run-level `_SUCCESS` required) go to features and the versioned policy, then to
  * `match-decisions`; accepted decisions go through guarded transitive closure to
  * `canonical-researchers` and `authorships`.
  */
object EntityResolution:

  /** Code version recorded in the run manifest and on every output record. */
  val CodeVersion = "scholarchain-entity-resolution/1.0.0-phase5"
  val Stage = "entity-resolution"

  private def v[A](x: Validated[A]): Either[String, A] = x.left.map(_.mkString("; "))

  private def ordered[A](xs: Vector[A])(key: A => String): Vector[A] =
    xs.sortBy(key)(using PairOrder.ordering)

  def run(
      args: ErArgs,
      cfg: LoadedConfig,
      adjudicator: Adjudicator = OfflineAbstainAdjudicator
  ): Either[String, ErRunResult] =
    val in = Paths.get(args.inputRoot)
    val out = Paths.get(args.outputRoot)
    val token = args.inputRunToken
    // In-memory adjudication cache for this run (key: input hash, prompt, model, policy version).
    val adj = new CachingAdjudicator(adjudicator)
    for
      pf <- PolicyFile.load(args.policyFile)
      policy = ErPolicy.fromConfig(cfg.config.er, pf)
      mf <- ErIo.readRunManifest(in, token)
      (inManifest, inManifestSha) = mf
      cands <- ErIo.readDataset[MatchCandidate](in, DatasetContracts.matchCandidates, token)
      mentions <- ErIo.readDataset[AuthorMention](in, DatasetContracts.authorMentions, token)
      teams <- ErIo.readDataset[PublicationTeam](in, DatasetContracts.publicationTeams, token)
      works <- ErIo.readDataset[WorkRecord](in, DatasetContracts.normalizedWorks, token)
      snapshots = cands.snapshots ++ mentions.snapshots ++ teams.snapshots ++ works.snapshots
      snapshot <-
        if snapshots.size == 1 then Right(snapshots.head)
        else Left(s"inputs span several snapshots: ${snapshots.toList.sorted.mkString(",")}")
      snapshotInputs = Vector(
        InputSnapshot("match-candidates", snapshot, cands.checksum),
        InputSnapshot("author-mentions", snapshot, mentions.checksum),
        InputSnapshot("publication-teams", snapshot, teams.checksum),
        InputSnapshot("normalized-works", snapshot, works.checksum),
        InputSnapshot("hadoop-run-manifest", snapshot, inManifestSha),
        // The policy file's hash is a run input: a changed policy gives a different run ID.
        InputSnapshot("er-policy", pf.fileVersion, pf.sha256)
      )
      createdAt = args.createdAt.getOrElse(inManifest.createdAt)
      manifest <- v(
        RunManifest.create(
          Stage,
          CodeVersion,
          cfg.configHash,
          args.nonce,
          snapshotInputs,
          createdAt
        )
      )
      outToken <- v(RunId.pathToken(manifest.runId))
      decDir <- ErIo.outputDir(out, DatasetContracts.matchDecisions, outToken)
      resDir <- ErIo.outputDir(out, DatasetContracts.canonicalResearchers, outToken)
      autDir <- ErIo.outputDir(out, DatasetContracts.authorships, outToken)
      manDir = ErIo.manifestDir(out, outToken)
      // R2: no stale part or marker of an earlier run with this token survives.
      _ = List(decDir, resDir, autDir, manDir).foreach(ErIo.clearRunDir)
      // The manifest is persisted BEFORE any decision is built.
      _ = ErIo.writeLines(manDir.resolve("manifest.json"), Vector(Codec.write(manifest)))
      inputs = ErInputs(cands.records, mentions.records, teams.records, works.records)
      resolved = Resolver.decideAll(inputs, policy, adj, useOrcid = true)
      (clusters, final0) = resolveClusters(inputs, resolved.decisions)
      decisions <- sequence(final0.map(toDecision(manifest, snapshot, policy, _)))
      researchers <- sequence(buildResearchers(inputs, clusters, manifest, snapshot, policy))
      authorships <- sequence(buildAuthorships(inputs, researchers, clusters, manifest, snapshot))
      _ <- checkAll(researchers)(CanonicalResearcher.validate)
      _ <- checkAll(authorships)(AuthorshipRecord.validate)
      counters = countersOf(resolved, final0, clusters, researchers, authorships, inManifest)
      _ = counters("policyFileVersion") = pf.fileVersion
      _ = counters("policyFileSha256") = pf.sha256
      _ = counters("adjudicationCacheHits") = adj.hits
      _ = counters("adjudicationCacheMisses") = adj.misses
    yield
      val sortedDec = decisions.sortBy(d => (d.sourceId, d.targetId))(using
        Ordering.Tuple2(PairOrder.ordering, PairOrder.ordering)
      )
      val sortedRes = ordered(researchers)(_.researcherId)
      val sortedAut = authorships.sortBy(a => (a.workId, a.mentionId))(using
        Ordering.Tuple2(PairOrder.ordering, PairOrder.ordering)
      )
      ErIo.writeLines(decDir.resolve("part-00000.jsonl"), sortedDec.map(Codec.write(_)))
      ErIo.writeLines(resDir.resolve("part-00000.jsonl"), sortedRes.map(Codec.write(_)))
      ErIo.writeLines(autDir.resolve("part-00000.jsonl"), sortedAut.map(Codec.write(_)))
      ErIo.writeLines(
        manDir.resolve("counters.json"),
        Vector(ujson.write(counters, indent = 2))
      )
      // R1: dataset markers after all data, the run-level marker last of all.
      List(decDir, resDir, autDir).foreach(ErIo.writeMarker)
      ErIo.writeMarker(manDir)
      ErRunResult(
        manifest,
        outToken,
        inputs,
        policy,
        sortedDec,
        sortedRes,
        sortedAut,
        resolved,
        clusters,
        counters
      )

  private def sequence[A](xs: Vector[Validated[A]]): Either[String, Vector[A]] =
    xs.collectFirst { case Left(e) => e.mkString("; ") } match
      case Some(e) => Left(e)
      case None => Right(xs.map(_.toOption.get))

  private def checkAll[A](xs: Vector[A])(f: A => List[ValidationError]): Either[String, Unit] =
    xs.flatMap(f).headOption.fold(Right(()))(e => Left(e.toString))

  /** Cluster the accepted decisions and apply the ORCID merge guard. Every mention's own valid
    * ORCID seeds its component (E1), so no cluster can hold two distinct ORCIDs.
    */
  def resolveClusters(
      inputs: ErInputs,
      decisions: Vector[Decided]
  ): (ClusterResult, Vector[Decided]) =
    val mentionIds = ordered(inputs.mentions.map(_.mentionId))(identity)
    val orcids = inputs.mentions.flatMap(m => m.orcid.map(m.mentionId -> _)).toMap
    val clusters = Clustering.cluster(mentionIds, decisions, orcids)
    (clusters, guard(decisions, clusters))

  /** Accepted decisions that the ORCID merge guard refused become conflicts. */
  def guard(decisions: Vector[Decided], clusters: ClusterResult): Vector[Decided] =
    val blocked = clusters.blocked.map(_.candidate.candidateId).toSet
    decisions.map { d =>
      if blocked.contains(d.candidate.candidateId) then
        d.copy(
          outcome = MatchOutcome.Conflict,
          reasons = "transitive_orcid_conflict" +: d.reasons,
          rules = d.rules :+ "guard:one-orcid-per-cluster"
        )
      else d
    }

  private def toDecision(
      manifest: RunManifest,
      snapshot: String,
      policy: ErPolicy,
      d: Decided
  ): Validated[MatchDecision] =
    MatchDecision.forRun(
      manifest,
      d.candidate.leftId,
      d.candidate.rightId,
      d.features,
      d.rules,
      d.outcome,
      d.confidence,
      d.reasons,
      policy.version,
      d.modelVersion,
      Provenance(
        "derived",
        d.candidate.candidateId,
        snapshot,
        manifest.runId,
        CodeVersion,
        SchemaVersions.MatchDecision.current
      )
    )

  private def researcherIdOf(c: Cluster): Validated[String] =
    c.orcid match
      case Some(o) => ResearcherId.fromOrcid(o)
      case None => ResearcherId.scholarChain(c.clusterKey)

  private def buildResearchers(
      inputs: ErInputs,
      clusters: ClusterResult,
      manifest: RunManifest,
      snapshot: String,
      policy: ErPolicy
  ): Vector[Validated[CanonicalResearcher]] =
    val byId = inputs.mentions.map(m => m.mentionId -> m).toMap
    clusters.clusters.map { c =>
      researcherIdOf(c).map { rid =>
        val ms = c.members.map(byId)
        val names = ms.map(_.rawName)
        val display = names
          .groupBy(identity)
          .toVector
          .sortBy((n, xs) => (-xs.size, n))(using
            Ordering.Tuple2(Ordering.Int, PairOrder.ordering)
          )
          .head
          ._1
        CanonicalResearcher(
          rid,
          display,
          c.orcid,
          names.distinct.sorted(using PairOrder.ordering),
          ms.flatMap(_.institutionId).distinct.sorted(using PairOrder.ordering),
          ms.size.toLong,
          policy.version,
          c.confidence,
          Provenance(
            "derived",
            c.clusterKey,
            snapshot,
            manifest.runId,
            CodeVersion,
            SchemaVersions.CanonicalResearcher.current
          )
        )
      }
    }

  private def buildAuthorships(
      inputs: ErInputs,
      researchers: Vector[CanonicalResearcher],
      clusters: ClusterResult,
      manifest: RunManifest,
      snapshot: String
  ): Vector[Validated[AuthorshipRecord]] =
    val ridOfMention: Map[String, String] = clusters.clusters
      .zip(researchers)
      .flatMap((c, r) => c.members.map(_ -> r.researcherId))
      .toMap
    val years = inputs.teams.map(t => t.workId -> t.year).toMap
    inputs.mentions.map { m =>
      Right(
        AuthorshipRecord(
          m.workId,
          ridOfMention(m.mentionId),
          m.mentionId,
          m.position,
          years.getOrElse(m.workId, None),
          clusters.mentionConfidence.getOrElse(m.mentionId, 1.0),
          Provenance(
            "derived",
            m.mentionId,
            snapshot,
            manifest.runId,
            CodeVersion,
            SchemaVersions.Authorship.current
          )
        )
      )
    }

  private def countersOf(
      resolved: Resolved,
      finalDecisions: Vector[Decided],
      clusters: ClusterResult,
      researchers: Vector[CanonicalResearcher],
      authorships: Vector[AuthorshipRecord],
      inManifest: RunManifest
  ): ujson.Obj =
    def countBy[A](xs: Vector[A])(k: A => String): ujson.Obj =
      ujson.Obj.from(
        xs.groupBy(k)
          .toVector
          .sortBy(_._1)
          .map((key, vs) => key -> (ujson.Num(vs.size): ujson.Value))
      )
    val abstained = finalDecisions.count(_.reasons.contains(AdjudicationSchema.ReasonAbstained))
    ujson.Obj(
      "inputRunId" -> inManifest.runId,
      "candidatesIn" -> (resolved.decisions.size + resolved.duplicateCandidates),
      "duplicateCandidatesDropped" -> resolved.duplicateCandidates,
      "decisions" -> finalDecisions.size,
      "decisionsByOutcome" -> countBy(finalDecisions)(_.outcome.wire),
      "decisionsByKindAndOutcome" -> countBy(finalDecisions)(d =>
        s"${d.candidate.kind.wire}/${d.outcome.wire}"
      ),
      "adjudicated" -> resolved.adjudicated,
      "adjudicationBudgetExhausted" -> resolved.adjudicationSkipped,
      "llmAbstained" -> abstained,
      "blockedOrcidMerges" -> clusters.blocked.size,
      "clusters" -> clusters.clusters.size,
      "clustersWithMerges" -> clusters.clusters.count(_.members.size > 1),
      "researchersOrcid" -> researchers.count(_.orcid.isDefined),
      "researchersSc" -> researchers.count(_.orcid.isEmpty),
      "authorships" -> authorships.size,
      "cappedPairs" -> resolved.blocks.map(_.capped).sum,
      "largestBlocks" -> ujson.Arr.from(
        resolved.blocks
          .take(10)
          .map(b =>
            ujson.Obj(
              "blockingKey" -> b.blockingKey,
              "blockSize" -> b.blockSize,
              "pairs" -> b.pairs,
              "capped" -> b.capped
            )
          )
      )
    )

  /** The feature map type used in decisions, exposed for tests. */
  type Features = SortedMap[String, Double]

  def readText(p: Path): String = new String(Files.readAllBytes(p), StandardCharsets.UTF_8)
