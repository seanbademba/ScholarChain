package io.scholarchain.storage

import java.time.Duration
import scala.jdk.CollectionConverters.*
import scala.util.Try
import software.amazon.awssdk.awscore.AwsRequestOverrideConfiguration
import software.amazon.awssdk.services.dynamodb.DynamoDbClient
import software.amazon.awssdk.services.dynamodb.model.{
  AttributeValue,
  ConditionalCheckFailedException,
  GetItemRequest,
  PutItemRequest,
  QueryRequest
}

final case class ServiceStateRow(
    id: String,
    revision: Long,
    json: String,
    dueEpochMillis: Option[Long]
)

trait ServiceStateStore:
  def get(id: String): StorageResult[Option[ServiceStateRow]]
  def compareAndSet(expectedRevision: Option[Long], row: ServiceStateRow): StorageResult[Boolean]
  def due(nowEpochMillis: Long, limit: Int): StorageResult[Vector[ServiceStateRow]]

/** Durable Phase 10 state. Only scheduled job rows carry the sparse GSI keys. */
final class AwsServiceStateStore(client: DynamoDbClient, table: String, dueIndex: String)
    extends ServiceStateStore:
  private val namePattern = "[A-Za-z0-9_.-]{3,255}"
  require(
    table.matches(namePattern) && dueIndex.matches(namePattern),
    "invalid table or index name"
  )

  private val maxJsonBytes = 256 * 1024
  private val maxDueRows = 200
  private val dueShard = "due-v1"
  private val timeout = AwsRequestOverrideConfiguration
    .builder()
    .apiCallTimeout(Duration.ofMillis(750))
    .apiCallAttemptTimeout(Duration.ofMillis(600))
    .build()

  def get(id: String): StorageResult[Option[ServiceStateRow]] =
    val operation = "service-state-get"
    if !validId(id) then Storage.invalid(operation, "invalid state ID")
    else
      AwsCall(operation) {
        val result = client.getItem(
          GetItemRequest
            .builder()
            .tableName(table)
            .key(Map("id" -> AttributeValue.fromS(id)).asJava)
            .consistentRead(true)
            .overrideConfiguration(timeout)
            .build()
        )
        decode(operation) {
          Option.when(!result.item().isEmpty) {
            val row = readRow(result.item())
            require(row.id == id)
            row
          }
        }
      }

  def compareAndSet(expectedRevision: Option[Long], row: ServiceStateRow): StorageResult[Boolean] =
    val operation = "service-state-cas"
    val validTransition = expectedRevision match
      case None => row.revision == 0
      case Some(previous) =>
        previous >= 0 && previous < Long.MaxValue && row.revision == previous + 1
    if !validTransition || !validRow(row) then
      Storage.invalid(operation, "invalid state row or revision transition")
    else
      val base = Map(
        "id" -> AttributeValue.fromS(row.id),
        "revision" -> AttributeValue.fromN(row.revision.toString),
        "payload" -> AttributeValue.fromS(row.json)
      )
      val item = base ++ row.dueEpochMillis.toVector.flatMap { due =>
        Vector(
          "workShard" -> AttributeValue.fromS(dueShard),
          "dueEpochMillis" -> AttributeValue.fromN(due.toString)
        )
      }
      val builder = PutItemRequest
        .builder()
        .tableName(table)
        .item(item.asJava)
        .overrideConfiguration(timeout)
      val request = expectedRevision match
        case None =>
          builder
            .conditionExpression("attribute_not_exists(#id)")
            .expressionAttributeNames(Map("#id" -> "id").asJava)
        case Some(previous) =>
          builder
            .conditionExpression("#revision = :expected")
            .expressionAttributeNames(Map("#revision" -> "revision").asJava)
            .expressionAttributeValues(
              Map(":expected" -> AttributeValue.fromN(previous.toString)).asJava
            )
      AwsCall(operation) {
        // An ambiguous timeout never grants lease ownership. The persisted deadline
        // lets another worker recover an acknowledged or unacknowledged claim.
        try
          val _ = client.putItem(request.build())
          Right(true)
        catch case _: ConditionalCheckFailedException => Right(false)
      }

  def due(nowEpochMillis: Long, limit: Int): StorageResult[Vector[ServiceStateRow]] =
    val operation = "service-state-due"
    if nowEpochMillis < 0 || limit < 1 || limit > maxDueRows then
      Storage.invalid(operation, "invalid due query bounds")
    else
      AwsCall(operation) {
        val result = client.query(
          QueryRequest
            .builder()
            .tableName(table)
            .indexName(dueIndex)
            .keyConditionExpression("#shard = :shard AND #due <= :now")
            .expressionAttributeNames(
              Map("#shard" -> "workShard", "#due" -> "dueEpochMillis").asJava
            )
            .expressionAttributeValues(
              Map(
                ":shard" -> AttributeValue.fromS(dueShard),
                ":now" -> AttributeValue.fromN(nowEpochMillis.toString)
              ).asJava
            )
            .scanIndexForward(true)
            .limit(limit)
            .overrideConfiguration(timeout)
            .build()
        )
        decode(operation) {
          val items = result.items()
          require(items.size() <= limit)
          val rows = items.asScala.iterator.map(readRow).toVector
          require(
            rows.forall(_.dueEpochMillis.exists(_ <= nowEpochMillis)) &&
              rows.map(_.id).distinct.size == rows.size
          )
          rows.sortBy(row => (row.dueEpochMillis.get, row.id))
        }
      }

  private def readRow(item: java.util.Map[String, AttributeValue]): ServiceStateRow =
    val due = Option(item.get("dueEpochMillis")).map(_.n().toLong)
    val shard = Option(item.get("workShard")).map(_.s())
    require(shard == due.map(_ => dueShard))
    val row = ServiceStateRow(
      item.get("id").s(),
      item.get("revision").n().toLong,
      item.get("payload").s(),
      due
    )
    require(validRow(row))
    row

  private def validId(id: String): Boolean =
    id != null && id.matches("[a-zA-Z0-9_.:-]{1,256}")

  private def validRow(row: ServiceStateRow): Boolean =
    validId(row.id) && row.revision >= 0 && row.dueEpochMillis.forall(_ >= 0) &&
      row.json != null && row.json.length <= maxJsonBytes && Storage
        .bytes(row.json)
        .length <= maxJsonBytes &&
      Try(ujson.read(row.json).obj).isSuccess

  private def decode[A](operation: String)(body: => A): StorageResult[A] =
    Try(body).toOption.toRight(
      StorageFailure(FailureKind.Rejected, operation, "malformed service state response")
    )
