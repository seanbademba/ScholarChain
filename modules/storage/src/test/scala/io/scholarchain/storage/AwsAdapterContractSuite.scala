package io.scholarchain.storage

import StorageFixtures.*
import java.lang.reflect.{InvocationHandler, Method, Proxy}
import scala.jdk.CollectionConverters.*
import software.amazon.awssdk.core.ResponseInputStream
import software.amazon.awssdk.core.document.Document
import software.amazon.awssdk.http.AbortableInputStream
import software.amazon.awssdk.services.dynamodb.DynamoDbClient
import software.amazon.awssdk.services.dynamodb.model.*
import software.amazon.awssdk.services.neptunedata.NeptunedataClient
import software.amazon.awssdk.services.neptunedata.model.*
import software.amazon.awssdk.services.s3.S3Client
import software.amazon.awssdk.services.s3.model.{
  GetObjectRequest,
  GetObjectResponse,
  HeadObjectRequest,
  HeadObjectResponse,
  ListObjectsV2Request,
  ListObjectsV2Response,
  PutObjectRequest,
  PutObjectResponse,
  S3Exception as ObjectStoreException,
  S3Object
}
import software.amazon.awssdk.services.s3vectors.S3VectorsClient
import software.amazon.awssdk.services.s3vectors.model.*

