package scholarchain.smoke.spark

import org.apache.spark.sql.{Row, SparkSession}
import org.apache.spark.sql.types.{IntegerType, StringType, StructField, StructType}

/** Toolchain smoke test: a real local SparkSession running under Scala 3 on JDK 17. */
class SparkLocalSessionSmokeSuite extends munit.FunSuite:

  private var spark: SparkSession = scala.compiletime.uninitialized

  override def beforeAll(): Unit =
    spark = SparkSession
      .builder()
      .master("local[2]")
      .appName(s"scholarchain-smoke-${java.util.UUID.randomUUID()}")
      .config("spark.ui.enabled", "false")
      .config("spark.sql.shuffle.partitions", "2")
      .config("spark.driver.host", "127.0.0.1")
      .config("spark.driver.bindAddress", "127.0.0.1")
      .getOrCreate()

  override def afterAll(): Unit =
    if spark != null then spark.stop()

  test("DataFrame aggregation sums 1..100") {
    val sum = spark.range(1, 101).selectExpr("sum(id) AS s").collect()(0).getLong(0)
    assertEquals(sum, 5050L)
  }

  test("Scala 3 closure is serialized and run through an RDD") {
    val result = spark.sparkContext.parallelize(1 to 10, 2).map(x => x * x).reduce(_ + _)
    assertEquals(result, 385)
  }

  test("groupBy/agg on explicit Rows with a StructType schema") {
    val schema = StructType(
      Seq(
        StructField("k", StringType, nullable = false),
        StructField("v", IntegerType, nullable = false)
      )
    )
    val rows = java.util.Arrays.asList(Row("a", 1), Row("a", 2), Row("b", 5))
    val df = spark.createDataFrame(rows, schema)
    val sums = df
      .groupBy("k")
      .sum("v")
      .collect()
      .map(r => r.getString(0) -> r.getLong(1))
      .toMap
    assertEquals(sums, Map("a" -> 3L, "b" -> 5L))
  }

  test("runtime versions") {
    val scalaLib = scala.util.Properties.versionNumberString
    val java = System.getProperty("java.version")
    println(s"RUNTIME spark=${spark.version} scalaLibrary=$scalaLib java=$java")
    assertEquals(spark.version, "3.5.8")
    assert(scalaLib.startsWith("2.13"), s"Scala library was $scalaLib")
  }
