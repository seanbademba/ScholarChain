package io.scholarchain.storage

import io.scholarchain.core.{EdgeClass, NodeClass, SchemaVersions}

import java.lang.reflect.{InvocationHandler, Method, Proxy}
import scala.jdk.CollectionConverters.*
import software.amazon.awssdk.core.document.Document
import software.amazon.awssdk.services.dynamodb.DynamoDbClient
import software.amazon.awssdk.services.dynamodb.model.{
  AttributeValue,
  ConditionalCheckFailedException,
  GetItemRequest,
  GetItemResponse,
  PutItemRequest,
  PutItemResponse,
  QueryRequest,
  QueryResponse
}
import software.amazon.awssdk.services.neptunedata.NeptunedataClient
import software.amazon.awssdk.services.neptunedata.model.{
  ExecuteOpenCypherQueryRequest,
  ExecuteOpenCypherQueryResponse
}

final class ServiceStorageSuite extends munit.FunSuite:
  import StorageFixtures.{researcherA, researcherB, runId, success}

  private val edgeA = "gedge:v1:" + "a" * 64
  private val edgeB = "gedge:v1:" + "b" * 64
  private val workId = "work:dblp:fixture'--"
  private val table = "fixture-phase10"
  private val dueIndex = "pending-fixture"

  test("DynamoDB uses a strong read and conditional sparse writes for a lease") {
    val initial = ServiceStateRow("j-local", 0L, """{"state":"queued"}""", Some(123L))
    val finished = initial.copy(revision = 1, json = """{"state":"done"}""", dueEpochMillis = None)
    val fixture = dynamo { (method, argument) =>
      method match
        case "getItem" =>
          val request = argument.asInstanceOf[GetItemRequest]
          assertEquals(request.tableName(), table)
          assert(request.consistentRead())
          assertEquals(request.key().get("id").s(), initial.id)
          GetItemResponse.builder().item(item(initial)).build()
        case "putItem" =>
          val request = argument.asInstanceOf[PutItemRequest]
          assertEquals(request.tableName(), table)
          assert(request.overrideConfiguration().get().apiCallTimeout().isPresent)
          if request.item().get("revision").n() == "0" then
            assertEquals(request.conditionExpression(), "attribute_not_exists(#id)")
            assertEquals(request.expressionAttributeNames().get("#id"), "id")
            assertEquals(request.item(), item(initial))
            PutItemResponse.builder().build()
          else
            assertEquals(request.conditionExpression(), "#revision = :expected")
            assertEquals(request.expressionAttributeValues().get(":expected").n(), "0")
            assertEquals(request.item(), item(finished))
            assert(!request.item().containsKey("workShard"))
            throw ConditionalCheckFailedException.builder().build()
        case other => fail(s"unexpected DynamoDB operation: $other")
    }

    assertEquals(success(fixture.get(initial.id)), Some(initial))
    assert(success(fixture.compareAndSet(None, initial)))
    assert(!success(fixture.compareAndSet(Some(0L), finished)))
    assert(fixture.compareAndSet(Some(1L), finished).isLeft)
  }

  test("the worker query only reads the bounded sparse due index") {
    val first = ServiceStateRow("j-a", 0L, "{}", Some(20L))
    val second = first.copy(id = "j-b")
    val fixture = dynamo { (method, argument) =>
      assertEquals(method, "query")
      val request = argument.asInstanceOf[QueryRequest]
      assertEquals(request.tableName(), table)
      assertEquals(request.indexName(), dueIndex)
      assertEquals(request.limit().intValue(), 2)
      assert(request.scanIndexForward())
      assert(!Option(request.consistentRead()).contains(java.lang.Boolean.TRUE))
      assertEquals(request.keyConditionExpression(), "#shard = :shard AND #due <= :now")
      assertEquals(request.expressionAttributeValues().get(":shard").s(), "due-v1")
      assertEquals(request.expressionAttributeValues().get(":now").n(), "30")
      QueryResponse.builder().items(Vector(item(second), item(first)).asJava).build()
    }
    assertEquals(success(fixture.due(30L, 2)), Vector(first, second))
    assert(fixture.due(30L, 201).isLeft)
  }

  test("node lookup binds typed IDs and exposes provenance and graph properties") {
    val adapter = graph { request =>
      val statement = request.openCypherQuery()
      val params = ujson.read(request.parameters())
      assert(statement.contains("id(n) = $nodeId AND n.runId = $runId"))
      assert(!statement.contains(workId))
      assert(statement.contains("removeKeyFromMap(properties(n), 'metricsByWindow')"))
      assertEquals(params("nodeId").str, workId)
      assertEquals(params("runId").str, runId)
      Vector(
        obj(
          "nodeId" -> str(workId),
          "labels" -> list(Vector(str("Work"))),
          "properties" -> obj(
            "displayLabel" -> str("A fixture paper"),
            "sourceDataset" -> str("fixture"),
            "sourceRecordId" -> str(workId),
            "sourceSnapshot" -> str("2024"),
            "runId" -> str(runId),
            "codeVersion" -> str("fixture-code"),
            "schemaVersion" -> Document.fromNumber(SchemaVersions.GraphNode.current),
            "venue" -> str("Fixture conference")
          )
        )
      )
    }
    val record = success(adapter.node(workId)).get
    assertEquals(record.nodeType, NodeClass.Work)
    assertEquals(record.label, "A fixture paper")
    assertEquals(record.properties.toMap, Map("venue" -> "Fixture conference"))
    assertEquals(record.provenance.runId, runId)
  }

  test("neighborhoods bind keysets, directions, graph runs, and dedupe before limit") {
    val adapter = graph { request =>
      val statement = request.openCypherQuery()
      assert(statement.startsWith("USING QUERY:TIMEOUTMILLISECONDS "))
      assert(statement.contains("[:AUTHORED|COAUTHORED_WITH*1..3]"))
      assert(statement.contains("id(startNode(relationships(p)[i]))"))
      assert(statement.contains("v.runId = $runId") && statement.contains("r.runId = $runId"))
      assert(statement.contains("WHERE id(edge) > $after"))
      assert(statement.contains("WITH id(edge) AS edgeId, type(edge) AS edgeType, min("))
      assert(statement.endsWith("ORDER BY edgeId LIMIT 2"))
      assert(!statement.contains(edgeA) && !statement.contains(researcherA))
      assert(request.overrideConfiguration().get().apiCallTimeout().isPresent)
      val params = ujson.read(request.parameters())
      assertEquals(params("after").str, edgeA)
      assertEquals(params("runId").str, runId)
      Vector(neighbor(edgeB))
    }
    val result = adapter.neighbors(
      researcherA,
      GraphDirection.Outgoing,
      3,
      Vector(EdgeClass.CoauthoredWith, EdgeClass.Authored),
      2,
      Some(edgeA)
    )
    assertEquals(
      success(result),
      Vector(ServiceGraphNeighbor(edgeB, researcherB, EdgeClass.CoauthoredWith, 2))
    )
  }

  test("graph reads reject invalid inputs and duplicate or out-of-scope backend rows") {
    var calls = 0
    val adapter = graph { _ =>
      calls += 1
      Vector(neighbor(edgeB), neighbor(edgeB))
    }
    val types = Vector(EdgeClass.CoauthoredWith)
    assert(adapter.node("invalid) MATCH").isLeft)
    assert(adapter.neighbors(researcherA, GraphDirection.Both, 4, types, 2, None).isLeft)
    assert(
      adapter.neighbors(researcherA, GraphDirection.Both, 2, types, 2, Some("bad-cursor")).isLeft
    )
    assertEquals(calls, 0)
    assert(adapter.neighbors(researcherA, GraphDirection.Both, 2, types, 2, None).isLeft)
    assertEquals(calls, 1)
    val missing = graph(_ => Vector.empty)
    assertEquals(
      missing
        .neighbors(researcherA, GraphDirection.Both, 2, types, 2, None)
        .left
        .toOption
        .map(_.kind),
      Some(FailureKind.Missing)
    )
  }

  private def sdk[A](service: Class[A])(respond: (String, AnyRef) => AnyRef): A =
    val handler = new InvocationHandler:
      def invoke(proxy: AnyRef, method: Method, args: Array[AnyRef]): AnyRef =
        respond(method.getName, args(0))
    service.cast(Proxy.newProxyInstance(getClass.getClassLoader, Array[Class[?]](service), handler))

  private def dynamo(respond: (String, AnyRef) => AnyRef): AwsServiceStateStore =
    new AwsServiceStateStore(sdk(classOf[DynamoDbClient])(respond), table, dueIndex)

  private def graph(
      respond: ExecuteOpenCypherQueryRequest => Vector[Document]
  ): AwsServiceGraphRead =
    new AwsServiceGraphRead(
      sdk(classOf[NeptunedataClient]) { (method, argument) =>
        assertEquals(method, "executeOpenCypherQuery")
        val request = argument.asInstanceOf[ExecuteOpenCypherQueryRequest]
        ExecuteOpenCypherQueryResponse.builder().results(list(respond(request))).build()
      },
      runId
    )

  private def item(row: ServiceStateRow): java.util.Map[String, AttributeValue] =
    val base = Map(
      "id" -> AttributeValue.fromS(row.id),
      "revision" -> AttributeValue.fromN(row.revision.toString),
      "payload" -> AttributeValue.fromS(row.json)
    )
    (base ++ row.dueEpochMillis.toVector.flatMap(n =>
      Vector(
        "workShard" -> AttributeValue.fromS("due-v1"),
        "dueEpochMillis" -> AttributeValue.fromN(n.toString)
      )
    )).asJava

  private def neighbor(edgeId: String): Document = obj(
    "edgeId" -> str(edgeId),
    "nodeId" -> str(researcherB),
    "edgeType" -> str(EdgeClass.CoauthoredWith.label),
    "distance" -> Document.fromNumber(2)
  )

  private def obj(fields: (String, Document)*): Document = Document.fromMap(fields.toMap.asJava)
  private def list(values: Vector[Document]): Document = Document.fromList(values.asJava)
  private def str(value: String): Document = Document.fromString(value)
