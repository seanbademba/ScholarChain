package io.scholarchain.er

/** Pure text helpers for names and titles. Deterministic, locale-independent, no I/O. */
object Text:

  /** Lowercased letter and digit tokens. Punctuation and whitespace separate tokens. */
  def tokens(s: String): Vector[String] =
    if s == null then Vector.empty
    else s.toLowerCase(java.util.Locale.ROOT).split("[^\\p{L}\\p{N}]+").filter(_.nonEmpty).toVector

  /** Tokens in sorted order: makes "le linh" and "linh le" equal (name order variants). */
  def sortedKey(s: String): String = tokens(s).sorted.mkString(" ")

  /** Jaro-Winkler similarity in [0, 1]. Equal strings (including two empty strings) give 1. */
  def jaroWinkler(a: String, b: String): Double =
    if a == b then 1.0
    else if a.isEmpty || b.isEmpty then 0.0
    else
      val range = math.max(0, math.max(a.length, b.length) / 2 - 1)
      val aMatched = new Array[Boolean](a.length)
      val bMatched = new Array[Boolean](b.length)
      var matches = 0
      var i = 0
      while i < a.length do
        val lo = math.max(0, i - range)
        val hi = math.min(b.length - 1, i + range)
        var j = lo
        var found = false
        while j <= hi && !found do
          if !bMatched(j) && a(i) == b(j) then
            aMatched(i) = true
            bMatched(j) = true
            matches += 1
            found = true
          j += 1
        i += 1
      if matches == 0 then 0.0
      else
        var k = 0
        var transpositions = 0
        i = 0
        while i < a.length do
          if aMatched(i) then
            while !bMatched(k) do k += 1
            if a(i) != b(k) then transpositions += 1
            k += 1
          i += 1
        val m = matches.toDouble
        val jaro = (m / a.length + m / b.length + (m - transpositions / 2.0) / m) / 3.0
        val prefix = a.zip(b).takeWhile(_ == _).size.min(4)
        jaro + prefix * 0.1 * (1.0 - jaro)

  /** Name similarity: the better of the plain and the token-sorted comparison. */
  def nameSimilarity(a: String, b: String): Double =
    math.max(
      jaroWinkler(tokens(a).mkString(" "), tokens(b).mkString(" ")),
      jaroWinkler(sortedKey(a), sortedKey(b))
    )

  /** True when two tokens agree: equal, or one is a single-letter initial of the other. */
  private def givenTokenCompatible(x: String, y: String): Boolean =
    x == y || (x.length == 1 && y.startsWith(x)) || (y.length == 1 && x.startsWith(y))

  /** Initials compatibility of two person names written "given ... family". The family names (last
    * tokens) must be equal and the first given names must agree, where an initial agrees with any
    * token that starts with it. When both names have the same number of tokens, the middle tokens
    * must agree too. A name with a single token is never compatible with a different one.
    */
  def initialsCompatible(a: String, b: String): Boolean =
    val ta = tokens(a)
    val tb = tokens(b)
    if ta.isEmpty || tb.isEmpty then false
    else if ta == tb then true
    else if ta.size == 1 || tb.size == 1 then false
    else
      // Family names agree and the first given names agree. Middle tokens (middle names, particles
      // such as "de") are optional in some sources, so they are compared only when both sides
      // have the same number of tokens.
      ta.last == tb.last && givenTokenCompatible(ta.head, tb.head) &&
      (ta.size != tb.size || ta.init.zip(tb.init).forall((x, y) => givenTokenCompatible(x, y)))

  /** Jaccard similarity of two sets. Two empty sets give 0 (no evidence), not 1. */
  def jaccard[A](x: Set[A], y: Set[A]): Double =
    if x.isEmpty && y.isEmpty then 0.0 else x.intersect(y).size.toDouble / x.union(y).size
