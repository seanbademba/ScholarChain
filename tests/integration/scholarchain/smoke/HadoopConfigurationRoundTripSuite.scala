package scholarchain.smoke.hadoop

import java.io.{ByteArrayInputStream, ByteArrayOutputStream}
import java.nio.charset.StandardCharsets
import java.nio.file.Files

import org.apache.hadoop.conf.Configuration
import org.apache.hadoop.fs.{FileSystem, Path}
import org.apache.hadoop.util.VersionInfo

/** Toolchain smoke test: the real Hadoop 3.4.2 client, no Spark. */
class HadoopConfigurationRoundTripSuite extends munit.FunSuite:

  test("Hadoop client version is 3.4.2") {
    val v = VersionInfo.getVersion
    println(s"HADOOP version=$v")
    assertEquals(v, "3.4.2")
  }

  test("Configuration XML round trip") {
    val out = new Configuration(false)
    out.set("scholarchain.smoke.text", "hello")
    out.setInt("scholarchain.smoke.count", 42)
    out.setBoolean("scholarchain.smoke.flag", true)

    val bytes = new ByteArrayOutputStream()
    out.writeXml(bytes)

    val in = new Configuration(false)
    in.addResource(new ByteArrayInputStream(bytes.toByteArray))

    assertEquals(in.get("scholarchain.smoke.text"), "hello")
    assertEquals(in.getInt("scholarchain.smoke.count", -1), 42)
    assertEquals(in.getBoolean("scholarchain.smoke.flag", false), true)
    assertEquals(in.get("scholarchain.smoke.unset"), null)
  }

  test("Local FileSystem write and read round trip") {
    val dir = Files.createTempDirectory("scholarchain-smoke-")
    try
      val fs = FileSystem.getLocal(new Configuration())
      val path = new Path(dir.toUri.toString + "/note.txt")
      val text = "scholarchain smoke éè test\n"
      val expected = text.getBytes(StandardCharsets.UTF_8)

      val os = fs.create(path)
      try os.write(expected)
      finally os.close()

      val is = fs.open(path)
      val actual =
        try is.readAllBytes()
        finally is.close()

      assertEquals(new String(actual, StandardCharsets.UTF_8), text)
      assertEquals(fs.getFileStatus(path).getLen, expected.length.toLong)
    finally
      val stream = Files.walk(dir)
      try
        stream.sorted(java.util.Comparator.reverseOrder()).forEach(p => Files.delete(p))
      finally stream.close()
  }
