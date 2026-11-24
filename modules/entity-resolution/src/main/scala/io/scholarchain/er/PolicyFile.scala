package io.scholarchain.er

import java.nio.charset.StandardCharsets
import java.nio.file.{Files, Paths}

import scala.jdk.CollectionConverters.*

import com.typesafe.config.{Config, ConfigFactory}

import io.scholarchain.core.*

/** A parsed, versioned policy file (HOCON). It holds every policy number except the thresholds, the
  * policy version and the candidate cap, which come from the core `ErConfig`.
  *
  * @param sha256
  *   hash of the canonical content, see [[PolicyFile.canonical]]. It goes into the run manifest, so
  *   a changed policy changes the run ID.
  */
final case class PolicyFile(
    fileVersion: String,
    sha256: String,
    adjudicationBudget: Int,
    defaultReliability: Double,
    sourceReliability: Map[String, Double],
    weights: Weights
)

object PolicyFile:

  /** Classpath name of the bundled policy file. */
  val BundledResource = "er-policy-v1.conf"

  /** Canonical text of a policy: one `path=value` line per leaf, sorted by path. Numbers are
    * normalized (no trailing zeros), so comments, layout and number spelling do not matter.
    */
  def canonical(c: Config): String =
    c.entrySet.asScala.toVector
      .map(e => e.getKey -> e.getValue.unwrapped)
      .sortBy(_._1)
      .map { (k, v) =>
        val text = v match
          case n: java.lang.Number =>
            new java.math.BigDecimal(n.toString).stripTrailingZeros.toPlainString
          case other => other.toString
        s"$k=$text"
      }
      .mkString("\n")

  def parse(c: Config): Either[String, PolicyFile] =
    try
      val sha = Hashing.sha256Hex(canonical(c).getBytes(StandardCharsets.UTF_8))
      val w = c.getConfig("weights")
      val h = c.getConfig("hard-confidence")
      val u = c.getConfig("unresolved-confidence")
      val k = c.getConfig("work")
      val reliability = c.getConfig("source-reliability")
      val weights = Weights(
        bias = w.getDouble("bias"),
        nameExact = w.getDouble("name-exact"),
        initialsCompatible = w.getDouble("initials-compatible"),
        nameSimilarityScale = w.getDouble("name-similarity-scale"),
        nameSimilarityFloor = w.getDouble("name-similarity-floor"),
        blockPenalty = w.getDouble("block-penalty"),
        coauthorJaccard = w.getDouble("coauthor-jaccard"),
        sharedCoauthor = w.getDouble("shared-coauthor"),
        sharedCoauthorCap = w.getInt("shared-coauthor-cap"),
        venueSame = w.getDouble("venue-same"),
        venueDiffer = w.getDouble("venue-differ"),
        yearGapPenalty = w.getDouble("year-gap-penalty"),
        yearGapFree = w.getInt("year-gap-free"),
        yearGapCap = w.getDouble("year-gap-cap"),
        linkedWorkPosition = w.getDouble("linked-work-position"),
        institutionEqual = w.getDouble("institution-equal"),
        institutionDiffer = w.getDouble("institution-differ"),
        reliabilityScale = w.getDouble("reliability-scale"),
        reliabilityCentre = w.getDouble("reliability-centre"),
        exactOrcidConfidence = h.getDouble("exact-orcid"),
        exactDoiConfidence = h.getDouble("exact-doi"),
        hardRejectConfidence = h.getDouble("reject"),
        conflictConfidence = h.getDouble("conflict"),
        workAuthorOverlapMin = k.getDouble("author-overlap-min"),
        workYearGapMax = k.getInt("year-gap-max"),
        nameSimilarityCutoff = c.getDouble("name-similarity-cutoff"),
        unresolvedDoiUnverified = u.getDouble("doi-unverified"),
        unresolvedDoiMismatch = u.getDouble("doi-mismatch"),
        unresolvedOrcidInvalid = u.getDouble("orcid-invalid-checksum"),
        unresolvedMentionWithoutOrcid = u.getDouble("mention-without-orcid"),
        reasonCodeMinTerm = c.getDouble("reason-code-min-term")
      )
      val rel = reliability.root.keySet.asScala.toVector.sorted
        .map(src => src -> reliability.getDouble(src))
        .toMap
      Right(
        PolicyFile(
          c.getString("policy-file-version"),
          sha,
          c.getInt("adjudication-budget"),
          c.getDouble("default-source-reliability"),
          rel,
          weights
        )
      )
    catch
      case e: com.typesafe.config.ConfigException => Left(s"invalid policy file: ${e.getMessage}")

  /** The bundled policy file. */
  def bundled: Either[String, PolicyFile] =
    parse(ConfigFactory.parseResources(getClass.getClassLoader, BundledResource))

  /** Load `path`, or the bundled file when none is given. */
  def load(path: Option[String]): Either[String, PolicyFile] =
    path match
      case None => bundled
      case Some(p) =>
        val f = Paths.get(p)
        if !Files.isRegularFile(f) then Left(s"policy file not found: $p")
        else
          try parse(ConfigFactory.parseFile(f.toFile))
          catch
            case e: com.typesafe.config.ConfigException =>
              Left(s"invalid policy file: ${e.getMessage}")
