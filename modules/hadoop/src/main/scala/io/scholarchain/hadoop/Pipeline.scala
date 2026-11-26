package io.scholarchain.hadoop

import java.io.{BufferedReader, InputStreamReader}
import java.security.MessageDigest

import scala.collection.mutable
import scala.jdk.CollectionConverters.*

import org.apache.hadoop.conf.{Configuration, Configured}
import org.apache.hadoop.fs.{FileSystem, Path}
import org.apache.hadoop.io.{NullWritable, Text}
import org.apache.hadoop.mapreduce.{InputFormat, Job, Mapper}
import org.apache.hadoop.mapreduce.lib.input.{FileInputFormat, MultipleInputs, TextInputFormat}
import org.apache.hadoop.mapreduce.lib.output.{
  FileOutputFormat,
  LazyOutputFormat,
  MultipleOutputs,
  TextOutputFormat
}
import org.apache.hadoop.util.{Tool, ToolRunner}

import io.scholarchain.core.*

/** Job arguments. The output root is optional: the default is the configured `pipeline.data-root`
  * (or `s3://<bucket>/<base-prefix>`).
  */
final case class PipelineArgs(
    dblp: Option[String] = None,
    crossref: Option[String] = None,
    openAlexWorks: Option[String] = None,
    openAlexAuthors: Option[String] = None,
    orcidIds: Option[String] = None,
    snapshot: String = "",
    nonce: String = "run-1",
    outputRoot: Option[String] = None,
    reducers: Option[Int] = None,
    dblpEncoding: String = JobParams.DefaultEncoding,
    maxRecordBytes: Int = JobParams.DefaultMaxRecordBytes,
    createdAt: Option[String] = None
)

/** Largest values seen in the outputs. */
final case class RunStats(
    maxTeamSize: Int,
    largestPairExpansion: Long,
    largestBlock: Map[String, Int],
    recordCounts: Map[String, Long]
)

final case class PipelineResult(
    manifest: RunManifest,
    runToken: String,
    root: String,
    jobs: List[(String, Map[String, Long])],
    files: Map[String, List[String]],
    stats: RunStats
):
  /** Counters summed over the jobs. */
  def totals: Map[String, Long] =
    jobs.flatMap(_._2).groupMapReduce(_._1)(_._2)(_ + _)

/** The Hadoop ingestion pipeline: three MapReduce jobs.
  *
  * {{{
  *  job 1 normalize   DBLP XML / Crossref / OpenAlex works / OpenAlex authors
  *                    map:    source record -> (dataset|source|key, JSON)
  *                    reduce: de-duplicate, count duplicates/conflicts; works also write
  *                            author-mentions and publication-teams
  *                    out:    normalized-works, author-mentions, publication-teams, venues,
  *                            institutions, topics, rejects
  *  job 2 pairs       publication-teams (all sources)
  *                    map:    team -> one record per author pair (oversize teams -> reject)
  *                    reduce: de-duplicate pairs
  *                    out:    coauthor-pairs, rejects
  *  job 3 blocking    normalized-works + author-mentions + ORCID iD list
  *                    map:    (blocking type|blocking key, member)
  *                    reduce: bounded blocks -> MatchCandidate records, oversize blocks -> rejects
  *                    out:    match-candidates, rejects
  * }}}
  *
  * Every job writes into a staging directory, and after the job succeeds the driver renames the
  * part files into the DatasetContract layout (`<root>/<zone>/<dataset>/v<N>/source=<s>/snapshot=
  * <s>/run=<token>/part-<job>-r-NNNNN.jsonl`). The run token comes from the run ID, so an output
  * path holds both the run and the dataset snapshot; a rerun with the same manifest rewrites the
  * same paths.
  */
