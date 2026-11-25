package io.scholarchain.storage

import java.net.URI
import java.time.Duration
import scala.util.Using
import software.amazon.awssdk.core.client.config.ClientOverrideConfiguration
import software.amazon.awssdk.regions.Region
import software.amazon.awssdk.services.dynamodb.DynamoDbClient
import software.amazon.awssdk.services.neptunedata.NeptunedataClient
import software.amazon.awssdk.services.s3.S3Client
import software.amazon.awssdk.services.s3vectors.S3VectorsClient
import StorageFixtures.success

final class StorageAwsSmokeSuite extends munit.FunSuite:
  test("read one fixture from each AWS store through an explicitly approved profile") {
    assume(
      sys.env.get("SCHOLARCHAIN_STORAGE_AWS_PROFILE").contains("approved-read-only-fixture"),
      "AWS fixture profile disabled"
    )
    def setting(key: String): String =
      sys.env.getOrElse(s"SCHOLARCHAIN_STORAGE_AWS_$key", fail(s"missing fixture setting $key"))

    val region = Region.of(setting("REGION"))
    val endpoint = URI.create(setting("NEPTUNE_ENDPOINT"))
    assertEquals(endpoint.getScheme, "https")
    assert(endpoint.getHost != null && endpoint.getUserInfo == null)
    val objectKey = success(ObjectKey.parse(setting("OBJECT_KEY")))
    val ledgerKey = TableKey.run(setting("RUN_ID"))
    val researcherId = setting("RESEARCHER_ID")
    val tableNames =
      OperationalTable.values.map(t => t -> s"${setting("TABLE_PREFIX")}${t.configName}").toMap
    val vector = setting("QUERY_VECTOR").split(",", -1).toVector.map(_.toFloat)
    val config = VectorIndexConfig(VectorIndex.ResearcherProfile, vector.size)
    val timeout = ClientOverrideConfiguration
      .builder()
      .apiCallAttemptTimeout(Duration.ofSeconds(5))
      .apiCallTimeout(Duration.ofSeconds(15))
      .build()

    Using.Manager { use =>
      val s3 = use(S3Client.builder().region(region).overrideConfiguration(timeout).build())
      val ddb = use(DynamoDbClient.builder().region(region).overrideConfiguration(timeout).build())
      val neptune = use(
        NeptunedataClient
          .builder()
          .region(region)
          .endpointOverride(endpoint)
          .overrideConfiguration(timeout)
          .build()
      )
      val vectors = use(
        S3VectorsClient
          .builder()
          .region(region)
          .overrideConfiguration(timeout)
          .build()
      )
      val objectStore = new AwsObjectStore(s3, setting("OBJECT_BUCKET"))
      assert(success(objectStore.get(objectKey, 64 * 1024)).exists(_.nonEmpty))
      val operational = new AwsOperationalStore(ddb, tableNames)
      assert(success(operational.get(OperationalTable.RunLedger, ledgerKey)).nonEmpty)
      val graph = new AwsGraphRead(neptune)
      assert(ujson.read(success[String](graph.researcher(researcherId))).arr.nonEmpty)
      val vectorRead = new AwsVectorRead(vectors, setting("VECTOR_BUCKET"))
      val result = success(
        vectorRead.query(
          config,
          VectorSearch(vector, 1, Map(VectorFilterField.Researcher -> researcherId))
        )
      )
      assertEquals(result.size, 1)
    }.get
  }
