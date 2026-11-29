package io.scholarchain.storage

import io.scholarchain.core.IdKinds

import java.io.IOException
import java.util.Base64
import scala.jdk.CollectionConverters.*
import scala.util.Try
import software.amazon.awssdk.awscore.exception.AwsServiceException
import software.amazon.awssdk.core.document.Document
import software.amazon.awssdk.core.exception.{
  ApiCallAttemptTimeoutException,
  ApiCallTimeoutException,
  SdkClientException
}
import software.amazon.awssdk.core.sync.RequestBody
import software.amazon.awssdk.services.dynamodb.DynamoDbClient
import software.amazon.awssdk.services.dynamodb.model.{
  AttributeValue,
  ConditionalCheckFailedException,
  GetItemRequest,
  PutItemRequest
}
import software.amazon.awssdk.services.neptunedata.NeptunedataClient
import software.amazon.awssdk.services.neptunedata.model.{
  ExecuteOpenCypherQueryRequest,
  GetLoaderJobStatusRequest,
  StartLoaderJobRequest
}
import software.amazon.awssdk.services.s3.S3Client
import software.amazon.awssdk.services.s3.model.{
  GetObjectRequest,
  HeadObjectRequest,
  ListObjectsV2Request,
  PutObjectRequest,
  S3Exception
}
import software.amazon.awssdk.services.s3vectors.S3VectorsClient
import software.amazon.awssdk.services.s3vectors.model.{
  ConflictException,
  CreateIndexRequest,
  CreateVectorBucketRequest,
  GetIndexRequest,
  GetVectorBucketRequest,
  PutInputVector,
  PutVectorsRequest,
  QueryVectorsRequest,
  VectorData
}

private[storage] object AwsCall:
  def apply[A](operation: String)(body: => StorageResult[A]): StorageResult[A] =
    try body
    catch
      case e: AwsServiceException =>
        val status = e.statusCode()
        val kind =
          if status == 404 then FailureKind.Missing
          else if status == 409 || status == 412 then FailureKind.Conflict
          else if e.isThrottlingException || status == 408 || status == 429 || status >= 500
          then FailureKind.Transient
          else FailureKind.Rejected
        Left(StorageFailure(kind, operation, s"AWS HTTP $status"))
      case _: ApiCallAttemptTimeoutException | _: ApiCallTimeoutException | _: IOException =>
        Left(StorageFailure(FailureKind.Transient, operation, "request interrupted or timed out"))
      case e: SdkClientException =>
        val kind = e.getCause match
          case _: IOException => FailureKind.Transient
          case _ => FailureKind.Rejected
        Left(StorageFailure(kind, operation, "AWS SDK client failure"))

  def malformed[A](operation: String): StorageResult[A] =
    Left(StorageFailure(FailureKind.Rejected, operation, "malformed service response"))

/** With `listBeforeGet`, `get` first lists `prefix = key, maxKeys = 1` and matches the exact key,
  * so absence never depends on GetObject's 404-versus-403 choice (which follows s3:ListBucket). A
  * listed key is then read; any GetObject error, including 403 and 404, is a failure. General
  * purpose buckets list keys in lexicographic order, so an existing key is the first result. The
  * caller needs s3:ListBucket for an `s3:prefix` that matches the full key. Without the flag, the
  * historical behaviour is kept: GetObject 404 reads as missing.
  */
