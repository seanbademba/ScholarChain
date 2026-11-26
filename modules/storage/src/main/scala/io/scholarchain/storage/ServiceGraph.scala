package io.scholarchain.storage

import io.scholarchain.core.{EdgeClass, GraphNode, IdKinds, NodeClass, Provenance}

import java.time.Duration
import scala.collection.immutable.SortedMap
import scala.jdk.CollectionConverters.*
import scala.util.Try
import software.amazon.awssdk.awscore.AwsRequestOverrideConfiguration
import software.amazon.awssdk.core.document.Document
import software.amazon.awssdk.services.neptunedata.NeptunedataClient
import software.amazon.awssdk.services.neptunedata.model.ExecuteOpenCypherQueryRequest

enum GraphDirection:
  case Incoming, Outgoing, Both

final case class ServiceGraphNeighbor(
    edgeId: String,
    nodeId: String,
    edgeType: EdgeClass,
    distance: Int
)

trait ServiceGraphRead:
  def node(nodeId: String): StorageResult[Option[GraphNode]]
  def neighbors(
      nodeId: String,
      direction: GraphDirection,
      depth: Int,
      edgeTypes: Vector[EdgeClass],
      limit: Int,
      after: Option[String]
  ): StorageResult[Vector[ServiceGraphNeighbor]]

