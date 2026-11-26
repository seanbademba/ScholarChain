package io.scholarchain.services

import io.scholarchain.core.{EdgeClass, GraphWindow, IdKinds}
import io.scholarchain.storage.{FailureKind, GraphDirection, StorageFailure}

import java.nio.charset.StandardCharsets.UTF_8
import java.security.{MessageDigest, SecureRandom}
import java.util.{Base64, HexFormat}
import javax.crypto.Mac
import javax.crypto.spec.SecretKeySpec
import scala.util.Try
import upickle.default.{ReadWriter, macroRW}

private[services] enum Role(val wire: String):
  case Query extends Role("query")
  case Jobs extends Role("jobs")
  case Read extends Role("read")

private[services] final case class ApiError(
    status: Int,
    code: String,
    message: String,
    retryable: Boolean = false
)

private[services] object ApiError:
  val invalid = ApiError(400, "INVALID_REQUEST", "The request is malformed or exceeds its bounds.")
  val unauthorized = ApiError(401, "UNAUTHENTICATED", "A valid bearer token is required.")
  val forbidden = ApiError(403, "FORBIDDEN", "The caller does not have access to this operation.")
  val missing = ApiError(404, "NOT_FOUND", "The requested record is unavailable.")
  val conflict = ApiError(409, "CONFLICT", "The request key or resource state conflicts.")
  val unsupported = ApiError(
    422,
    "UNSUPPORTED_CONSTRAINT",
    "The selected workflow does not support these constraints."
  )
  val busy = ApiError(429, "CAPACITY_EXCEEDED", "The service is at its execution limit.", true)
  val downstream = ApiError(502, "DOWNSTREAM_FAILURE", "A downstream dependency failed.", true)
  val unavailable = ApiError(503, "UNAVAILABLE", "The service is temporarily unavailable.", true)
  val timeout = ApiError(504, "DEADLINE_EXCEEDED", "The operation exceeded its time limit.", true)
  val internal = ApiError(500, "INTERNAL_ERROR", "The service could not complete the request.")
  given ReadWriter[ApiError] = macroRW

  def backend(error: StorageFailure): ApiError = error.kind match
    case FailureKind.Invalid => unsupported
    case FailureKind.Conflict => conflict
    case FailureKind.Missing => missing
    case FailureKind.Transient => downstream
    case FailureKind.Rejected => downstream

private[services] type ApiResult[A] = Either[ApiError, A]

private[services] object Identifiers:
  private val rng = SecureRandom()
  def hash(value: String): String =
    HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(value.getBytes(UTF_8)))
  def fresh(): String =
    val bytes = new Array[Byte](16)
    rng.nextBytes(bytes)
    HexFormat.of().formatHex(bytes)
  def trace(value: String): Boolean = value.matches("[A-Za-z0-9][A-Za-z0-9._:-]{0,79}")
  def query(value: String): Boolean = value.matches("qry-[0-9a-f]{64}")
  def job(value: String): Boolean = value.matches("job-[0-9a-f]{64}")

private[services] enum Access:
  case Submit, Jobs, Read

private[services] final case class Principal(id: String, rights: Set[Access])
private[services] final case class TokenDigest(digest: Array[Byte], principal: Principal)

private[services] final class Authorizer(entries: Vector[TokenDigest]):
  require(entries.nonEmpty && entries.size <= 64)
  require(
    entries.forall(e => e.digest.length == 32 && e.principal.id.matches("[A-Za-z0-9_-]{1,64}"))
  )
  require(entries.map(e => HexFormat.of().formatHex(e.digest)).distinct.size == entries.size)
  private val tokens = entries.map(e => TokenDigest(e.digest.clone(), e.principal))

  def check(header: Option[String], access: Access): ApiResult[Principal] =
    val token = header
      .filter(_.startsWith("Bearer "))
      .map(_.drop(7))
      .filter(_.matches("[A-Za-z0-9._~-]{32,256}"))
    token
      .flatMap { value =>
        val supplied = HexFormat.of().parseHex(Identifiers.hash(value))
        tokens.filter(e => MessageDigest.isEqual(e.digest, supplied)).headOption.map(_.principal)
      }
      .toRight(ApiError.unauthorized)
      .flatMap { caller =>
        Either.cond(caller.rights(access), caller, ApiError.forbidden)
      }

private[services] final case class QueryInput(question: String, asynchronous: Boolean)

