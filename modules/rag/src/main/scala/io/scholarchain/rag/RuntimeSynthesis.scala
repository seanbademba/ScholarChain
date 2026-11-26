package io.scholarchain.rag

import io.scholarchain.core.*
import io.scholarchain.storage.*
import software.amazon.awssdk.awscore.exception.AwsServiceException
import software.amazon.awssdk.core.exception.SdkClientException
import software.amazon.awssdk.services.bedrockruntime.BedrockRuntimeClient
import software.amazon.awssdk.services.bedrockruntime.model.{
  ContentBlock,
  ConversationRole,
  ConverseRequest,
  InferenceConfiguration,
  Message,
  StopReason,
  SystemContentBlock
}

import java.nio.charset.StandardCharsets.UTF_8
import java.time.Duration
import scala.jdk.CollectionConverters.*
import scala.util.Try

final case class SynthesisResult(
    json: String,
    inputTokens: Option[Int] = None,
    outputTokens: Option[Int] = None
)

trait CollaborationSynthesizer:
  def modelId: String
  def generate(
      systemPrompt: String,
      factsJson: String,
      maximumTokens: Int
  ): StorageResult[SynthesisResult]

/** Inject an approved, least-privilege Bedrock client. The runtime never creates or configures one.
  */
final class BedrockCollaborationSynthesizer(client: BedrockRuntimeClient, val modelId: String)
    extends CollaborationSynthesizer:
  require(modelId.matches("[A-Za-z0-9][A-Za-z0-9._:/@+-]{0,255}"), "invalid configured model ID")

  def generate(
      systemPrompt: String,
      factsJson: String,
      maximumTokens: Int
  ): StorageResult[SynthesisResult] =
    if maximumTokens < 1 || maximumTokens > AnswerSynthesis.maxOutputTokens ||
      !AnswerSynthesis.boundedInput(systemPrompt, factsJson)
    then RuntimeBounds.invalid("synthesis request exceeds policy")
    else
      val input = Message
        .builder()
        .role(ConversationRole.USER)
        .content(ContentBlock.fromText(factsJson))
        .build()
      val inference =
        InferenceConfiguration.builder().maxTokens(maximumTokens).temperature(0.0f).build()
      val request = ConverseRequest
        .builder()
        .modelId(modelId)
        .system(SystemContentBlock.fromText(systemPrompt))
        .messages(input)
        .inferenceConfig(inference)
        .overrideConfiguration(c =>
          c.apiCallTimeout(Duration.ofSeconds(12))
            .apiCallAttemptTimeout(Duration.ofSeconds(8))
        )
        .build()
      try
        val response = Option(client.converse(request))
        val text = response
          .filter(_.stopReason() == StopReason.END_TURN)
          .flatMap(r => Option(r.output()))
          .flatMap(o => Option(o.message()))
          .filter(_.role() == ConversationRole.ASSISTANT)
          .flatMap { message =>
            val blocks = message.content().asScala.toVector
            blocks match
              case Vector(block) => Option(block.text())
              case _ => None
          }
        val usage = response.flatMap(r => Option(r.usage()))
        text
          .filter(_.length <= AnswerSynthesis.maxOutputBytes)
          .map(t =>
            SynthesisResult(
              t,
              usage.flatMap(u => Option(u.inputTokens()).map(_.intValue())),
              usage.flatMap(u => Option(u.outputTokens()).map(_.intValue()))
            )
          )
          .toRight(
            StorageFailure(FailureKind.Rejected, "bedrock-synthesis", "invalid structured response")
          )
      catch
        case error: AwsServiceException =>
          val status = error.statusCode()
          val kind = if status == 429 || status == 408 || status >= 500 then FailureKind.Transient
          else FailureKind.Rejected
          Left(StorageFailure(kind, "bedrock-synthesis", "service invocation failed"))
        case _: SdkClientException =>
          Left(StorageFailure(FailureKind.Transient, "bedrock-synthesis", "SDK invocation failed"))

private[rag] final case class ProposedClaim(id: String, text: String, evidenceIds: Vector[String])

private[rag] final case class VerificationEntry(
    claimId: String,
    status: VerificationStatus
)

private[rag] final case class VerifiedSynthesis(
    claims: Vector[AnswerClaim] = Vector.empty,
    decisions: Vector[VerificationEntry] = Vector.empty,
    attempts: Int = 0,
    inputTokens: Option[Long] = None,
    outputTokens: Option[Long] = None,
    issue: Option[String] = None,
    verificationAttempted: Boolean = false
)

