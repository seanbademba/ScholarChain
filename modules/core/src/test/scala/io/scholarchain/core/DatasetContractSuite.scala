package io.scholarchain.core

import Fixtures.*

class DatasetContractSuite extends munit.FunSuite:

  /** Wire-level read (no field rules) of a sample of the dataset's record type, by dataset name. */
  private val parsers: Map[String, String => Validated[Any]] = Map(
    "normalized-works" -> (s => Codec.read[WorkRecord](s)),
    "author-mentions" -> (s => Codec.read[AuthorMention](s)),
    "publication-teams" -> (s => Codec.read[PublicationTeam](s)),
    "coauthor-pairs" -> (s => Codec.read[CoauthorPairCandidate](s)),
    "rejects" -> (s => Codec.read[RejectRecord](s)),
    "venues" -> (s => Codec.read[Venue](s)),
    "institutions" -> (s => Codec.read[Institution](s)),
    "topics" -> (s => Codec.read[Topic](s)),
    "match-candidates" -> (s => Codec.read[MatchCandidate](s)),
    "match-decisions" -> (s => Codec.read[MatchDecision](s)),
    "canonical-researchers" -> (s => Codec.read[CanonicalResearcher](s)),
    "authorships" -> (s => Codec.read[AuthorshipRecord](s)),
    "coauthor-edges" -> (s => Codec.read[CoauthorEdge](s)),
    "researcher-metrics" -> (s => Codec.read[ResearcherMetrics](s)),
    "graph-nodes" -> (s => Codec.read[GraphNode](s)),
    "graph-edges" -> (s => Codec.read[GraphEdge](s)),
    "run-manifests" -> (s => Codec.read[RunManifest](s))
  )

  private def checkValue(path: String, spec: FieldSpec, v: ujson.Value): Unit =
    v match
      case ujson.Null => assert(spec.nullable, s"$path is null but declared non-nullable")
      case other =>
        spec.tpe match
          case FieldType.Str =>
            assert(other.isInstanceOf[ujson.Str], s"$path should be a string: $other")
          case FieldType.Int32 | FieldType.Int64 =>
            other match
              case ujson.Num(d) => assert(d == d.toLong.toDouble, s"$path should be integral: $d")
              case _ => fail(s"$path should be a number: $other")
          case FieldType.Float64 =>
            assert(other.isInstanceOf[ujson.Num], s"$path should be a number: $other")
          case FieldType.Bool =>
            assert(other.isInstanceOf[ujson.Bool], s"$path should be a boolean: $other")
          case FieldType.ArrayOf(elem) =>
            val arr = other match
              case ujson.Arr(a) => a
              case _ => fail(s"$path should be an array: $other")
            arr.zipWithIndex.foreach((e, i) =>
              checkValue(s"$path[$i]", FieldSpec("element", elem, false), e)
            )
          case FieldType.MapOf(valueType) =>
            val obj = other match
              case ujson.Obj(o) => o
              case _ => fail(s"$path should be an object: $other")
            obj.foreach((k, e) => checkValue(s"$path.$k", FieldSpec("value", valueType, false), e))
          case FieldType.StructOf(fields) => checkStruct(path, fields, other)

  private def checkStruct(path: String, fields: List[FieldSpec], v: ujson.Value): Unit =
    val obj = v match
      case ujson.Obj(o) => o
      case _ => fail(s"$path should be an object: $v")
    // the key set AND the key order of the serialized record equal the declared field list
    assertEquals(obj.keys.toList, fields.map(_.name), s"keys of $path")
    fields.foreach(f => checkValue(s"$path.${f.name}", f, obj(f.name)))

  test("every dataset has a sample and a parser (the registry and the tests cover the same set)") {
    assertEquals(DatasetContracts.all.map(_.name).toSet, sampleJsonByDataset.keySet)
    assertEquals(DatasetContracts.all.map(_.name).toSet, parsers.keySet)
  }

  DatasetContracts.all.foreach { dc =>
    test(
      s"dataset ${dc.zone}/${dc.name}: declared fields equal the serialized keys, in order, with matching JSON types"
    ) {
      val json = ujson.read(sampleJsonByDataset(dc.name))
      checkStruct(dc.name, dc.fields, json)
    }

    test(
      s"dataset ${dc.zone}/${dc.name}: a nullable field may be absent, and the sample round-trips through the parser"
    ) {
      val json = sampleJsonByDataset(dc.name)
      assert(parsers(dc.name)(json).isRight, parsers(dc.name)(json).toString)
      dc.fields.filter(_.nullable).foreach { f =>
        val obj = ujson.read(json).obj
        obj.remove(f.name)
        val r = parsers(dc.name)(ujson.write(obj))
        assert(r.isRight, s"${dc.name}: removing nullable ${f.name} must stay readable: $r")
      }
      dc.fields
        .filter(f =>
          !f.nullable && (f.tpe == FieldType.Str || f.tpe == FieldType.Int32 || f.tpe == FieldType.Int64)
        )
        .foreach { f =>
          val obj = ujson.read(json).obj
          obj.remove(f.name)
          assert(
            parsers(dc.name)(ujson.write(obj)).isLeft,
            s"${dc.name}: removing required ${f.name} must fail"
          )
        }
    }
  }

  test("each dataset names a record type and the family version of that record") {
    DatasetContracts.all.foreach { dc =>
      assert(dc.recordType.nonEmpty)
      assert(DatasetContracts.isValidName(dc.name), dc.name)
      val family = SchemaVersions.all.find(_.current == dc.schemaVersion)
      assert(family.isDefined, s"${dc.name} version ${dc.schemaVersion}")
    }
    assertEquals(DatasetContracts.coauthorPairs.recordType, "CoauthorPairCandidate")
    assertEquals(DatasetContracts.coauthorPairs.schemaVersion, SchemaVersions.CoauthorPair.current)
  }

  test("zone and name identify a dataset uniquely; byName prefers the curated JSONL one") {
    val ids = DatasetContracts.all.map(d => (d.zone, d.name))
    assertEquals(ids.distinct, ids)
    assertEquals(DatasetContracts.byName("researcher-metrics").map(_.zone), Some("curated"))
    assertEquals(
      DatasetContracts.byZoneAndName("analytics", "researcher-metrics"),
      Some(DatasetContracts.researcherMetricsAnalytics)
    )
    assertEquals(DatasetContracts.byZoneAndName("analytics", "venues"), None)
  }

  test("the storage format is pinned per dataset: JSONL interchange, Parquet analytics tables") {
    val parquetAnalytics =
      Set(("analytics", "researcher-metrics"), ("analytics", "coauthor-edges"))
    DatasetContracts.all.foreach { dc =>
      val id = (dc.zone, dc.name)
      val (format, glob) =
        if dc.name == "run-manifests" then ("json", "manifest.json")
        else if parquetAnalytics.contains(id) then ("parquet", "part-*.parquet")
        else ("jsonl", "part-*.jsonl")
      assertEquals(dc.format, format, s"format of $id")
      assertEquals(dc.fileGlob, glob, s"glob of $id")
      assert(DatasetFormat.all.contains(dc.format))
    }
    // every Parquet table has a JSONL interchange twin with the same fields
    DatasetContracts.all.filter(_.format == "parquet").foreach { p =>
      assertEquals(p.zone, "analytics")
      assertEquals(p.producer, "sparkAnalytics")
      val twin = DatasetContracts.byZoneAndName("curated", p.name).get
      assertEquals(twin.format, "jsonl")
      assertEquals(p.fields, twin.fields)
      assertEquals(p.recordType, twin.recordType)
      assertEquals(p.partitionKeys, twin.partitionKeys)
      assertEquals(p.uniqueKey, twin.uniqueKey)
    }
    assertEquals(DatasetContracts.all.count(_.format == "parquet"), 2)
  }

  test("analytics path templates") {
    assertEquals(
      DatasetContracts.researcherMetricsAnalytics.pathTemplate("s3://b/p"),
      "s3://b/p/analytics/researcher-metrics/v1/run=<run>/window=<window>/part-*.parquet"
    )
    assertEquals(
      DatasetContracts.coauthorEdgesAnalytics.pathTemplate("/d"),
      "/d/analytics/coauthor-edges/v1/run=<run>/window=<window>/part-*.parquet"
    )
  }

  test(
    "match-candidates dataset: Hadoop producer, source/snapshot/run partitions, key candidateId"
  ) {
    val dc = DatasetContracts.matchCandidates
    assertEquals(dc.name, "match-candidates")
    assertEquals(dc.producer, "hadoop")
    assertEquals(dc.zone, "curated")
    assertEquals(dc.partitionKeys, List("source", "snapshot", "run"))
    assertEquals(dc.uniqueKey, List("candidateId"))
    assertEquals(dc.recordType, "MatchCandidate")
    assertEquals(dc.schemaVersion, SchemaVersions.MatchCandidate.current)
    assertEquals(
      dc.pathTemplate("/d"),
      "/d/curated/match-candidates/v1/source=<source>/snapshot=<snapshot>/run=<run>/part-*.jsonl"
    )
    // the registry entry and the record agree: same family, same key order as the wire format
    assertEquals(MatchCandidate.contract.family, SchemaVersions.MatchCandidate)
    assertEquals(dc.fieldNames, ujson.read(Codec.write(candidate)).obj.keys.toList)
  }

  test("every dataset path contains the run, so a rerun cannot overwrite earlier output") {
    DatasetContracts.all.foreach(dc => assert(dc.partitionKeys.contains("run"), dc.name))
    List("normalized-works", "author-mentions", "publication-teams", "coauthor-pairs", "rejects")
      .foreach { n =>
        assertEquals(
          DatasetContracts.byName(n).get.partitionKeys,
          List("source", "snapshot", "run"),
          n
        )
      }
    assertEquals(DatasetContracts.coauthorEdges.partitionKeys, List("run", "window"))
    assertEquals(DatasetContracts.researcherMetrics.partitionKeys, List("run", "window"))
  }

  test("path template for the coauthor pair candidates") {
    assertEquals(
      DatasetContracts.coauthorPairs.pathTemplate("s3://bucket/proj/"),
      "s3://bucket/proj/curated/coauthor-pairs/v1/source=<source>/snapshot=<snapshot>/run=<run>/part-*.jsonl"
    )
    assertEquals(
      DatasetContracts.runManifests.pathTemplate("/data"),
      "/data/manifests/run-manifests/v1/run=<run>/manifest.json"
    )
  }

  test("a partition directory is built from validated values and is idempotent per run") {
    val token = DatasetContracts.runToken(runId).toOption.get
    val values = Map("source" -> "dblp", "snapshot" -> snapshot, "run" -> token)
    val dir = DatasetContracts.coauthorPairs.directory("s3://bucket/proj", values)
    assertEquals(
      dir,
      Right(
        s"s3://bucket/proj/curated/coauthor-pairs/v1/source=dblp/snapshot=2025-01-01/run=$token"
      )
    )
    assertEquals(
      DatasetContracts.coauthorPairs.directory("s3://bucket/proj/", values),
      dir
    ) // trailing slash is irrelevant
    assertEquals(
      DatasetContracts.coauthorPairs.fileGlobFor("/d", values).map(_.endsWith("/part-*.jsonl")),
      Right(true)
    )
    val other = ok(RunId.of("abc123", "cfg456", "nonce-2", inputs))
    val otherDir = DatasetContracts.coauthorPairs.directory(
      "s3://bucket/proj",
      values.updated("run", DatasetContracts.runToken(other).toOption.get)
    )
    assertNotEquals(otherDir, dir) // a deliberate rerun writes elsewhere
  }

  test("partition values must be safe tokens and complete") {
    val dc = DatasetContracts.coauthorPairs
    val ok3 = Map("source" -> "dblp", "snapshot" -> "s1", "run" -> "v1-abc")
    assert(dc.directory("/r", ok3).isRight)
    List("a/b", "a:b", "..", "", "a b", "a*", "-x").foreach { bad =>
      val r = dc.directory("/r", ok3.updated("source", bad))
      assert(
        r.left.toOption.exists(_.exists(e => e.code == "path.token" && e.path == "source")),
        s"'$bad': $r"
      )
    }
    assert(
      dc.directory("/r", ok3 - "run").left.toOption.exists(_.exists(_.code == "path.partition"))
    )
    assert(
      dc.directory("/r", ok3 + ("extra" -> "x"))
        .left
        .toOption
        .exists(_.exists(_.code == "path.partition"))
    )
    assert(dc.directory("  ", ok3).isLeft)
  }

  test("window and run partition tokens") {
    assertEquals(DatasetContracts.windowToken(GraphWindow(2015, 2024)), Right("2015-2024"))
    assert(DatasetContracts.windowToken(GraphWindow(2024, 2015)).isLeft)
    val dir = DatasetContracts.coauthorEdges.directory(
      "/d",
      Map("run" -> DatasetContracts.runToken(runId).toOption.get, "window" -> "2015-2024")
    )
    assert(dir.exists(_.endsWith("/window=2015-2024")))
    assert(!dir.toOption.get.contains(":"))
  }

  test(
    "field types render in the documented compact form (what a Spark StructType is built from)"
  ) {
    import FieldType.*
    assertEquals(Str.render, "string")
    assertEquals(ArrayOf(Str).render, "array<string>")
    assertEquals(MapOf(Float64).render, "map<string,double>")
    assertEquals(
      StructOf(List(FieldSpec("a", Int32, false), FieldSpec("b", Str, true))).render,
      "struct<a:int,b:string?>"
    )
    assert(
      DatasetContracts.normalizedWorks.fields
        .find(_.name == "authors")
        .get
        .tpe
        .render
        .startsWith("array<struct<mentionId:string")
    )
  }

  test("the pair candidate dataset carries what the Hadoop work order requires on every pair") {
    val names = DatasetContracts.coauthorPairs.fieldNames
    List("workId", "year", "positionA", "positionB", "provenance").foreach(n =>
      assert(names.contains(n), n)
    )
    assert(
      DatasetContracts.coauthorPairs.fields.find(_.name == "year").get.nullable
    ) // not every work has a year
  }

  test("unique keys name real fields") {
    DatasetContracts.all.foreach { dc =>
      dc.uniqueKey.foreach(k => assert(dc.fieldNames.contains(k), s"${dc.name}: $k"))
    }
  }
