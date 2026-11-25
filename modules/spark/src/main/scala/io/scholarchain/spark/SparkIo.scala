package io.scholarchain.spark

import java.io.BufferedWriter
import java.nio.charset.StandardCharsets
import java.nio.file.{Files, Path}

import scala.jdk.CollectionConverters.*
import scala.reflect.ClassTag

import org.apache.spark.SparkContext
import org.apache.spark.rdd.RDD
import org.apache.spark.sql.types.*
import org.apache.spark.sql.{Row, SparkSession}

import io.scholarchain.core.*

/** Persisted-dataset input and output for the Spark stage. Inputs are JSON Lines datasets of the
  * Hadoop and entity-resolution runs and are read only when the run-level and the dataset
  * `_SUCCESS` markers exist. Spark reads the data files itself (`textFile`); the driver only lists
  * directories.
  */
object SparkIo:

  val Success = "_SUCCESS"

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

  private def partFiles(dir: Path, suffix: String): Vector[Path] =
    val s = Files.list(dir)
    try
      s.iterator.asScala
        .filter(p =>
          Files.isRegularFile(p) && p.getFileName.toString.startsWith("part-") &&
            p.getFileName.toString.endsWith(suffix)
        )
        .toVector
        .sortBy(_.getFileName.toString)
    finally s.close()

  def base(root: Path, c: DatasetContract): Path =
    root.resolve(c.zone).resolve(c.name).resolve(s"v${c.schemaVersion}")

  def manifestDir(root: Path, token: String): Path =
    base(root, DatasetContracts.runManifests).resolve(s"run=$token")

  /** Data files and snapshots of a dataset for one run token. Every run directory needs its
    * `_SUCCESS`; absent datasets are accepted only with `allowMissing`.
    */
  def inputFiles(
      root: Path,
      c: DatasetContract,
      token: String,
      allowMissing: Boolean = false
  ): Either[String, (Vector[Path], Set[String])] =
    def walk(dir: Path, keys: List[String]): Vector[Path] = keys match
      case Nil => Vector(dir)
      case "run" :: Nil =>
        val d = dir.resolve(s"run=$token")
        if Files.isDirectory(d) then Vector(d) else Vector.empty
      case k :: rest => listDirs(dir, s"$k=").flatMap(walk(_, rest))
    val b = base(root, c)
    val dirs = walk(b, c.partitionKeys)
    if dirs.isEmpty && !allowMissing then Left(s"no run=$token partition of ${c.name} under $b")
    else
      dirs.find(d => !Files.isRegularFile(d.resolve(Success))) match
        case Some(d) => Left(s"missing $Success in $d")
        case None =>
          val snaps = dirs.flatMap(d => Option(d.getParent).map(_.getFileName.toString)).collect {
            case s if s.startsWith("snapshot=") => s.stripPrefix("snapshot=")
          }
          Right((dirs.flatMap(partFiles(_, ".jsonl")), snaps.toSet))

  /** Read and check an input run manifest. Requires the run-level `_SUCCESS`. */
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

  /** Read JSON Lines files as records on the executors. A malformed line fails the job: inputs are
    * persisted, already validated datasets, so a bad line is corruption, not data to skip.
    */
  def readRecords[A: ClassTag](sc: SparkContext, files: Vector[Path], parse: String => A): RDD[A] =
    if files.isEmpty then sc.emptyRDD[A]
    else
      sc.textFile(files.map(_.toString).mkString(","))
        .filter(_.nonEmpty)
        .map(parse)

  // ---------------------------------------------------------------- output

  /** Delete a run directory of an output dataset, so a rerun leaves no stale file. Refuses any path
    * that is not a `run=` directory.
    */
  def clearRunDir(dir: Path): Unit =
    require(dir.getFileName.toString.startsWith("run="), s"refusing to clear $dir")
    if Files.isDirectory(dir) then
      val s = Files.walk(dir)
      val all =
        try s.iterator.asScala.toVector
        finally s.close()
      all.sortBy(_.toString.length).reverse.foreach(Files.delete)

  def runDir(root: Path, c: DatasetContract, token: String): Path =
    base(root, c).resolve(s"run=$token")

  /** The output directory of one partition (`run`, and `window` when the dataset has one). */
  def outputDir(
      root: Path,
      c: DatasetContract,
      token: String,
      window: Option[String]
  ): Either[String, Path] =
    val values = Map("run" -> token) ++ window.map("window" -> _)
    c.directory(root.toString, values).left.map(_.mkString("; ")).map(java.nio.file.Paths.get(_))

  /** Write sorted JSON Lines as one `part-00000.jsonl` and the dataset `_SUCCESS`. The driver
    * streams the sorted partitions one at a time (`toLocalIterator`); it never holds the data set.
    * On a cluster, replace with `saveAsTextFile` and a committer for the object store.
    */
  def writeJsonl(dir: Path, lines: RDD[(String, String)]): Long =
    Files.createDirectories(dir)
    val sorted = lines.sortBy(_._1, true, math.max(1, lines.getNumPartitions))(using
      PairOrder.ordering,
      ClassTag(classOf[String])
    )
    val w: BufferedWriter =
      Files.newBufferedWriter(dir.resolve("part-00000.jsonl"), StandardCharsets.UTF_8)
    var n = 0L
    try
      val it = sorted.map(_._2).toLocalIterator
      while it.hasNext do
        w.write(it.next())
        w.write('\n')
        n += 1
    finally w.close()
    Files.write(dir.resolve(Success), Array.emptyByteArray)
    n

  def sparkType(t: FieldType): DataType = t match
    case FieldType.Str => StringType
    case FieldType.Int32 => IntegerType
    case FieldType.Int64 => LongType
    case FieldType.Float64 => DoubleType
    case FieldType.Bool => BooleanType
    case FieldType.ArrayOf(e) => ArrayType(sparkType(e), containsNull = false)
    case FieldType.StructOf(fs) => structOf(fs)
    case FieldType.MapOf(v) => MapType(StringType, sparkType(v), valueContainsNull = false)

  def structOf(fields: List[FieldSpec]): StructType =
    StructType(fields.map(f => StructField(f.name, sparkType(f.tpe), f.nullable)))

  /** Write the Parquet twin of a dataset from rows in contract field order. */
  def writeParquet(
      spark: SparkSession,
      dir: Path,
      c: DatasetContract,
      rows: RDD[Row]
  ): Unit =
    require(c.format == DatasetFormat.Parquet, s"${c.name} is not a Parquet dataset")
    val df = spark.createDataFrame(rows.coalesce(1), structOf(c.fields))
    df.write.mode("overwrite").parquet(dir.toString)
    Files.write(dir.resolve(Success), Array.emptyByteArray)

  def provenanceRow(p: Provenance): Row =
    Row(
      p.sourceDataset,
      p.sourceRecordId,
      p.sourceSnapshot,
      p.runId,
      p.codeVersion,
      p.schemaVersion
    )