object Pipeline:

  def run(
      hconf: Configuration,
      cfg: LoadedConfig,
      a: PipelineArgs,
      afterJob: String => Option[String] = _ => None
  ): Either[String, PipelineResult] =
    for
      root <- a.outputRoot
        .map(Right(_))
        .getOrElse(cfg.config.dataRoot.left.map(Rejects.describe))
      _ <- Either.cond(a.snapshot.nonEmpty, (), "--snapshot is required")
      _ <- Either.cond(
        List(a.dblp, a.crossref, a.openAlexWorks, a.openAlexAuthors, a.orcidIds)
          .exists(_.isDefined),
        (),
        "at least one input is required"
      )
      inputs = collectInputs(a)
      snapshots = inputs.map((ds, path) => InputSnapshot(ds, a.snapshot, checksumOf(hconf, path)))
      createdAt = a.createdAt.getOrElse(
        java.time.Instant.now().toString.replaceAll("\\.\\d+Z$", "Z")
      )
      manifest <- RunManifest
        .create(
          "hadoop-ingest",
          HadoopVersion.Code,
          cfg.configHash,
          a.nonce,
          snapshots.toVector,
          createdAt
        )
        .left
        .map(Rejects.describe)
      token <- DatasetContracts.runToken(manifest.runId).left.map(Rejects.describe)
      pc = cfg.config.pipeline
      params = JobParams(
        manifest.runId,
        a.snapshot,
        HadoopVersion.Code,
        pc.maxTeamSize,
        pc.maxBlockSize,
        a.dblpEncoding,
        a.maxRecordBytes
      )
      reducers = a.reducers.getOrElse(math.max(1, pc.parallelism))
      result <- execute(
        hconf,
        root,
        a,
        manifest,
        token,
        params,
        reducers,
        pc.maxInputRecords,
        afterJob
      )
    yield result

  private def collectInputs(a: PipelineArgs): List[(String, String)] =
    List(
      a.dblp.map("dblp" -> _),
      a.crossref.map("crossref" -> _),
      a.openAlexWorks.map("openalex" -> _),
      a.openAlexAuthors.map("openalex-authors" -> _),
      a.orcidIds.map("orcid" -> _)
    ).flatten

  /** SHA-256 of a file, or of the sorted `name:sha256` lines of a directory's files. */
  private[hadoop] def checksumOf(conf: Configuration, pathStr: String): String =
    val path = new Path(pathStr)
    val fs = path.getFileSystem(conf)
    def fileSha(p: Path): String =
      val md = MessageDigest.getInstance("SHA-256")
      val in = fs.open(p)
      try
        val buf = new Array[Byte](1 << 16)
        var n = in.read(buf)
        while n >= 0 do
          md.update(buf, 0, n)
          n = in.read(buf)
      finally in.close()
      md.digest().map(b => f"${b & 0xff}%02x").mkString
    if fs.getFileStatus(path).isDirectory then
      val files = fs.listStatus(path).filter(_.isFile).map(_.getPath).sortBy(_.getName)
      val lines = files.map(f => s"${f.getName}:${fileSha(f)}").mkString("\n")
      Hashing.sha256Hex(lines.getBytes(Bytes.Utf8))
    else fileSha(path)

  private def execute(
      hconf: Configuration,
      root: String,
      a: PipelineArgs,
      manifest: RunManifest,
      token: String,
      p: JobParams,
      reducers: Int,
      maxInputRecords: Long,
      afterJob: String => Option[String]
  ): Either[String, PipelineResult] =
    val rootPath = new Path(root)
    val fs = rootPath.getFileSystem(hconf)
    val staging = new Path(rootPath, s"_staging/$token")
    fs.delete(staging, true)
    // R1/R2: before any job, remove every part and marker of an earlier attempt of this run token
    clearStaleRun(fs, rootPath, token)
    val jobs = mutable.ListBuffer.empty[(String, Map[String, Long])]
    val files = mutable.LinkedHashMap.empty[String, List[String]]
    var runStats = StatsPart()
    var rawRecords = 0L

    def recordFiles(promoted: List[Path]): Unit =
      promoted.foreach { f =>
        val rel = f.toUri.getPath.stripPrefix(rootPath.toUri.getPath).stripPrefix("/")
        val ds = rel.split('/')(1)
        files.update(ds, (files.getOrElse(ds, Nil) :+ rel).sorted)
      }

    def stage(name: String, tag: String, configure: Job => Unit): Either[String, Unit] =
      val out = new Path(staging, tag)
      val job = newJob(hconf, s"scholarchain-$name-${token.take(12)}", p, tag, reducers)
      configure(job)
      FileOutputFormat.setOutputPath(job, out)
      if !job.waitForCompletion(false) then Left(s"job $name failed")
      else
        val counters = job.getCounters
          .getGroup(Ctr.Group)
          .iterator()
          .asScala
          .map(c => c.getName -> c.getValue)
          .toMap
        val incoming = name match
          case "normalize" => counters.getOrElse(Ctr.Input, 0L)
          case "blocking" => counters.getOrElse(Ctr.RawOrcid, 0L)
          case _ => 0L
        if incoming > maxInputRecords - rawRecords then
          fs.delete(staging, true)
          clearStaleRun(fs, rootPath, token)
          Left(
            s"raw input exceeds pipeline.max-input-records limit of $maxInputRecords during $name"
          )
        else
          rawRecords += incoming
          jobs += ((name, counters))
          // O(reducers): one small stats file per reducer task, never the datasets
          runStats = runStats.merge(readStats(fs, out))
          recordFiles(promoteParts(fs, out, rootPath))
          afterJob(name).toLeft(())

    val r = for
      _ <-
        if List(a.dblp, a.crossref, a.openAlexWorks, a.openAlexAuthors).exists(_.isDefined) then
          stage("normalize", "j1", job => configureNormalize(job, a))
        else Right(())
      teams = glob(rootPath, DatasetContracts.publicationTeams, p, token)
      _ <-
        if fs.globStatus(teams).nonEmpty then
          stage("pairs", "j2", job => configurePairs(job, teams))
        else Right(())
      works = glob(rootPath, DatasetContracts.normalizedWorks, p, token)
      mentions = glob(rootPath, DatasetContracts.authorMentions, p, token)
      _ <-
        if fs.globStatus(works).nonEmpty || a.orcidIds.isDefined then
          stage("blocking", "j3", job => configureBlocking(job, fs, works, mentions, a.orcidIds))
        else Right(())
    yield ()
    r.flatMap { _ =>
      fs.delete(staging, true)
      val stats = RunStats(
        runStats.maxTeamSize,
        Pairs.expansionCount(runStats.maxTeamSize),
        runStats.largestBlock,
        runStats.records
      )
      val result = PipelineResult(manifest, token, root, jobs.toList, files.toMap, stats)
      // R1: dataset markers only now, after every job succeeded and every part is promoted
      markRunDirs(fs, rootPath, files.values.flatten.toList)
      writeManifest(fs, rootPath, token, result)
      // the run-level marker is written LAST of all
      fs.create(new Path(manifestDir(rootPath, token), SuccessMarker), true).close()
      Right(result)
    }

  private def glob(root: Path, c: DatasetContract, p: JobParams, token: String): Path =
    // `*` is not a SafeToken character, so the contract's own `directory` cannot build this glob.
    new Path(
      s"${root.toString}/${c.zone}/${c.name}/v${c.schemaVersion}/source=*/snapshot=${p.snapshot}/run=$token/${c.fileGlob}"
    )

  private def newJob(
      hconf: Configuration,
      name: String,
      p: JobParams,
      tag: String,
      reducers: Int
  ): Job =
    val conf = new Configuration(hconf)
    p.writeTo(conf)
    conf.set(Tasks.JobTag, tag)
    // Intermediate (map output) compression.
    conf.setBoolean("mapreduce.map.output.compress", true)
    conf.set("mapreduce.map.output.compress.codec", "org.apache.hadoop.io.compress.DefaultCodec")
    conf.setInt("mapreduce.job.counters.max", 2000)
    val job = Job.getInstance(conf, name)
    job.setJarByClass(classOf[DedupReducer])
    job.setMapOutputKeyClass(classOf[Text])
    job.setMapOutputValueClass(classOf[Text])
    job.setOutputKeyClass(classOf[NullWritable])
    job.setOutputValueClass(classOf[Text])
    job.setPartitionerClass(classOf[StablePartitioner])
    job.setNumReduceTasks(reducers)
    LazyOutputFormat.setOutputFormatClass(job, classOf[JsonlOutputFormat])
    MultipleOutputs.addNamedOutput(
      job,
      "jsonl",
      classOf[JsonlOutputFormat],
      classOf[NullWritable],
      classOf[Text]
    )
    // per-reducer aggregates (see StatsPart); plain text, so never promoted as a dataset part
    MultipleOutputs.addNamedOutput(
      job,
      "stats",
      classOf[TextOutputFormat[NullWritable, Text]],
      classOf[NullWritable],
      classOf[Text]
    )
    job

  private def configureNormalize(job: Job, a: PipelineArgs): Unit =
    job.setReducerClass(classOf[DedupReducer])
    def add(
        path: Option[String],
        fmt: Class[? <: InputFormat[?, ?]],
        m: Class[? <: Mapper[?, ?, ?, ?]]
    ): Unit =
      path.foreach(pa => MultipleInputs.addInputPath(job, new Path(pa), fmt, m))
    add(a.dblp, classOf[DblpXmlInputFormat], classOf[DblpMapper])
    add(a.crossref, classOf[TextInputFormat], classOf[CrossrefMapper])
    add(a.openAlexWorks, classOf[TextInputFormat], classOf[OpenAlexWorksMapper])
    add(a.openAlexAuthors, classOf[TextInputFormat], classOf[OpenAlexAuthorsMapper])

  private def configurePairs(job: Job, teams: Path): Unit =
    job.setMapperClass(classOf[PairMapper])
    job.setReducerClass(classOf[DedupReducer])
    job.setInputFormatClass(classOf[TextInputFormat])
    FileInputFormat.addInputPath(job, teams)

  private def configureBlocking(
      job: Job,
      fs: FileSystem,
      works: Path,
      mentions: Path,
      orcid: Option[String]
  ): Unit =
    job.setReducerClass(classOf[BlockReducer])
    if fs.globStatus(works).nonEmpty then
      MultipleInputs.addInputPath(job, works, classOf[TextInputFormat], classOf[WorkBlockMapper])
    if fs.globStatus(mentions).nonEmpty then
      MultipleInputs.addInputPath(
        job,
        mentions,
        classOf[TextInputFormat],
        classOf[MentionBlockMapper]
      )
    orcid.foreach(o =>
      MultipleInputs.addInputPath(
        job,
        new Path(o),
        classOf[TextInputFormat],
        classOf[OrcidBlockMapper]
      )
    )

  /** Name of the completion marker in a dataset run directory. */
  val SuccessMarker = "_SUCCESS"

  /** The datasets this pipeline can produce. Guarded by the PipelineSuite R6 test: every dataset
    * the pipeline writes must be listed here, or stale parts of a rerun would survive.
    */
  private[hadoop] val Produced: List[DatasetContract] = List(
    DatasetContracts.normalizedWorks,
    DatasetContracts.authorMentions,
    DatasetContracts.publicationTeams,
    DatasetContracts.coauthorPairs,
    DatasetContracts.rejects,
    DatasetContracts.venues,
    DatasetContracts.institutions,
    DatasetContracts.topics,
    DatasetContracts.matchCandidates
  )

  private def manifestDir(root: Path, token: String): String =
    DatasetContracts.runManifests
      .directory(root.toString, Map("run" -> token))
      .fold(e => throw new IllegalStateException(Rejects.describe(e)), identity)

  /** R2: every `source=*`/`snapshot=*`/`run=<token>` directory of every dataset this pipeline
    * produces, whatever source or snapshot, found by listing. Only directories named exactly
    * `run=<token>` are returned, so other runs are never touched.
    */
  private[hadoop] def runDirsOf(fs: FileSystem, root: Path, token: String): List[Path] =
    def subdirs(p: Path, prefix: String): List[Path] =
      if !fs.exists(p) then Nil
      else
        fs.listStatus(p)
          .filter(s => s.isDirectory && s.getPath.getName.startsWith(prefix))
          .map(_.getPath)
          .sortBy(_.toString)
          .toList
    Produced.flatMap { c =>
      val base = new Path(root, s"${c.zone}/${c.name}/v${c.schemaVersion}")
      for
        src <- subdirs(base, "source=")
        snap <- subdirs(src, "snapshot=")
        run <- subdirs(snap, "run=").filter(_.getName == s"run=$token")
      yield run
    }

  /** R1/R2: delete every part and `_SUCCESS` in all run directories of this token, and the
    * run-level marker, before the first job.
    */
  private[hadoop] def clearStaleRun(fs: FileSystem, root: Path, token: String): Unit =
    runDirsOf(fs, root, token).foreach { dir =>
      fs.listStatus(dir)
        .filter(_.isFile)
        .map(_.getPath)
        .filter(f =>
          f.getName == SuccessMarker ||
            (f.getName.startsWith("part-") && f.getName.endsWith(".jsonl"))
        )
        .foreach(f => fs.delete(f, false))
    }
    fs.delete(new Path(manifestDir(root, token), SuccessMarker), false)

  /** R1: the dataset `_SUCCESS` markers, written once at the end of the pipeline. */
  private[hadoop] def markRunDirs(fs: FileSystem, root: Path, rels: List[String]): Unit =
    rels.map(r => new Path(root, r).getParent).distinct.foreach { dir =>
      fs.create(new Path(dir, SuccessMarker), true).close()
    }

  /** Promote a job's `.jsonl` part files into the final layout. Returns the final part paths.
    *
    * Rerun safety: for every dataset run directory the job writes into, the job's own earlier
    * `part-<tag>-*` files (`<tag>` is the staging directory name, `j1`..`j3`) are deleted first.
    * Parts of other jobs sharing the directory (the `rejects` dataset is written by all three jobs)
    * are untouched. NO marker is written here (R1): dataset `_SUCCESS` markers are written only at
    * the end of the pipeline by [[markRunDirs]], after the last job, and the run-level `_SUCCESS`
    * in the `run-manifests/run=<token>` directory is written last of all, after the manifest.
    *
    * Downstream readers MUST require the run-level `_SUCCESS` (and the dataset `_SUCCESS`) and
    * treat a run without it as incomplete. A failed run leaves no marker anywhere. On S3 (S3A) a
    * rename is copy plus delete and not atomic, so an interrupted promote can leave some parts in
    * place; without markers the run is incomplete by definition, and the rerun clears and rewrites
    * it. `_SUCCESS` does not match the dataset `fileGlob` (`part-*.jsonl`).
    */
  private[hadoop] def promoteParts(fs: FileSystem, stagingDir: Path, root: Path): List[Path] =
    val plan = planPromotion(fs, stagingDir, root)
    clearRunDirs(fs, stagingDir.getName, plan)
    movePromotion(fs, plan)

  /** (staged file, destination) for each `.jsonl` part under `stagingDir`, sorted. */
  private[hadoop] def planPromotion(
      fs: FileSystem,
      stagingDir: Path,
      root: Path
  ): List[(Path, Path)] =
    val base = fs.makeQualified(stagingDir).toUri.getPath
    val it = fs.listFiles(stagingDir, true)
    val found = mutable.ListBuffer.empty[Path]
    while it.hasNext do
      val f = it.next().getPath
      if f.getName.endsWith(".jsonl") then found += f
    found.toList.sortBy(_.toString).map { f =>
      val rel = fs.makeQualified(f).toUri.getPath.stripPrefix(base).stripPrefix("/")
      (f, new Path(root, rel))
    }

  /** Step 1: delete the job's earlier parts and the marker in every destination directory. */
  private[hadoop] def clearRunDirs(fs: FileSystem, tag: String, plan: List[(Path, Path)]): Unit =
    plan.map(_._2.getParent).distinct.foreach { dir =>
      if fs.exists(dir) then
        fs.listStatus(dir)
          .filter(_.isFile)
          .map(_.getPath)
          .filter(f =>
            f.getName == SuccessMarker ||
              (f.getName.startsWith(s"part-$tag-") && f.getName.endsWith(".jsonl"))
          )
          .foreach(f => fs.delete(f, false))
    }

  /** Step 2: move the parts. */
  private[hadoop] def movePromotion(fs: FileSystem, plan: List[(Path, Path)]): List[Path] =
    plan.map { (f, dest) =>
      fs.mkdirs(dest.getParent)
      fs.delete(dest, false)
      if !fs.rename(f, dest) then throw new IllegalStateException(s"cannot move $f to $dest")
      dest
    }

  /** Step 3: the completion marker, in each directory, only after all parts are in place. */
  private[hadoop] def markSuccess(fs: FileSystem, plan: List[(Path, Path)]): Unit =
    plan.map(_._2.getParent).distinct.foreach { dir =>
      fs.create(new Path(dir, SuccessMarker), true).close()
    }

  /** Merge the per-reducer stats files of one job output (O(reducers) lines). */
  private def readStats(fs: FileSystem, jobOut: Path): StatsPart =
    val dir = new Path(jobOut, StatsPart.Dir)
    if !fs.exists(dir) then StatsPart()
    else
      fs.listStatus(dir)
        .filter(s => s.isFile && !s.getPath.getName.startsWith("."))
        .map(_.getPath)
        .sortBy(_.getName)
        .map { f =>
          val r = new BufferedReader(new InputStreamReader(fs.open(f), Bytes.Utf8))
          try StatsPart.fromJson(r.readLine())
          finally r.close()
        }
        .foldLeft(StatsPart())(_ merge _)

  private def writeManifest(fs: FileSystem, root: Path, token: String, r: PipelineResult): Unit =
    val dir = manifestDir(root, token)
    def put(name: String, text: String): Unit =
      val out = fs.create(new Path(dir, name), true)
      try out.write(text.getBytes(Bytes.Utf8))
      finally out.close()
    put("manifest.json", Codec.write(r.manifest))
    val counters = ujson.Obj.from(
      r.jobs.map((n, c) =>
        n -> ujson.Obj.from(c.toList.sortBy(_._1).map((k, v) => k -> ujson.Num(v.toDouble)))
      )
    )
    val stats = ujson.Obj(
      "maxTeamSize" -> r.stats.maxTeamSize,
      "largestPairExpansion" -> r.stats.largestPairExpansion.toDouble,
      "largestBlock" -> ujson.Obj.from(
        r.stats.largestBlock.toList.sortBy(_._1).map((k, v) => k -> ujson.Num(v))
      ),
      "recordCounts" -> ujson.Obj.from(
        r.stats.recordCounts.toList.sortBy(_._1).map((k, v) => k -> ujson.Num(v.toDouble))
      )
    )
    put(
      "counters.json",
      ujson.write(
        ujson.Obj("runId" -> r.manifest.runId, "jobs" -> counters, "stats" -> stats),
        indent = 2
      )
    )