final class AwsObjectStore(client: S3Client, bucket: String, listBeforeGet: Boolean = false)
    extends ObjectStore:
  def put(
      key: ObjectKey,
      payload: Array[Byte],
      source: ObjectSource,
      contentType: String
  ): StorageResult[WriteOutcome] =
    val digest = Storage.sha256(payload)
    val checksum = Base64.getEncoder.encodeToString(java.util.HexFormat.of().parseHex(digest))
    val metadata = Map("sha256" -> digest, "source" -> source.encoded).asJava
    AwsCall("s3-put") {
      val request = PutObjectRequest
        .builder()
        .bucket(bucket)
        .key(key.value)
        .contentType(contentType)
        .checksumSHA256(checksum)
        .metadata(metadata)
        .ifNoneMatch("*")
        .build()
      try
        val _ = client.putObject(request, RequestBody.fromBytes(payload))
        Right(WriteOutcome.Inserted)
      catch
        case e: S3Exception if e.statusCode() == 412 =>
          val existing = client.headObject(
            HeadObjectRequest
              .builder()
              .bucket(bucket)
              .key(key.value)
              .build()
          )
          if existing.metadata() == metadata && existing.contentLength() == payload.length.toLong &&
            existing.contentType() == contentType
          then Right(WriteOutcome.AlreadyPresent)
          else Left(StorageFailure(FailureKind.Conflict, "s3-put", "object key already exists"))
        case e: S3Exception if e.statusCode() == 409 =>
          Left(StorageFailure(FailureKind.Transient, "s3-put", "conflicting conditional write"))
    }

  def get(key: ObjectKey, maxBytes: Int): StorageResult[Option[Array[Byte]]] =
    if maxBytes < 1 || maxBytes > 64 * 1024 * 1024 then
      Storage.invalid("s3-get", "maxBytes must be in 1–64 MiB")
    else if listBeforeGet then
      listed(key).flatMap { present =>
        if present then AwsCall("s3-get")(read(key, maxBytes)) else Right(None)
      }
    else
      AwsCall("s3-get") {
        try read(key, maxBytes)
        catch case e: S3Exception if e.statusCode() == 404 => Right(None)
      }

  private def listed(key: ObjectKey): StorageResult[Boolean] =
    AwsCall("s3-list") {
      val response = client.listObjectsV2(
        ListObjectsV2Request
          .builder()
          .bucket(bucket)
          .prefix(key.value)
          .maxKeys(1)
          .build()
      )
      Right(Option(response.contents()).exists(_.asScala.exists(_.key() == key.value)))
    }

  private def read(key: ObjectKey, maxBytes: Int): StorageResult[Option[Array[Byte]]] =
    val stream = client.getObject(
      GetObjectRequest
        .builder()
        .bucket(bucket)
        .key(key.value)
        .build()
    )
    try
      if stream.response().contentLength() > maxBytes.toLong then
        stream.abort()
        Storage.invalid("s3-get", "object exceeds requested byte bound")
      else
        val bytes = stream.readNBytes(maxBytes + 1)
        if bytes.length > maxBytes then
          stream.abort()
          Storage.invalid("s3-get", "object exceeds requested byte bound")
        else if !Option(stream.response().metadata().get("sha256"))
            .contains(Storage.sha256(bytes))
        then AwsCall.malformed("s3-get")
        else Right(Some(bytes))
    finally stream.close()

final class AwsOperationalStore(
    client: DynamoDbClient,
    tableNames: Map[OperationalTable, String]
) extends OperationalStore:
  require(tableNames.keySet == OperationalTable.values.toSet, "all operational tables are required")
  require(
    tableNames.values.toSet.size == tableNames.size,
    "operational table names must be distinct"
  )
  require(tableNames.values.forall(_.matches("[A-Za-z0-9_.-]{3,255}")), "invalid table name")

  def put(table: OperationalTable, record: OperationalRecord): StorageResult[WriteOutcome] =
    val item = keyAttributes(record.key) ++ Map("payload" -> text(record.json)) ++
      record.expiresAtEpochSeconds.map(at => "expiresAt" -> AttributeValue.fromN(at.toString))
    AwsCall("dynamodb-put") {
      try
        val _ = client.putItem(
          PutItemRequest
            .builder()
            .tableName(tableNames(table))
            .item(item.asJava)
            .conditionExpression("attribute_not_exists(pk)")
            .build()
        )
        Right(WriteOutcome.Inserted)
      catch
        case _: ConditionalCheckFailedException =>
          get(table, record.key).flatMap {
            case Some(existing) if existing == record => Right(WriteOutcome.AlreadyPresent)
            case Some(_) =>
              Left(StorageFailure(FailureKind.Conflict, "dynamodb-put", "key already exists"))
            case None =>
              Left(
                StorageFailure(FailureKind.Transient, "dynamodb-put", "key changed concurrently")
              )
          }
    }

  def get(table: OperationalTable, key: TableKey): StorageResult[Option[OperationalRecord]] =
    AwsCall("dynamodb-get") {
      val item = client
        .getItem(
          GetItemRequest
            .builder()
            .tableName(tableNames(table))
            .key(keyAttributes(key).asJava)
            .consistentRead(true)
            .build()
        )
        .item()
      if item.isEmpty then Right(None)
      else
        val payload = Option(item.get("payload")).flatMap(attribute => Option(attribute.s()))
        val ttl = Option(item.get("expiresAt"))
        val expiration = ttl.flatMap(attribute => Option(attribute.n())).flatMap(_.toLongOption)
        if payload.isEmpty || (ttl.isDefined && expiration.isEmpty)
        then AwsCall.malformed("dynamodb-get")
        else Right(payload.map(json => OperationalRecord(key, json, expiration)))
    }

  private def keyAttributes(key: TableKey): Map[String, AttributeValue] =
    Map("pk" -> text(key.partition), "sk" -> text(key.sort))

  private def text(value: String): AttributeValue = AttributeValue.fromS(value)

