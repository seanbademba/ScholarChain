import java.io.File
import java.nio.file.Files
import java.security.MessageDigest

/** One packaged artifact: its sbt project, repository-relative path, SHA-256 and size. */
final case class PackagedJar(project: String, path: String, sha256: String, bytes: Long)

/** What `dockerBuildLocal` observed about the image it built (read back by `packageManifest`). */
final case class BuiltImage(
    reference: String,
    tag: String,
    imageId: String,
    platform: String,
    os: String,
    architecture: String,
    baseImage: String,
    servicesJarSha256: String
)

/** Packaging policy. Pure functions: build.sbt runs the tools, these validate and render. */
object Packaging {

  /** Target platform of the ECS runtime (infra/terraform/runtime.tf: LINUX / X86_64). */
  val defaultPlatform = "linux/amd64"

  /** Platforms the image build accepts. Only linux/amd64 matches the ECS target. */
  val allowedPlatforms: Seq[String] = Seq("linux/amd64", "linux/arm64")

  val defaultTag = "local"

  val imageRepository = "scholarchain-services"

  /** The jars the manifest lists, in a fixed order. */
  val manifestProjects: Seq[String] =
    Seq("hadoop", "entityResolution", "sparkAnalytics", "services")

  private val ShaTag = "^[0-9a-f]{40}$".r

  def validatePlatform(raw: Option[String]): Either[String, String] = {
    val value = raw.getOrElse(defaultPlatform)
    if (allowedPlatforms.contains(value)) Right(value)
    else
      Left(
        s"SCHOLARCHAIN_IMAGE_PLATFORM='$value' is not allowed; use one of " +
          allowedPlatforms.mkString(", ")
      )
  }

  def validateTag(raw: Option[String]): Either[String, String] = {
    val value = raw.getOrElse(defaultTag)
    if (value == defaultTag || ShaTag.findFirstIn(value).isDefined) Right(value)
    else
      Left(
        "SCHOLARCHAIN_IMAGE_TAG must be 'local' or a full 40-character lowercase hex git SHA"
      )
  }

  /** True when the base image is an index (manifest list) that has a manifest for `platform`. */
  def indexHasPlatform(rawJson: String, platform: String): Either[String, Unit] = {
    // Registries may escape '/' as "\/" in JSON strings.
    val rawIndexJson = rawJson.replace("\\/", "/")
    val isIndex =
      rawIndexJson.contains("application/vnd.oci.image.index.v1+json") ||
        rawIndexJson.contains("application/vnd.docker.distribution.manifest.list.v2+json")
    if (!isIndex) return Left("the pinned base digest is not a multi-platform image index")
    val Array(os, arch) = platform.split("/", 2)
    val platformObjects = """"platform"\s*:\s*\{([^{}]*)\}""".r
    def field(body: String, name: String): Option[String] =
      ("\"" + name + "\"\\s*:\\s*\"([^\"]*)\"").r.findFirstMatchIn(body).map(_.group(1))
    val found = platformObjects.findAllMatchIn(rawIndexJson).map(_.group(1)).exists { body =>
      field(body, "os").contains(os) && field(body, "architecture").contains(arch)
    }
    if (found) Right(()) else Left(s"the pinned base index has no $platform manifest")
  }

  def sha256(file: File): String = {
    val digest = MessageDigest.getInstance("SHA-256")
    val in = Files.newInputStream(file.toPath)
    try {
      val buffer = new Array[Byte](1 << 16)
      var n = in.read(buffer)
      while (n >= 0) {
        digest.update(buffer, 0, n)
        n = in.read(buffer)
      }
    } finally in.close()
    digest.digest().map("%02x".format(_)).mkString
  }

  def relativePath(base: File, file: File): String =
    base.getCanonicalFile.toPath.relativize(file.getCanonicalFile.toPath).toString

  private def q(s: String): String = {
    val escaped = s.flatMap {
      case '"' => "\\\""
      case '\\' => "\\\\"
      case c if c < ' ' => f"\\u${c.toInt}%04x"
      case c => c.toString
    }
    "\"" + escaped + "\""
  }

  private val imageKeys: Seq[String] = Seq(
    "reference",
    "tag",
    "imageId",
    "platform",
    "os",
    "architecture",
    "baseImage",
    "servicesJarSha256"
  )

  private def imageFields(i: BuiltImage): Seq[(String, String)] =
    imageKeys.zip(imageValues(i).map(q))

  private def obj(fields: Seq[(String, String)], indent: String): String =
    fields
      .map { case (k, v) => s"$indent  ${q(k)}: $v" }
      .mkString("{\n", ",\n", s"\n$indent}")

  /** Image metadata file written by dockerBuildLocal: one `key=value` per line. */
  def renderImageProperties(i: BuiltImage): String =
    imageKeys.zip(imageValues(i)).map { case (k, v) => s"$k=$v" }.mkString("", "\n", "\n")

  private def imageValues(i: BuiltImage): Seq[String] =
    Seq(
      i.reference,
      i.tag,
      i.imageId,
      i.platform,
      i.os,
      i.architecture,
      i.baseImage,
      i.servicesJarSha256
    )

  def parseImageProperties(text: String): Either[String, BuiltImage] = {
    val kv = text.linesIterator
      .filter(_.contains("="))
      .map { l =>
        val i = l.indexOf('=')
        l.substring(0, i) -> l.substring(i + 1)
      }
      .toMap
    def g(k: String): Either[String, String] = kv.get(k).toRight(s"image metadata lacks '$k'")
    for {
      reference <- g("reference")
      tag <- g("tag")
      imageId <- g("imageId")
      platform <- g("platform")
      os <- g("os")
      architecture <- g("architecture")
      baseImage <- g("baseImage")
      jarSha <- g("servicesJarSha256")
    } yield BuiltImage(reference, tag, imageId, platform, os, architecture, baseImage, jarSha)
  }

  /** The package manifest. Deterministic: no timestamps, fixed field and artifact order. */
  def renderManifest(jars: Seq[PackagedJar], image: Option[BuiltImage]): String = {
    val artifacts = jars
      .map { j =>
        obj(
          Seq(
            "project" -> q(j.project),
            "path" -> q(j.path),
            "sha256" -> q(j.sha256),
            "bytes" -> j.bytes.toString
          ),
          "    "
        )
      }
      .map("    " + _)
      .mkString("[\n", ",\n", "\n  ]")
    val imageJson = image.fold("null")(i => obj(imageFields(i), "  "))
    obj(
      Seq("schemaVersion" -> "1", "artifacts" -> artifacts, "image" -> imageJson),
      ""
    ) + "\n"
  }

  /** `sha256sum -c` / `shasum -a 256 -c` compatible listing, paths relative to the repository. */
  def renderChecksums(jars: Seq[PackagedJar]): String =
    jars.map(j => s"${j.sha256}  ${j.path}").mkString("", "\n", "\n")
}
