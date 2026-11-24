package io.scholarchain.er

import java.nio.charset.StandardCharsets
import java.nio.file.{Files, Path, Paths}

import scala.jdk.CollectionConverters.*

import io.scholarchain.core.*

/** Local-file readers and writers for the persisted JSON Lines datasets. Plain `java.nio`: no
  * Hadoop and no cloud client. Readers require the run-level and dataset `_SUCCESS` markers.
  */
object ErIo:

  val Success = "_SUCCESS"

  /** Records of one dataset read for one run, with the snapshots found and a content checksum. */
  final case class DatasetRead[A](records: Vector[A], snapshots: Set[String], checksum: String)

  private def listDirs(dir: Path, prefix: String): Vector[Path] =
    if !Files.isDirectory(dir) then Vector.empty
    else
      val s = Files.list(dir)
      try
        s.iterator.asScala
          .filter(p => Files.isDirectory(p) && p.getFileName.toString.startsWith(prefix))
          .toVector
          .sortBy(_.getFileName.toString)
      finally s.close()

  private def partFiles(dir: Path): Vector[Path] =
    val s = Files.list(dir)
    try
      s.iterator.asScala
        .filter(p =>
          Files.isRegularFile(p) && p.getFileName.toString.startsWith("part-") &&
            p.getFileName.toString.endsWith(".jsonl")
        )
        .toVector
        .sortBy(_.getFileName.toString)
    finally s.close()

  /** The base directory of a dataset: `<root>/<zone>/<name>/v<schemaVersion>`. */
  def base(root: Path, c: DatasetContract): Path =
    root.resolve(c.zone).resolve(c.name).resolve(s"v${c.schemaVersion}")

  /** The run-manifest directory of a run token. */
  def manifestDir(root: Path, token: String): Path =
    base(root, DatasetContracts.runManifests).resolve(s"run=$token")

  /** Read a source-bound dataset (`source`, `snapshot`, `run` partitions) for one run. Every run
    * directory of the token must hold a dataset `_SUCCESS`, and the run-level marker must exist.
    */
  def readDataset[A](root: Path, c: DatasetContract, token: String)(using
      rc: RecordContract[A]
  ): Either[String, DatasetRead[A]] =
    val b = base(root, c)
    val runDirs = for
      src <- listDirs(b, "source=")
      snap <- listDirs(src, "snapshot=")
      run <- listDirs(snap, "run=").filter(_.getFileName.toString == s"run=$token")
    yield run
    if runDirs.isEmpty then Left(s"no run=$token partition of ${c.name} under $b")
    else
      runDirs.find(d => !Files.isRegularFile(d.resolve(Success))) match
        case Some(d) => Left(s"missing $Success in $d")
        case None =>
          val files = runDirs.flatMap(partFiles).sortBy(p => b.relativize(p).toString)
          val checksumInput = new java.io.ByteArrayOutputStream()
          val parsed = files.map { f =>
            val bytes = Files.readAllBytes(f)
            checksumInput.write(b.relativize(f).toString.getBytes(StandardCharsets.UTF_8))
            checksumInput.write(0)
            checksumInput.write(bytes)
            checksumInput.write(0)
            Codec
              .parseLines[A](new String(bytes, StandardCharsets.UTF_8))
              .left
              .map(es => s"$f: ${es.take(3).mkString("; ")}")
          }
          parsed.collectFirst { case Left(e) => e } match
            case Some(e) => Left(e)
            case None =>
              val snaps =
                runDirs.map(_.getParent.getFileName.toString.stripPrefix("snapshot=")).toSet
              Right(
                DatasetRead(
                  parsed.flatMap(_.toOption.get),
                  snaps,
                  Hashing.sha256Hex(checksumInput.toByteArray)
                )
              )

  /** Read and check the input run manifest. Requires the run-level `_SUCCESS`. */
  def readRunManifest(root: Path, token: String): Either[String, (RunManifest, String)] =
    val dir = manifestDir(root, token)
    if !Files.isRegularFile(dir.resolve(Success)) then
      Left(s"missing run-level $Success in $dir (the input run is incomplete or not finished)")
    else
      val file = dir.resolve("manifest.json")
      if !Files.isRegularFile(file) then Left(s"missing manifest.json in $dir")
      else
        val bytes = Files.readAllBytes(file)
        Codec
          .read[RunManifest](new String(bytes, StandardCharsets.UTF_8))
          .left
          .map(es => s"$file: ${es.take(3).mkString("; ")}")
          .flatMap { m =>
            if RunId.pathToken(m.runId) == Right(token) then Right((m, Hashing.sha256Hex(bytes)))
            else Left(s"manifest runId ${m.runId} does not match run token $token")
          }

  /** The directory of one output partition (`run=<token>`) of an entityResolution dataset. */
  def outputDir(root: Path, c: DatasetContract, token: String): Either[String, Path] =
    c.directory(root.toString, Map("run" -> token))
      .left
      .map(_.mkString("; "))
      .map(Paths.get(_))

  /** R2: delete every part and `_SUCCESS` of a run directory, so a rerun leaves no stale file. */
  def clearRunDir(dir: Path): Unit =
    if Files.isDirectory(dir) then
      val s = Files.list(dir)
      val files =
        try s.iterator.asScala.filter(Files.isRegularFile(_)).toVector
        finally s.close()
      files
        .filter(f =>
          f.getFileName.toString == Success ||
            (f.getFileName.toString.startsWith("part-") && f.getFileName.toString
              .endsWith(".jsonl"))
        )
        .foreach(Files.delete)

  def writeLines(file: Path, lines: Seq[String]): Unit =
    Files.createDirectories(file.getParent)
    val text = if lines.isEmpty then "" else lines.mkString("", "\n", "\n")
    Files.write(file, text.getBytes(StandardCharsets.UTF_8))

  def writeMarker(dir: Path): Unit =
    Files.createDirectories(dir)
    Files.write(dir.resolve(Success), Array.emptyByteArray)

  /** The logical lines of a dataset run directory, sorted, for comparison across runs. */
  def readLines(dir: Path): Vector[String] =
    partFiles(dir).flatMap(f =>
      new String(Files.readAllBytes(f), StandardCharsets.UTF_8).linesIterator.filter(_.nonEmpty)
    )