final class AwsGraphIngestion(
    client: NeptunedataClient,
    bucket: String,
    region: String,
    loaderRoleArn: String
) extends GraphIngestion:
  def start(staged: StagedGraph): StorageResult[GraphLoadJob] =
    val prefix = staged.manifest.sourcePrefix
    val prefixPattern = s"graph/v1/${staged.manifest.runId}/neptune/[a-f0-9]{64}/"
    if !IdKinds.Run.isValid(staged.manifest.runId) || !prefix.matches(prefixPattern) then
      Storage.invalid("neptune-start", "invalid staged graph prefix")
    else
      AwsCall("neptune-start") {
        val result = client.startLoaderJob(
          StartLoaderJobRequest
            .builder()
            .source(s"s3://$bucket/$prefix")
            .format("opencypher")
            .s3BucketRegion(region)
            .iamRoleArn(loaderRoleArn)
            .mode("AUTO")
            .failOnError(true)
            .parallelism("LOW")
            .queueRequest(false)
            .userProvidedEdgeIds(true)
            .updateSingleCardinalityProperties(true)
            .build()
        )
        val loadId = Option(result.payload())
          .flatMap(payload => Option(payload.get("loadId")))
          .filter(_.matches("[A-Za-z0-9-]{1,100}"))
        loadId
          .map(GraphLoadJob(_))
          .toRight(
            StorageFailure(FailureKind.Rejected, "neptune-start", "missing load ID")
          )
      }

  def status(job: GraphLoadJob): StorageResult[GraphLoadStatus] =
    if !job.id.matches("[A-Za-z0-9-]{1,100}") then
      Storage.invalid("neptune-status", "invalid load ID")
    else
      AwsCall("neptune-status") {
        val result = client.getLoaderJobStatus(
          GetLoaderJobStatusRequest
            .builder()
            .loadId(job.id)
            .details(true)
            .errors(false)
            .build()
        )
        Try(result.payload().asMap().get("overallStatus").asMap()).toOption match
          case Some(overall) =>
            Try(overall.get("status").asString()).toOption match
              case Some(state) =>
                val names = Vector("parsingErrors", "datatypeMismatchErrors", "insertErrors")
                val errors = Try(
                  names.map(name => overall.get(name).asNumber().longValue())
                ).toOption.map(_.sum)
                Right(GraphLoadStatus(state, errors))
              case None => AwsCall.malformed("neptune-status")
          case None => AwsCall.malformed("neptune-status")
      }

/** Construct with a client authenticated as a query-only runtime role, separate from the loader. */
final class AwsGraphRead(readOnlyClient: NeptunedataClient) extends GraphRead:
  def researcher(researcherId: String): StorageResult[String] =
    query(
      "MATCH (r:Researcher) WHERE id(r) = $researcherId " +
        "RETURN id(r) AS researcherId, r.displayLabel AS name, r.metricsByWindow AS metrics LIMIT 1",
      researcherId
    )

  def coauthorships(researcherId: String, limit: Int): StorageResult[String] =
    if limit < 1 || limit > 100 then
      Storage.invalid("neptune-query", "coauthorship limit must be 1–100")
    else
      // Neptune requires a static LIMIT. This value is a range-checked Int.
      query(
        "MATCH (r:Researcher)-[e:COAUTHORED_WITH]-(c:Researcher) " +
          "WHERE id(r) = $researcherId RETURN id(c) AS researcherId, id(e) AS edgeId, " +
          "e.jointPublicationCount AS jointPublicationCount, e.firstCollaborationYear AS firstYear, " +
          "e.lastCollaborationYear AS lastYear, e.windowStartYear AS windowStartYear, " +
          "e.windowEndYear AS windowEndYear, e.evidencePointer AS evidencePointer, " +
          "e.representativeWorkIds AS workIds, e.representativeWorkIdsJson AS workIdsJson " +
          "ORDER BY e.jointPublicationCount DESC, id(e) " +
          s"LIMIT $limit",
        researcherId
      )

  private def query(statement: String, researcherId: String): StorageResult[String] =
    if !IdKinds.Researcher.isValid(researcherId) then
      Storage.invalid("neptune-query", "invalid researcher ID")
    else
      AwsCall("neptune-query") {
        val result = readOnlyClient.executeOpenCypherQuery(
          ExecuteOpenCypherQueryRequest
            .builder()
            .openCypherQuery(statement)
            .parameters(ujson.write(ujson.Obj("researcherId" -> researcherId)))
            .build()
        )
        val json = Option(result.results()).filter(_.isList).map(_.toString)
        json.toRight(StorageFailure(FailureKind.Rejected, "neptune-query", "missing results list"))
      }