private[rag] object AnswerSynthesis:
  val version = "collaboration-answer-v1"
  val maxOutputTokens = 4096
  val maxOutputBytes = 40 * 1024
  private val maxContextBytes = 26 * 1024
  private val maxAttempts = 2
  private val maxEvidencePerClaim = 48
  private val prompt = {
    val path = "/io/scholarchain/rag/collaboration-answer-v1.txt"
    scala.util.Using.resource(
      Option(getClass.getResourceAsStream(path)).getOrElse(
        throw new IllegalStateException("missing runtime answer prompt")
      )
    ) { bytes =>
      new String(bytes.readNBytes(2049), UTF_8).strip()
    }
  }

  def boundedInput(system: String, facts: String): Boolean =
    system.nonEmpty && system.length <= 2048 && facts.length <= maxContextBytes &&
      system.getBytes(UTF_8).length <= 2048 && facts.getBytes(UTF_8).length <= maxContextBytes

  def run(
      operation: QueryOperation,
      facts: Vector[CertifiedFact],
      model: CollaborationSynthesizer
  ): VerifiedSynthesis =
    val rows = facts.map(row =>
      ujson.Obj(
        "factId" -> row.id,
        "text" -> row.text,
        "evidenceIds" -> ujson.Arr.from(row.evidenceIds)
      )
    )
    val context = ujson.write(
      ujson.Obj(
        "schemaVersion" -> 1,
        "operation" -> operation.wire,
        "facts" -> ujson.Arr.from(rows)
      )
    )
    if facts.size > RuntimeBounds.maxFacts || !boundedInput(prompt, context) then
      VerifiedSynthesis(issue = Some("The evidence exceeded the answer context budget."))
    else
      def add(a: Option[Long], b: Option[Int]): Option[Long] =
        b.filter(n => n >= 0 && n <= 1000000).map(n => a.getOrElse(0L) + n).orElse(a)
      def invoke(attempt: Int, in: Option[Long], out: Option[Long]): VerifiedSynthesis =
        val result = model.generate(prompt, context, maxOutputTokens)
        result match
          case Right(answer) =>
            val updatedIn = add(in, answer.inputTokens)
            val updatedOut = add(out, answer.outputTokens)
            parse(answer.json) match
              case Some(claims) =>
                val checked = verify(claims, facts)
                checked.copy(
                  attempts = attempt,
                  inputTokens = updatedIn,
                  outputTokens = updatedOut,
                  verificationAttempted = true
                )
              case None if attempt < maxAttempts => invoke(attempt + 1, updatedIn, updatedOut)
              case None =>
                VerifiedSynthesis(
                  attempts = attempt,
                  inputTokens = updatedIn,
                  outputTokens = updatedOut,
                  issue = Some("The model did not return a valid structured answer.")
                )
          case Left(error) if error.kind == FailureKind.Transient && attempt < maxAttempts =>
            invoke(attempt + 1, in, out)
          case Left(_) =>
            VerifiedSynthesis(
              attempts = attempt,
              inputTokens = in,
              outputTokens = out,
              issue = Some("The approved synthesis model was unavailable.")
            )
      invoke(1, None, None)

  private def parse(body: String): Option[Vector[ProposedClaim]] =
    if body.length > maxOutputBytes || body.getBytes(UTF_8).length > maxOutputBytes then None
    else
      Try {
        val root = ujson.read(body).obj
        require(root.keySet == Set("schemaVersion", "claims") && root("schemaVersion").num == 1.0)
        val rows = root("claims").arr.toVector
        require(rows.size <= RuntimeBounds.maxFacts)
        val parsed = rows.map { value =>
          val row = value.obj
          require(row.keySet == Set("factId", "text", "evidenceIds"))
          val id = row("factId").str
          val text = row("text").str
          val evidence = row("evidenceIds").arr.toVector.map(_.str)
          require(
            id.matches("fact-v1-[a-f0-9]{64}") && text.nonEmpty && text.length <= 5000 &&
              evidence.size <= maxEvidencePerClaim && evidence.distinct == evidence &&
              evidence.forall(IdKinds.Evidence.isValid)
          )
          ProposedClaim(id, text, evidence)
        }
        require(parsed.map(_.id).distinct.size == parsed.size)
        parsed
      }.toOption

  private[rag] def verify(
      proposals: Vector[ProposedClaim],
      facts: Vector[CertifiedFact]
  ): VerifiedSynthesis =
    val candidates = facts.map(f => f.id -> f).toMap
    val knownEvidence = facts.flatMap(_.evidenceIds).toSet
    val checked = proposals.map { claim =>
      val known = candidates.get(claim.id)
      val decisions = known match
        case _ if claim.evidenceIds.exists(e => !knownEvidence(e)) => VerificationStatus.Unsupported
        case None => VerificationStatus.Unsupported
        case Some(fact) if claim.text != fact.text => VerificationStatus.Contradicted
        case Some(_) if claim.evidenceIds.isEmpty => VerificationStatus.Unsupported
        case Some(fact) if claim.evidenceIds.toSet == fact.evidenceIds.toSet =>
          VerificationStatus.Supported
        case Some(fact) if claim.evidenceIds.toSet.subsetOf(fact.evidenceIds.toSet) =>
          VerificationStatus.PartiallySupported
        case Some(_) => VerificationStatus.Contradicted
      claim.id -> decisions
    }
    val supported = checked.collect { case (id, VerificationStatus.Supported) => id }.toSet
    val claims = facts.filter(f => supported(f.id)).map { fact =>
      AnswerClaim(
        "claim-v1-" + fact.id.stripPrefix("fact-v1-"),
        fact.text,
        fact.evidenceIds,
        VerificationStatus.Supported
      )
    }
    val issue = if claims.isEmpty then Some("The answer did not contain verified claims.")
    else
      Option.when(claims.size < facts.size || checked.exists(_._2 != VerificationStatus.Supported))(
        "The answer includes only claims verified against the evidence bundle."
      )
    VerifiedSynthesis(
      claims,
      checked.map { case (id, status) => VerificationEntry(id, status) },
      issue = issue
    )
