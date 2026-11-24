package io.scholarchain.core

/** An unordered pair in canonical form: `a` sorts strictly before `b` in [[PairOrder]]. */
final case class CanonicalPair(a: String, b: String)

object CanonicalPair:

  /** Order two IDs. Rejects blank IDs and self-pairs. Argument order does not matter. */
  def of(x: String, y: String): Validated[CanonicalPair] =
    if x == null || x.isEmpty || y == null || y.isEmpty then
      Left(List(ValidationError("pair", "pair.blank", "pair members must not be empty")))
    else if !Utf8.wellFormed(x) || !Utf8.wellFormed(y) then
      Left(
        List(
          ValidationError(
            "pair",
            "id.encoding",
            "pair members must be well-formed Unicode (no lone surrogate)"
          )
        )
      )
    else
      val c = PairOrder.compare(x, y)
      if c == 0 then
        Left(
          List(
            ValidationError(
              "pair",
              "pair.self",
              s"self-pair rejected: '${Validation.abbreviate(x)}'"
            )
          )
        )
      else if c < 0 then Right(CanonicalPair(x, y))
      else Right(CanonicalPair(y, x))

  /** Errors for an already-built (a, b): a == b is a self-pair, a > b is a wrong order. */
  def orderErrors(path: String, a: String, b: String): List[ValidationError] =
    if a == null || b == null then
      List(ValidationError(path, "required", "pair members are required"))
    else
      val c = PairOrder.compare(a, b)
      if c == 0 then List(ValidationError(path, "pair.self", "pair members must differ"))
      else if c > 0 then
        List(
          ValidationError(
            path,
            "pair.order",
            "first member must sort before the second (UTF-8 byte order)"
          )
        )
      else Nil

/** Pair generation for publication teams. */
object Pairs:

  /** Number of unordered pairs of a team of `n` distinct authors: n * (n - 1) / 2. */
  def expansionCount(n: Int): Long = if n < 2 then 0L else n.toLong * (n - 1) / 2

  /** All canonical pairs of distinct member IDs, sorted by (a, b). Rejects duplicates and blanks,
    * so the result has exactly `n * (n - 1) / 2` pairs and contains no self-pair and no duplicate.
    */
  def fromTeam(ids: Seq[String]): Validated[Vector[CanonicalPair]] =
    val blanks = ids.zipWithIndex.collect {
      case (s, i) if s == null || s.isEmpty =>
        ValidationError(s"ids[$i]", "pair.blank", "team member IDs must not be empty")
    }.toList
    val dups = ids
      .groupBy(identity)
      .collect {
        case (id, xs) if id != null && xs.size > 1 =>
          ValidationError(
            "ids",
            "pair.duplicate",
            s"duplicate team member '${Validation.abbreviate(id)}'"
          )
      }
      .toList
    if blanks.nonEmpty || dups.nonEmpty then Left(blanks ++ dups)
    else
      val sorted = ids.toVector.sorted(using PairOrder.ordering)
      Right(for
        i <- sorted.indices.toVector
        j <- (i + 1) until sorted.size
      yield CanonicalPair(sorted(i), sorted(j)))

  /** Like [[fromTeam]] but first collapses repeated IDs (the same researcher listed twice on a
    * paper). This is the rule for researcher-level pairs after entity resolution.
    */
  def fromTeamDeduplicating(ids: Seq[String]): Validated[Vector[CanonicalPair]] =
    fromTeam(ids.distinct)

  /** Errors for a pair collection: a duplicate pair is rejected. Each pair is checked for order. */
  def checkPairs(pairs: Seq[CanonicalPair]): List[ValidationError] =
    pairs.zipWithIndex
      .flatMap((p, i) => CanonicalPair.orderErrors(s"pairs[$i]", p.a, p.b))
      .toList ++
      (if pairs.distinct.size != pairs.size then
         List(ValidationError("pairs", "pair.duplicate", "duplicate pair in collection"))
       else Nil)

  /** All mention-level pair candidates of a team: `teamSize * (teamSize - 1) / 2` records, in
    * canonical order of (mentionA, mentionB). Stateless and deterministic. The team must be valid
    * ([[PublicationTeam.validate]]); a team with fewer than two authors yields no pairs.
    */
  def candidates(team: PublicationTeam): Iterator[CoauthorPairCandidate] =
    val members = team.authors.sortBy(_.mentionId)(using PairOrder.ordering)
    val prov = team.provenance.copy(schemaVersion = SchemaVersions.CoauthorPair.current)
    for
      i <- members.indices.iterator
      j <- ((i + 1) until members.size).iterator
    yield
      val x = members(i)
      val y = members(j)
      CoauthorPairCandidate(
        workId = team.workId,
        year = team.year,
        mentionA = x.mentionId,
        mentionB = y.mentionId,
        positionA = x.position,
        positionB = y.position,
        teamSize = team.teamSize,
        provenance = prov
      )