final class AwsVectorIngestion(client: S3VectorsClient, val bucketName: String)
    extends VectorIngestion:
  def createBucket(): StorageResult[WriteOutcome] =
    AwsCall("s3vectors-create-bucket") {
      try
        val _ = client.createVectorBucket(
          CreateVectorBucketRequest
            .builder()
            .vectorBucketName(bucketName)
            .build()
        )
        Right(WriteOutcome.Inserted)
      catch
        case _: ConflictException =>
          val _ = client.getVectorBucket(
            GetVectorBucketRequest
              .builder()
              .vectorBucketName(bucketName)
              .build()
          )
          Right(WriteOutcome.AlreadyPresent)
    }

  def createIndex(config: VectorIndexConfig): StorageResult[WriteOutcome] =
    AwsCall("s3vectors-create-index") {
      val indexName = config.index.indexName
      try
        val _ = client.createIndex(
          CreateIndexRequest
            .builder()
            .vectorBucketName(bucketName)
            .indexName(indexName)
            .dimension(config.dimension)
            .distanceMetric("cosine")
            .dataType("float32")
            .build()
        )
        Right(WriteOutcome.Inserted)
      catch
        case _: ConflictException =>
          val existing = client
            .getIndex(
              GetIndexRequest
                .builder()
                .vectorBucketName(bucketName)
                .indexName(indexName)
                .build()
            )
            .index()
          if existing != null && existing.dimension() == config.dimension &&
            existing.distanceMetricAsString() == "cosine" &&
            existing.dataTypeAsString() == "float32" &&
            Option(existing.metadataConfiguration()).forall(_.nonFilterableMetadataKeys().isEmpty)
          then Right(WriteOutcome.AlreadyPresent)
          else
            Left(
              StorageFailure(
                FailureKind.Conflict,
                "s3vectors-create-index",
                "existing index has a different configuration"
              )
            )
    }

  def put(index: VectorIndex, vectors: Vector[Embedding]): StorageResult[Unit] =
    if vectors.isEmpty || vectors.size > 100 ||
      vectors.exists(e => e.values.isEmpty || e.values.size > 4096 || e.values.exists(!_.isFinite))
    then Storage.invalid("s3vectors-put", "expected a nonempty bounded batch with finite vectors")
    else
      Storage.fold(vectors, ())((_, e) => VectorMetadata.validate(index, e.metadata)).flatMap { _ =>
        AwsCall("s3vectors-put") {
          val entries = vectors.map { embedding =>
            PutInputVector
              .builder()
              .key(embedding.key)
              .data(AwsVectorData.data(embedding.values))
              .metadata(AwsVectorData.document(embedding.metadata.fields))
              .build()
          }
          val _ = client.putVectors(
            PutVectorsRequest
              .builder()
              .vectorBucketName(bucketName)
              .indexName(index.indexName)
              .vectors(entries.asJava)
              .build()
          )
          Right(())
        }
      }

final class AwsVectorRead(client: S3VectorsClient, bucketName: String) extends VectorRead:
  def query(config: VectorIndexConfig, search: VectorSearch): StorageResult[Vector[VectorHit]] =
    VectorBounds.search(config, search).flatMap { _ =>
      AwsCall("s3vectors-query") {
        val filters = search.equalsFilters.map((field, value) => field.field -> value)
        val request = QueryVectorsRequest
          .builder()
          .vectorBucketName(bucketName)
          .indexName(config.index.indexName)
          .topK(search.topK)
          .queryVector(AwsVectorData.data(search.values))
          .returnDistance(true)
          .returnMetadata(true)
        if filters.nonEmpty then
          val _ = request.filter(AwsVectorData.document(filters))
        val response = client.queryVectors(request.build())
        Storage.fold(response.vectors().asScala.toVector, Vector.empty[VectorHit]) { (hits, v) =>
          val fields = Try(
            v.metadata().asMap().asScala.toMap.map((k, value) => k -> value.asString())
          ).toOption
          val distance = Option(v.distance()).map(_.doubleValue()).filter(_.isFinite)
          (fields, distance, Option(v.key())) match
            case (Some(f), Some(d), Some(key)) =>
              for
                metadata <- VectorMetadata.parse(f)
                _ <- VectorMetadata.validate(config.index, metadata)
              yield hits :+ VectorHit(key, d, metadata)
            case _ => AwsCall.malformed("s3vectors-query")
        }
      }
    }

private object AwsVectorData:
  def data(values: Vector[Float]): VectorData =
    VectorData.fromFloat32(values.map(java.lang.Float.valueOf).asJava)

  def document(fields: Map[String, String]): Document =
    Document.fromMap(fields.map((k, value) => k -> Document.fromString(value)).asJava)