private[services] object QueryInput:
  private val keys = Set("question", "mode", "constraints", "analysis", "retrieval", "output")
  private val scopes =
    Vector("topics" -> "topic", "venues" -> "venue", "institutions" -> "institution")

  def read(value: ujson.Value, preferAsync: Boolean): ApiResult[QueryInput] =
    Try {
      val fields = value.obj
      require(fields.keySet.subsetOf(keys))
      val question = fields("question").str.trim
      require(question.nonEmpty && question.length <= 1500)
      val mode = fields.get("mode").map(_.str)
      require(mode.forall(Set("synchronous", "asynchronous")))
      val constraints = fields.get("constraints").map(_.obj.toMap).getOrElse(Map.empty)
      require(constraints.keySet.subsetOf(Set("yearFrom", "yearTo") ++ scopes.map(_._1)))
      val years = Vector("yearFrom", "yearTo").map(key => constraints.get(key).map(_.num))
      val scopeValues = scopes.map { (field, marker) =>
        marker -> constraints.get(field).fold(Vector.empty[String])(_.arr.toVector.map(_.str.trim))
      }
      require(
        scopeValues
          .flatMap(_._2)
          .forall(v =>
            v.nonEmpty && v.length <= 150 && !v.exists(c =>
              c == '"' || c == '“' || c == '”' || Character.isISOControl(c)
            )
          )
      )
      val sections = Vector("analysis", "retrieval", "output").map(key =>
        fields.get(key).map(_.obj.toMap).getOrElse(Map.empty)
      )
      val supportedOutput = sections(2).forall((key, content) =>
        Set("includeEvidence", "includeScores", "includeUncertainty")(key) && content == ujson.Bool(
          true
        )
      )
      val boundedWindow = years match
        case Vector(None, None) => Some("")
        case Vector(Some(from), Some(to))
            if from.isValidInt && to.isValidInt &&
              GraphWindow.validate("query", GraphWindow(from.toInt, to.toInt)).isEmpty =>
          Some(s" ${from.toInt}–${to.toInt}")
        case _ => None
      if scopeValues.exists(_._2.size > 1) || boundedWindow.isEmpty ||
        sections(0).nonEmpty || sections(1).nonEmpty || !supportedOutput ||
        preferAsync && mode.contains("synchronous")
      then Left(ApiError.unsupported)
      else
        val qualifiers =
          scopeValues.flatMap((marker, values) => values.map(v => s""" $marker "$v""""))
        val compiled = question.stripSuffix("?") + boundedWindow.get + qualifiers.mkString
        Right(QueryInput(compiled, preferAsync || mode.contains("asynchronous")))
    }.getOrElse(Left(ApiError.invalid))

private[services] final case class Neighborhood(
    direction: GraphDirection,
    depth: Int,
    edges: Vector[EdgeClass],
    limit: Int,
    cursor: Option[String]
):
  def scope(owner: String, node: String): Vector[String] =
    Vector(owner, node, direction.toString, depth.toString) ++ edges.map(_.wire) :+ limit.toString

private[services] object Neighborhood:
  private val allowed = Set(
    EdgeClass.CoauthoredWith,
    EdgeClass.Authored,
    EdgeClass.HasTopic,
    EdgeClass.AffiliatedWith,
    EdgeClass.PublishedIn
  )
  def read(params: Map[String, String]): ApiResult[Neighborhood] =
    val direction = params.getOrElse("direction", "both") match
      case "in" => Some(GraphDirection.Incoming)
      case "out" => Some(GraphDirection.Outgoing)
      case "both" => Some(GraphDirection.Both)
      case _ => None
    val edgeTypes = params.get("edgeTypes").fold(Vector(EdgeClass.CoauthoredWith)) { csv =>
      csv.split(",", -1).toVector.flatMap(s => allowed.find(_.wire.equalsIgnoreCase(s)))
    }
    val count = params.get("edgeTypes").fold(1)(_.split(",", -1).length)
    val parsed = for
      d <- direction
      depth <- params.getOrElse("depth", "1").toIntOption.filter(n => n >= 1 && n <= 3)
      limit <- params.getOrElse("limit", "20").toIntOption.filter(n => n >= 1 && n <= 200)
      if params.keySet.subsetOf(Set("direction", "depth", "limit", "edgeTypes", "cursor"))
      if edgeTypes.nonEmpty && edgeTypes.size == count && edgeTypes.distinct.size == count
    yield Neighborhood(d, depth, edgeTypes.sortBy(_.wire), limit, params.get("cursor"))
    parsed.toRight(ApiError.invalid)

private[services] final class CursorSigner(key: Array[Byte]):
  require(key.length >= 32 && key.length <= 64)
  private val signingKey = SecretKeySpec(key.clone(), "HmacSHA256")
  private val encoding = Base64.getUrlEncoder.withoutPadding()

  private def sign(scope: Vector[String], edgeId: String): Array[Byte] =
    val mac = Mac.getInstance("HmacSHA256")
    mac.init(signingKey)
    mac.doFinal(ujson.write(ujson.Arr.from(scope :+ edgeId)).getBytes(UTF_8))

  def encode(scope: Vector[String], edgeId: String): String =
    encoding.encodeToString(edgeId.getBytes(UTF_8)) + "." + encoding.encodeToString(
      sign(scope, edgeId)
    )

  def decode(scope: Vector[String], token: Option[String]): ApiResult[Option[String]] = token match
    case None => Right(None)
    case Some(value) =>
      Try {
        require(value.length <= 320)
        val Array(payload, signature) = value.split("\\.", -1): @unchecked
        val id = String(Base64.getUrlDecoder.decode(payload), UTF_8)
        require(IdKinds.GraphEdge.isValid(id))
        require(MessageDigest.isEqual(sign(scope, id), Base64.getUrlDecoder.decode(signature)))
        Some(id)
      }.toEither.left.map(_ => ApiError.invalid)
