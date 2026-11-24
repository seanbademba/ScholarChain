package io.scholarchain.spark

import java.nio.charset.StandardCharsets
import java.nio.file.{Files, Path}

import org.apache.spark.sql.SparkSession

import io.scholarchain.core.*

object TestSupport:

  /** One local Spark session for the whole test JVM. */
  lazy val spark: SparkSession = Pipeline.newSession("local[2]", 4)

  /** A work of a hand-built world: authors are researcher keys; repeating a key means two mentions
    * of the same resolved researcher on the work.
    */
  final case class W(id: String, year: Option[Int], authors: Seq[String])

  def researcher(key: String): String = ResearcherId.scholarChain(key).toOption.get
  def workId(n: String): String = s"work:test:$n"

  private val hex64 = "ab" * 32

  private def manifest(stage: String, nonce: String): RunManifest =
    RunManifest
      .create(
        stage,
        "test",
        "cfg",
        nonce,
        Vector(InputSnapshot("d", "s", hex64)),
        "2026-01-01T00:00:00Z"
      )
      .toOption
      .get

  private def prov(runId: String, family: SchemaFamily): Provenance =
    Provenance("test", "rec", "snap1", runId, "test", family.current)

  private def put(file: Path, lines: Seq[String]): Unit =
    Files.createDirectories(file.getParent)
    Files.write(file, lines.map(_ + "\n").mkString.getBytes(StandardCharsets.UTF_8))
    Files.write(file.getParent.resolve("_SUCCESS"), Array.emptyByteArray)

  /** Write the Hadoop datasets and the entity-resolution datasets of a world; return the inputs. */
  def writeWorld(root: Path, works: Seq[W]): InputRuns =
    val hm = manifest("hadoop", "h")
    val em = manifest("entity-resolution", "e")
    val ht = RunId.pathToken(hm.runId).toOption.get
    val et = RunId.pathToken(em.runId).toOption.get
    val hRoot = root.resolve("hadoop")
    val eRoot = root.resolve("er")
    val teamRecs = works.map { w =>
      val wid = workId(w.id)
      val authors = w.authors.zipWithIndex.map { (_, i) =>
        TeamAuthor(i + 1, MentionId.of(wid, i + 1).toOption.get, s"n$i")
      }.toVector
      PublicationTeam(
        wid,
        w.year,
        None,
        authors.size,
        authors,
        prov(hm.runId, SchemaVersions.PublicationTeam)
      )
    }
    val pairs = teamRecs.flatMap(Pairs.candidates(_).toList)
    val auth = works.flatMap { w =>
      val wid = workId(w.id)
      w.authors.zipWithIndex.map { (k, i) =>
        AuthorshipRecord(
          wid,
          researcher(k),
          MentionId.of(wid, i + 1).toOption.get,
          i + 1,
          w.year,
          0.95,
          prov(em.runId, SchemaVersions.Authorship)
        )
      }
    }
    val people = works.flatMap(_.authors).distinct.map { k =>
      CanonicalResearcher(
        researcher(k),
        s"Person $k",
        None,
        Vector.empty,
        Vector.empty,
        1L,
        "er-policy-v1",
        0.9,
        prov(em.runId, SchemaVersions.CanonicalResearcher)
      )
    }
    def hdir(name: String) =
      hRoot.resolve(s"curated/$name/v1/source=test/snapshot=snap1/run=$ht/part-00000.jsonl")
    def edir(name: String) = eRoot.resolve(s"curated/$name/v1/run=$et/part-00000.jsonl")
    put(hdir("publication-teams"), teamRecs.map(Codec.write(_)))
    put(hdir("coauthor-pairs"), pairs.map(Codec.write(_)))
    put(edir("authorships"), auth.map(Codec.write(_)))
    put(edir("canonical-researchers"), people.map(Codec.write(_)))
    List((hRoot, hm, ht), (eRoot, em, et)).foreach { (r, m, t) =>
      val d = SparkIo.manifestDir(r, t)
      Files.createDirectories(d)
      Files.write(d.resolve("manifest.json"), Codec.write(m).getBytes(StandardCharsets.UTF_8))
      Files.write(d.resolve("_SUCCESS"), Array.emptyByteArray)
    }
    InputRuns(hRoot, ht, eRoot, et)

  def tmp(): Path = Files.createTempDirectory("scholarchain-spark-test")

  def params(windows: List[GraphWindow]): Params =
    Params(windows, "graph-policy-v1", communityMaxIterations = 10, partitions = 4)

  def runWorld(
      works: Seq[W],
      windows: List[GraphWindow],
      nonce: String = "n1"
  ): (RunResult, Path) =
    val root = tmp()
    val in = writeWorld(root, works)
    val out = root.resolve("out")
    val r =
      Pipeline.run(spark, in, out, params(windows), nonce, "cfg-hash").fold(e => fail(e), identity)
    (r, out)

  private def fail(msg: String): Nothing = throw new AssertionError(msg)

  def windowDir(out: Path, c: DatasetContract, token: String, w: GraphWindow): Path =
    SparkIo
      .outputDir(out, c, token, Some(DatasetContracts.windowToken(w).toOption.get))
      .toOption
      .get

  def readAll[A](dir: Path)(using RecordContract[A]): Vector[A] =
    val text =
      new String(Files.readAllBytes(dir.resolve("part-00000.jsonl")), StandardCharsets.UTF_8)
    Codec.parseLines[A](text).fold(es => fail(es.take(3).toString), identity)

  def metrics(out: Path, token: String, w: GraphWindow): Map[String, ResearcherMetrics] =
    readAll[ResearcherMetrics](windowDir(out, DatasetContracts.researcherMetrics, token, w))
      .map(m => m.researcherId -> m)
      .toMap