/** Command line driver (usable with `hadoop jar` or `yarn jar`).
  *
  * {{{
  *  --dblp P --crossref P --openalex-works P --openalex-authors P --orcid-ids P
  *  --snapshot ID --nonce N [--output-root URI] [--reducers N] [--dblp-encoding CS]
  *  [--max-record-bytes N] [--created-at ISO-8601]
  * }}}
  *
  * Configuration comes from `ConfigLoader` (environment `SCHOLARCHAIN_*`, system properties
  * `scholarchain.*`, profile file).
  */
final class PipelineTool extends Configured with Tool:
  override def run(args: Array[String]): Int =
    PipelineTool.parse(args.toList) match
      case Left(msg) =>
        System.err.println(msg)
        64
      case Right(a) =>
        ConfigLoader.loadFromProcess() match
          case Left(errors) =>
            System.err.println(s"configuration error: ${Rejects.describe(errors)}")
            65
          case Right(cfg) =>
            Pipeline.run(getConf, cfg, a) match
              case Left(msg) =>
                System.err.println(s"pipeline failed: $msg")
                1
              case Right(r) =>
                println(s"run ${r.manifest.runId} complete; output ${r.root}")
                0

object PipelineTool:
  def parse(args: List[String]): Either[String, PipelineArgs] =
    @annotation.tailrec
    def go(rest: List[String], a: PipelineArgs): Either[String, PipelineArgs] = rest match
      case Nil => Right(a)
      case "--dblp" :: v :: t => go(t, a.copy(dblp = Some(v)))
      case "--crossref" :: v :: t => go(t, a.copy(crossref = Some(v)))
      case "--openalex-works" :: v :: t => go(t, a.copy(openAlexWorks = Some(v)))
      case "--openalex-authors" :: v :: t => go(t, a.copy(openAlexAuthors = Some(v)))
      case "--orcid-ids" :: v :: t => go(t, a.copy(orcidIds = Some(v)))
      case "--snapshot" :: v :: t => go(t, a.copy(snapshot = v))
      case "--nonce" :: v :: t => go(t, a.copy(nonce = v))
      case "--output-root" :: v :: t => go(t, a.copy(outputRoot = Some(v)))
      case "--reducers" :: v :: t =>
        v.toIntOption.filter(_ > 0) match
          case Some(n) => go(t, a.copy(reducers = Some(n)))
          case None => Left(s"--reducers needs a positive integer, got '$v'")
      case "--dblp-encoding" :: v :: t => go(t, a.copy(dblpEncoding = v))
      case "--max-record-bytes" :: v :: t =>
        v.toIntOption.filter(_ > 0) match
          case Some(n) => go(t, a.copy(maxRecordBytes = n))
          case None => Left(s"--max-record-bytes needs a positive integer, got '$v'")
      case "--created-at" :: v :: t => go(t, a.copy(createdAt = Some(v)))
      case other :: _ => Left(s"unknown or incomplete argument: $other")
    go(args, PipelineArgs())

  def main(args: Array[String]): Unit =
    System.exit(ToolRunner.run(new Configuration, new PipelineTool, args))