/** Parameterized read queries over the Phase 7 graph. Supply a read-only Neptune client. */
final class AwsServiceGraphRead(client: NeptunedataClient, runId: String) extends ServiceGraphRead:
  private val operation = "neptune-service-graph"
  private val maxDepth = 3
  private val maxRows = 200
  private val timeout = AwsRequestOverrideConfiguration
    .builder()
    .apiCallTimeout(Duration.ofMillis(750))
    .apiCallAttemptTimeout(Duration.ofMillis(600))
    .build()
  private val provenanceFields =
    Set(
      "sourceDataset",
      "sourceRecordId",
      "sourceSnapshot",
      "runId",
      "codeVersion",
      "schemaVersion"
    )
  private val propertyPattern = "[A-Za-z][A-Za-z0-9_]{0,63}"
  private val nodeStatement =
    "MATCH (n) WHERE id(n) = $nodeId AND n.runId = $runId " +
      "RETURN id(n) AS nodeId, labels(n) AS labels, " +
      "removeKeyFromMap(properties(n), 'metricsByWindow') AS properties LIMIT 1"

  def node(nodeId: String): StorageResult[Option[GraphNode]] =
    if !validId(nodeId) then invalid("invalid graph node ID")
    else
      query(nodeStatement, ujson.Obj("nodeId" -> nodeId, "runId" -> runId), 1).flatMap { rows =>
        decode {
          rows.headOption.map { row =>
            val labels = row("labels").asList()
            require(labels.size() == 1)
            val nodeType = NodeClass.values.find(_.toString == labels.get(0).asString()).get
            val props = row("properties")
            val provenance = Provenance(
              field(props, "sourceDataset", 256),
              field(props, "sourceRecordId", 2048),
              field(props, "sourceSnapshot", 256),
              field(props, "runId", 128),
              field(props, "codeVersion", 256),
              integer(props, "schemaVersion")
            )
            val publicProps = props
              .asMap()
              .asScala
              .iterator
              .filterNot((name, _) => provenanceFields(name) || name == "displayLabel")
              .toVector
            require(publicProps.size <= 64)
            val properties = SortedMap.from(publicProps.map { (name, value) =>
              require(name.matches(propertyPattern))
              val text = value.asString()
              require(text.length <= 8192)
              name -> text
            })
            val record = GraphNode(
              field(row, "nodeId", 2048),
              nodeType,
              field(props, "displayLabel", 8192),
              properties,
              provenance
            )
            require(
              record.nodeId == nodeId && provenance.runId == runId &&
                GraphNode.validate(record).isEmpty
            )
            record
          }
        }
      }

  def neighbors(
      nodeId: String,
      direction: GraphDirection,
      depth: Int,
      edgeTypes: Vector[EdgeClass],
      limit: Int,
      after: Option[String]
  ): StorageResult[Vector[ServiceGraphNeighbor]] =
    if !validId(nodeId) || direction == null || depth < 1 || depth > maxDepth ||
      edgeTypes.isEmpty || edgeTypes.distinct.size != edgeTypes.size ||
      edgeTypes.exists(_ == null) || limit < 1 || limit > maxRows ||
      !after.forall(IdKinds.GraphEdge.isValid)
    then invalid("invalid neighborhood request")
    else
      val parameters = ujson.Obj(
        "nodeId" -> nodeId,
        "runId" -> runId,
        "after" -> after.getOrElse("")
      )
      query(neighborhoodStatement(direction, depth, edgeTypes, limit), parameters, limit).flatMap {
        rows =>
          if rows.isEmpty && after.isEmpty then
            node(nodeId).flatMap {
              case Some(_) => Right(Vector.empty)
              case None =>
                Left(StorageFailure(FailureKind.Missing, operation, "graph node not found"))
            }
          else
            decode {
              val result = rows.map { row =>
                val edgeId = field(row, "edgeId", 128)
                val neighbor = field(row, "nodeId", 2048)
                val edgeType = edgeTypes.find(_.label == field(row, "edgeType", 64)).get
                val distance = integer(row, "distance")
                require(
                  IdKinds.GraphEdge.isValid(edgeId) && after.forall(_ < edgeId) &&
                    validId(neighbor) && neighbor != nodeId && distance >= 1 && distance <= depth
                )
                ServiceGraphNeighbor(edgeId, neighbor, edgeType, distance)
              }
              val ids = result.map(_.edgeId)
              require(ids == ids.distinct.sorted)
              result
            }
      }

  private def neighborhoodStatement(
      direction: GraphDirection,
      depth: Int,
      edgeTypes: Vector[EdgeClass],
      limit: Int
  ): String =
    // The only syntax choices are enums and prechecked numeric bounds. Caller IDs,
    // run and keyset values always go through the Neptune parameters field.
    val labels = edgeTypes.map(_.label).sorted.mkString("|")
    val orientation = direction match
      case GraphDirection.Both => ""
      case _ =>
        val endpoint = if direction == GraphDirection.Outgoing then "startNode" else "endNode"
        "AND size([i IN range(0, length(p) - 1) WHERE " +
          "type(relationships(p)[i]) = 'COAUTHORED_WITH' OR " +
          s"id($endpoint(relationships(p)[i])) = id(nodes(p)[i])]) = length(p) "
    s"MATCH p = (origin)-[:$labels*1..$depth]-(target) WHERE " +
      "id(origin) = $nodeId AND id(target) <> $nodeId " +
      "AND size([v IN nodes(p) WHERE v.runId = $runId]) = size(nodes(p)) " +
      "AND size([r IN relationships(p) WHERE r.runId = $runId]) = length(p) " +
      orientation +
      "WITH last(relationships(p)) AS edge, target, length(p) AS distance " +
      "WHERE id(edge) > $after " +
      // Distance is always one digit. Group by terminal relationship, choosing
      // its shortest witness and then the endpoint ID as a stable tiebreaker.
      "WITH id(edge) AS edgeId, type(edge) AS edgeType, " +
      "min(toString(distance) + ':' + id(target)) AS witness " +
      "RETURN edgeId, edgeType, substring(witness, 2) AS nodeId, " +
      s"toInteger(substring(witness, 0, 1)) AS distance ORDER BY edgeId LIMIT $limit"

  private def query(
      statement: String,
      params: ujson.Obj,
      limit: Int
  ): StorageResult[Vector[Document]] =
    if !IdKinds.Run.isValid(runId) then invalid("invalid graph run ID")
    else
      AwsCall(operation) {
        val request = ExecuteOpenCypherQueryRequest
          .builder()
          .openCypherQuery("USING QUERY:TIMEOUTMILLISECONDS 450 " + statement)
          .parameters(ujson.write(params))
          .overrideConfiguration(timeout)
          .build()
        val result = client.executeOpenCypherQuery(request)
        decode {
          val rows = result.results().asList()
          require(rows.size() <= limit)
          rows.asScala.toVector
        }
      }

  private def validId(id: String): Boolean =
    id != null && id.length <= 2048 &&
      NodeClass.values.exists(nodeType => IdKinds.forNode(nodeType).exists(_.isValid(id)))

  extension (row: Document) private def apply(name: String): Document = row.asMap().get(name)

  private def integer(row: Document, name: String): Int =
    new java.math.BigDecimal(row(name).asNumber().toString).intValueExact()

  private def field(row: Document, name: String, max: Int): String =
    val value = row(name).asString()
    require(value.length <= max && !value.isBlank)
    value

  private def decode[A](body: => A): StorageResult[A] =
    Try(body).toOption.toRight(
      StorageFailure(FailureKind.Rejected, operation, "malformed graph response")
    )

  private def invalid[A](detail: String): StorageResult[A] = Storage.invalid(operation, detail)