final class AwsAdapterContractSuite extends munit.FunSuite:
  test("S3 sends conditional SHA-256 and provenance metadata and checks replay") {
    var previous: Option[PutObjectRequest] = None
    val changedSource = source.copy(recordId = "other")
    val expectedSources = Iterator(source, source, changedSource)
    val client = stub(classOf[S3Client]) {
      case ("putObject", request: PutObjectRequest) =>
        assertEquals(request.ifNoneMatch(), "*")
        assertEquals(request.metadata().get("sha256"), Storage.sha256(body))
        assertEquals(request.metadata().get("source"), expectedSources.next().encoded)
        assert(Option(request.checksumSHA256()).exists(_.nonEmpty))
        if previous.isDefined then throw ObjectStoreException.builder().statusCode(412).build()
        previous = Some(request)
        PutObjectResponse.builder().build()
      case ("headObject", _: HeadObjectRequest) =>
        val request = previous.get
        HeadObjectResponse
          .builder()
          .metadata(request.metadata())
          .contentLength(body.length.toLong)
          .contentType(request.contentType())
          .build()
    }
    val store = new AwsObjectStore(client, "configured-fixture-bucket")
    assertEquals(store.put(textKey, body, source, "text/plain"), Right(WriteOutcome.Inserted))
    assertEquals(store.put(textKey, body, source, "text/plain"), Right(WriteOutcome.AlreadyPresent))
    assertEquals(
      store
        .put(textKey, body, changedSource, "text/plain")
        .left
        .toOption
        .get
        .kind,
      FailureKind.Conflict
    )
  }

  test("S3 list-before-get treats only an exact listed key as present") {
    def probe(listed: Vector[String], getStatus: Option[Int] = None) =
      var calls = Vector.empty[String]
      val client = stub(classOf[S3Client]) {
        case ("listObjectsV2", request: ListObjectsV2Request) =>
          calls :+= "list"
          assertEquals(request.bucket(), "configured-fixture-bucket")
          assertEquals(request.prefix(), textKey.value)
          assertEquals(request.maxKeys().intValue(), 1)
          ListObjectsV2Response
            .builder()
            .contents(listed.map(key => S3Object.builder().key(key).build())*)
            .build()
        case ("getObject", request: GetObjectRequest) =>
          calls :+= "get"
          assertEquals(request.key(), textKey.value)
          getStatus.foreach(code => throw ObjectStoreException.builder().statusCode(code).build())
          val response = GetObjectResponse
            .builder()
            .contentLength(body.length.toLong)
            .metadata(Map("sha256" -> Storage.sha256(body)).asJava)
            .build()
          new ResponseInputStream(
            response,
            AbortableInputStream.create(new java.io.ByteArrayInputStream(body))
          )
      }
      val result = new AwsObjectStore(client, "configured-fixture-bucket", listBeforeGet = true)
        .get(textKey, 1024)
      (result.map(_.map(_.toVector)), calls)

    assertEquals(probe(Vector.empty), (Right(None), Vector("list")))
    assertEquals(probe(Vector(textKey.value + ".tmp")), (Right(None), Vector("list")))
    assertEquals(probe(Vector(textKey.value)), (Right(Some(body.toVector)), Vector("list", "get")))
    val (denied, deniedCalls) = probe(Vector(textKey.value), Some(403))
    assertEquals(deniedCalls, Vector("list", "get"))
    assertEquals(denied.left.toOption.map(_.kind), Some(FailureKind.Rejected))
    val (vanished, _) = probe(Vector(textKey.value), Some(404))
    assertEquals(vanished.left.toOption.map(_.kind), Some(FailureKind.Missing))
  }

  test("S3 list-before-get reports a denied listing as an access failure, never as missing") {
    val client = stub(classOf[S3Client]) { case ("listObjectsV2", _: ListObjectsV2Request) =>
      throw ObjectStoreException.builder().statusCode(403).build()
    }
    val store = new AwsObjectStore(client, "configured-fixture-bucket", listBeforeGet = true)
    assertEquals(store.get(textKey, 1024).left.toOption.map(_.kind), Some(FailureKind.Rejected))
  }

  test("S3 default get keeps 404 as missing and 403 as an access failure, without listing") {
    def read(code: Int) =
      val client = stub(classOf[S3Client]) { case ("getObject", _: GetObjectRequest) =>
        throw ObjectStoreException.builder().statusCode(code).build()
      }
      new AwsObjectStore(client, "configured-fixture-bucket").get(textKey, 1024)
    assertEquals(read(404), Right(None))
    assertEquals(read(403).left.toOption.map(_.kind), Some(FailureKind.Rejected))
  }

  test("DynamoDB issues a conditional composite-key put and strongly consistent conflict read") {
    var current: Option[java.util.Map[String, AttributeValue]] = None
    val client = stub(classOf[DynamoDbClient]) {
      case ("putItem", request: PutItemRequest) =>
        assertEquals(request.tableName(), "fixture-RunLedger")
        assertEquals(request.conditionExpression(), "attribute_not_exists(pk)")
        assertEquals(request.item().get("pk").s(), runId)
        assertEquals(request.item().get("sk").s(), "manifest")
        if current.isDefined then throw ConditionalCheckFailedException.builder().build()
        current = Some(request.item())
        PutItemResponse.builder().build()
      case ("getItem", request: GetItemRequest) =>
        assert(request.consistentRead())
        assertEquals(request.key().keySet().asScala.toSet, Set("pk", "sk"))
        GetItemResponse.builder().item(current.get).build()
    }
    val names = OperationalTable.values.map(t => t -> s"fixture-${t.configName}").toMap
    val store = new OperationalLoader(new AwsOperationalStore(client, names))
    val record = OperationalRecord(TableKey.run(runId), """{"phase":7}""")
    assertEquals(store.put(OperationalTable.RunLedger, record), Right(WriteOutcome.Inserted))
    assertEquals(store.put(OperationalTable.RunLedger, record), Right(WriteOutcome.AlreadyPresent))
    assertEquals(
      store.put(OperationalTable.RunLedger, record.copy(json = "{}")).left.toOption.get.kind,
      FailureKind.Conflict
    )
  }

  test("Neptune loader submits an immutable CSV prefix and read adapter parameterizes IDs") {
    val client = stub(classOf[NeptunedataClient]) {
      case ("startLoaderJob", request: StartLoaderJobRequest) =>
        assertEquals(request.formatAsString(), "opencypher")
        assertEquals(request.modeAsString(), "AUTO")
        assert(request.source().startsWith(s"s3://fixture/graph/v1/$runId/neptune/"))
        assert(request.userProvidedEdgeIds())
        StartLoaderJobResponse.builder().payload(Map("loadId" -> "job-1").asJava).build()
      case ("getLoaderJobStatus", request: GetLoaderJobStatusRequest) =>
        assert(request.details())
        val overall = Document.fromMap(
          Map(
            "status" -> Document.fromString("LOAD_COMPLETED"),
            "parsingErrors" -> Document.fromNumber(0),
            "datatypeMismatchErrors" -> Document.fromNumber(0),
            "insertErrors" -> Document.fromNumber(0)
          ).asJava
        )
        GetLoaderJobStatusResponse
          .builder()
          .payload(Document.fromMap(Map("overallStatus" -> overall).asJava))
          .build()
      case ("executeOpenCypherQuery", request: ExecuteOpenCypherQueryRequest) =>
        assert(!request.openCypherQuery().contains(researcherA))
        assert(request.openCypherQuery().contains("$researcherId"))
        assertEquals(ujson.read(request.parameters())("researcherId").str, researcherA)
        ExecuteOpenCypherQueryResponse
          .builder()
          .results(Document.fromList(java.util.List.of[Document]()))
          .build()
    }
    val store = new OperationalLoader(new MemoryOperational)
    val ingestion = new AwsGraphIngestion(client, "fixture", "us-east-1", "configured-role")
    val loader =
      new GraphLoader(new ObjectLoader(new MemoryObjects), ingestion, new LoadLedger(store, runId))
    assert(
      success(loader.status(success(loader.start(success(loader.stage(runId, graph)))))).succeeded
    )
    val reader = new AwsGraphRead(client)
    assertEquals(ujson.read(success[String](reader.researcher(researcherA))), ujson.Arr())
    assertEquals(ujson.read(success[String](reader.coauthorships(researcherA, 5))), ujson.Arr())
    assert(reader.researcher("invalid").isLeft)
    assert(reader.coauthorships(researcherA, 101).isLeft)
  }

  test("S3 Vectors sends only metadata references, and translates bounded metadata filters") {
    val document = Document.fromMap(
      metadata.fields.map((key, value) => key -> Document.fromString(value)).asJava
    )
    val client = stub(classOf[S3VectorsClient]) {
      case ("putVectors", request: PutVectorsRequest) =>
        assertEquals(request.vectorBucketName(), "fixture")
        assertEquals(request.indexName(), profile.index.indexName)
        assertEquals(request.vectors().size(), 1)
        val vector = request.vectors().get(0)
        assertEquals(vector.key(), embedding.key)
        assertEquals(vector.metadata(), document)
        PutVectorsResponse.builder().build()
      case ("queryVectors", request: QueryVectorsRequest) =>
        assertEquals(request.topK().intValue(), 2)
        assertEquals(request.filter().asMap().get("researcherId").asString(), researcherA)
        QueryVectorsResponse
          .builder()
          .vectors(
            QueryOutputVector
              .builder()
              .key(embedding.key)
              .distance(0.0f)
              .metadata(document)
              .build()
          )
          .build()
    }
    val ingestion = new AwsVectorIngestion(client, "fixture")
    assertEquals(ingestion.put(profile.index, Vector(embedding)), Right(()))
    val reader = new AwsVectorRead(client, "fixture")
    val search = VectorSearch(embedding.values, 2, Map(VectorFilterField.Researcher -> researcherA))
    assertEquals(
      reader.query(profile, search),
      Right(Vector(VectorHit(embedding.key, 0.0, metadata)))
    )
  }

  private def stub[A](clazz: Class[A])(reply: PartialFunction[(String, Any), AnyRef]): A =
    val handler = new InvocationHandler:
      override def invoke(proxy: AnyRef, method: Method, args: Array[AnyRef]): AnyRef =
        val _ = proxy
        reply.applyOrElse(
          (method.getName, args(0)),
          (call: (String, Any)) => throw new AssertionError(s"unexpected SDK call ${call._1}")
        )
    clazz.cast(Proxy.newProxyInstance(clazz.getClassLoader, Array[Class[?]](clazz), handler))
