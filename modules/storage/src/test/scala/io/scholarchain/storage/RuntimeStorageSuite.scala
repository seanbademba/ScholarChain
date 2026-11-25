package io.scholarchain.storage

import io.scholarchain.core.*
import java.lang.reflect.{InvocationHandler, Method, Proxy}
import java.nio.charset.StandardCharsets.UTF_8
import java.nio.file.{Files, Path}
import scala.jdk.CollectionConverters.*
import software.amazon.awssdk.core.document.Document
import software.amazon.awssdk.services.neptunedata.NeptunedataClient
import software.amazon.awssdk.services.neptunedata.model.{
  ExecuteOpenCypherQueryRequest,
  ExecuteOpenCypherQueryResponse,
  NeptunedataException
}

final class RuntimeStorageSuite extends munit.FunSuite:
  import StorageFixtures.{coedgeId, researcherA, researcherB, runId, success}

  private val window = GraphWindow(2020, 2024)
  private val researcherC = "researcher:sc:v1:" + "c" * 64
  private val pipeWork = "work:dblp:fixture|chapter"
  private val edgeA = "gedge:v1:" + "d" * 64
  private val edgeB = "gedge:v1:" + "e" * 64

  test("Neptune adapter searches increasing depths with fixed, timed, parameterized templates") {
    var attempts = 0
    val adapter = graph { request =>
      attempts += 1
      val statement = request.openCypherQuery()
      val params = ujson.read(request.parameters())
      assert(statement.startsWith("USING QUERY:TIMEOUTMILLISECONDS "))
      assert(statement.contains("e0.windowStartYear = $startYear"))
      assert(statement.contains("e0.runId = $runId"))
      assert(statement.endsWith("LIMIT 1"))
      assert(!statement.contains(researcherA) && !statement.contains(researcherC))
      assertEquals(params("from").str, researcherA)
      assertEquals(params("to").str, researcherC)
      assertEquals(params("runId").str, runId)
      assertEquals(params("startYear").num.toInt, window.startYear)
      assertEquals(params("endYear").num.toInt, window.endYear)
      if attempts == 1 then
        assertEquals(statement.sliding("COAUTHORED_WITH".length).count(_ == "COAUTHORED_WITH"), 1)
        Vector.empty
      else
        assertEquals(statement.sliding("COAUTHORED_WITH".length).count(_ == "COAUTHORED_WITH"), 2)
        assert(statement.contains("ORDER BY id(e0), id(e1)"))
        Vector(
          obj(
            "hops" -> list(
              Vector(hop(researcherA, researcherB, edgeA), hop(researcherB, researcherC, edgeB))
            )
          )
        )
    }
    val result = success(adapter.shortestPath(researcherA, researcherC, window, 5)).get
    assertEquals(attempts, 2)
    assertEquals(result.map(_.edgeId), Vector(edgeA, edgeB))
    assertEquals(result.head.workIds, Vector(pipeWork))
  }

  test("an AWS failure is returned rather than consumed as absence or an invalid shortest proof") {
    var attempts = 0
    val adapter = graph { _ =>
      attempts += 1
      throw NeptunedataException.builder().statusCode(503).build()
    }
    assertEquals(
      adapter.shortestPath(researcherA, researcherC, window, 3).left.toOption.get.kind,
      FailureKind.Transient
    )
    assertEquals(attempts, 1)
    assert(adapter.shortestPath(researcherA, researcherC, window, 6).isLeft)
    assert(adapter.coauthors("'); MATCH (n)", window, 1).isLeft)
    assertEquals(attempts, 1)
  }

  test("exact-window coauthors reject a mismatched row and a legacy pipe list") {
    val wrongWindow =
      graph(_ => Vector(obj("hop" -> hop(researcherA, researcherB, edgeA, rowStart = 2019))))
    val old = graph(_ => Vector(obj("hop" -> hop(researcherA, researcherB, edgeA, json = false))))
    assert(wrongWindow.coauthors(researcherA, window, 2).isLeft)
    assert(old.coauthors(researcherA, window, 2).isLeft)
  }

  test("publication lookup parameterizes typed IDs, returns exact title and retains provenance") {
    val adapter = graph { request =>
      assert(request.openCypherQuery().contains("id(w) IN $workIds AND w.runId = $runId"))
      assert(!request.openCypherQuery().contains(pipeWork))
      assertEquals(
        ujson.read(request.parameters())("workIds").arr.map(_.str).toVector,
        Vector(pipeWork)
      )
      Vector(
        obj(
          "workId" -> str(pipeWork),
          "title" -> str("Local fixture"),
          "provenance" -> proof(pipeWork)
        )
      )
    }
    assertEquals(
      success(adapter.works(Vector(pipeWork))),
      Vector(RuntimeWork(pipeWork, "Local fixture", provenance(pipeWork)))
    )
  }

  test(
    "completed Spark and ER fixtures load typed snapshots and observed cross-community neighbors"
  ) {
    val f = fixture()
    val loaded = success(
      RuntimeSnapshotLoader.load(f.sparkRoot, f.sparkRun, f.entityRoot, f.entityRun, window)
    )
    assertEquals(loaded.runId, f.sparkRun)
    assertEquals(loaded.scope, RuntimeScope())
    assertEquals(loaded.researchers.map(_.researcherId), Vector(researcherA, researcherB))
    assertEquals(
      loaded.metrics.map(_.communityId.get),
      Vector(s"community:$researcherA", s"community:$researcherB")
    )
    assertEquals(loaded.communities.head.neighborIds, Vector(s"community:$researcherB"))
    assertEquals(loaded.communities.head.crossCommunityEdges, 1L)
    assertEquals(loaded.communities.head.provenance.runId, f.sparkRun)
  }

  test(
    "snapshot loader rejects a wrong checksum, missing exact window, and mismatched community rows"
  ) {
    val bad = fixture(wrongChecksum = true)
    assert(
      RuntimeSnapshotLoader
        .load(bad.sparkRoot, bad.sparkRun, bad.entityRoot, bad.entityRun, window)
        .isLeft
    )
    val f = fixture()
    assert(
      RuntimeSnapshotLoader
        .load(f.sparkRoot, f.sparkRun, f.entityRoot, f.entityRun, GraphWindow(2019, 2024))
        .isLeft
    )
    Files.writeString(
      f.communityFile,
      community(researcherA, 2) + "\n" + community(researcherB, 1) + "\n",
      UTF_8
    )
    assert(
      RuntimeSnapshotLoader.load(f.sparkRoot, f.sparkRun, f.entityRoot, f.entityRun, window).isLeft
    )
  }

  private def graph(
      answer: ExecuteOpenCypherQueryRequest => Vector[Document]
  ): AwsRuntimeGraphRead =
    val handler = new InvocationHandler:
      def invoke(proxy: AnyRef, method: Method, args: Array[AnyRef]): AnyRef =
        method.getName match
          case "executeOpenCypherQuery" =>
            val request = args(0).asInstanceOf[ExecuteOpenCypherQueryRequest]
            ExecuteOpenCypherQueryResponse.builder().results(list(answer(request))).build()
          case "serviceName" => "neptunedata"
          case "close" => null
          case other => throw new AssertionError(s"unexpected SDK operation: $other")
    val client = Proxy
      .newProxyInstance(getClass.getClassLoader, Array(classOf[NeptunedataClient]), handler)
      .asInstanceOf[NeptunedataClient]
    new AwsRuntimeGraphRead(client, runId)

  private def hop(
      from: String,
      to: String,
      edgeId: String,
      rowStart: Int = 2020,
      json: Boolean = true
  ): Document =
    val fields = Vector(
      "fromId" -> str(from),
      "toId" -> str(to),
      "edgeId" -> str(edgeId),
      "jointPublicationCount" -> num(1),
      "firstYear" -> num(2023),
      "lastYear" -> num(2024),
      "startYear" -> num(rowStart),
      "endYear" -> num(2024),
      "evidencePointer" -> str(coedgeId),
      "provenance" -> proof(coedgeId)
    )
    val works = if json then "workIdsJson" -> str(ujson.write(ujson.Arr(pipeWork)))
    else "workIds" -> str(pipeWork)
    obj((fields :+ works)*)

  private def provenance(id: String): Provenance =
    Provenance("fixture", id, "2024", runId, "fixture-code", 1)

  private def proof(id: String): Document = obj(
    "sourceDataset" -> str("fixture"),
    "sourceRecordId" -> str(id),
    "sourceSnapshot" -> str("2024"),
    "runId" -> str(runId),
    "codeVersion" -> str("fixture-code"),
    "schemaVersion" -> num(1)
  )

  private def obj(values: (String, Document)*): Document = Document.fromMap(values.toMap.asJava)
  private def list(values: Vector[Document]): Document = Document.fromList(values.asJava)
  private def str(value: String): Document = Document.fromString(value)
  private def num(value: Int): Document = Document.fromNumber(value)

  private case class Fixture(
      sparkRoot: Path,
      sparkRun: String,
      entityRoot: Path,
      entityRun: String,
      communityFile: Path
  )

  private def fixture(wrongChecksum: Boolean = false): Fixture =
    val root = Files.createTempDirectory("scholarchain-runtime-storage-fixture-")
    val sparkRoot = Files.createDirectory(root.resolve("spark"))
    val entityRoot = Files.createDirectory(root.resolve("er"))
    val C = DatasetContracts
    val entity = manifest(
      "entity-resolution",
      "entity-fixture",
      Vector(InputSnapshot("source", "2024", "a" * 64))
    )
    val entityToken = RunId.pathToken(entity.runId).toOption.get
    val entityBytes = Codec.write(entity)
    val checksum = if wrongChecksum then "b" * 64 else Storage.sha256(entityBytes)
    val spark = manifest(
      "spark-analytics",
      "spark-fixture",
      Vector(
        InputSnapshot("hadoop-run-manifest", "2024", "c" * 64),
        InputSnapshot("er-run-manifest", "2024", checksum)
      )
    )
    val sparkToken = RunId.pathToken(spark.runId).toOption.get
    val windowToken = C.windowToken(window).toOption.get
    def partition(root: Path, contract: DatasetContract, values: (String, String)*): Path =
      Path.of(contract.directory(root.toString, values.toMap).toOption.get)
    def rowSource(id: String, run: RunManifest): Provenance =
      Provenance("fixture", id, "2024", run.runId, run.codeVersion, 1)
    def researcher(id: String, name: String): CanonicalResearcher = CanonicalResearcher(
      id,
      name,
      mentionCount = 1,
      resolutionPolicyVersion = "fixture-v1",
      confidence = 1.0,
      provenance = rowSource(id, entity)
    )
    def metric(id: String): ResearcherMetrics = ResearcherMetrics(
      id,
      1,
      1,
      1,
      1.0,
      1,
      Vector(pipeWork),
      1.0,
      s"cc:$researcherA",
      communityId = Some(s"community:$id"),
      windowStartYear = 2020,
      windowEndYear = 2024,
      policyVersion = "fixture-v1",
      provenance = rowSource(id, spark)
    )
    val coauthorId =
      CoauthorEdgeId.of(researcherA, researcherB, 2020, 2024, "fixture-v1").toOption.get
    val edge = CoauthorEdge(
      coauthorId,
      researcherA,
      researcherB,
      1,
      2023,
      2023,
      Vector(pipeWork),
      2020,
      2024,
      "fixture-v1",
      provenance = rowSource(coauthorId, spark)
    )
    completed(
      partition(entityRoot, C.runManifests, "run" -> entityToken),
      "manifest.json",
      Vector(entityBytes)
    )
    completed(
      partition(sparkRoot, C.runManifests, "run" -> sparkToken),
      "manifest.json",
      Vector(Codec.write(spark))
    )
    val part = "part-00000.jsonl"
    completed(
      partition(entityRoot, C.canonicalResearchers, "run" -> entityToken),
      part,
      Vector(
        Codec.write(researcher(researcherA, "Alice")),
        Codec.write(researcher(researcherB, "Bob"))
      )
    )
    completed(
      partition(sparkRoot, C.researcherMetrics, "run" -> sparkToken, "window" -> windowToken),
      part,
      Vector(Codec.write(metric(researcherA)), Codec.write(metric(researcherB)))
    )
    completed(
      partition(sparkRoot, C.coauthorEdges, "run" -> sparkToken, "window" -> windowToken),
      part,
      Vector(Codec.write(edge))
    )
    val communityFile = completed(
      sparkRoot.resolve(s"curated/graph-communities/v1/run=$sparkToken/window=$windowToken"),
      part,
      Vector(community(researcherA, 1), community(researcherB, 1))
    )
    Fixture(sparkRoot, spark.runId, entityRoot, entity.runId, communityFile)

  private def manifest(stage: String, code: String, inputs: Vector[InputSnapshot]): RunManifest =
    RunManifest
      .create(stage, code, "d" * 64, "fixture", inputs, "2026-11-25T00:00:00Z")
      .toOption
      .get

  private def community(person: String, size: Int): String = ujson.write(
    ujson.Obj(
      "communityId" -> s"community:$person",
      "size" -> size,
      "crossCommunityEdges" -> 1,
      "windowStartYear" -> 2020,
      "windowEndYear" -> 2024
    )
  )

  private def completed(directory: Path, name: String, lines: Vector[String]): Path =
    Files.createDirectories(directory)
    Files.write(directory.resolve("_SUCCESS"), Array.emptyByteArray)
    val bytes = if name == "manifest.json" then lines.mkString else lines.mkString("", "\n", "\n")
    Files.writeString(directory.resolve(name), bytes, UTF_8)
