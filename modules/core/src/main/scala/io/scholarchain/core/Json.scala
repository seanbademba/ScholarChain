package io.scholarchain.core

import scala.util.control.NonFatal

import upickle.core.{Abort, Visitor}

/** The single JSON dialect of ScholarChain (uPickle 4.4.3, the only JSON library).
  *
  * Wire rules, frozen by the golden tests:
  *   - Records are plain JSON objects. Keys are the case-class field names in declaration order.
  *     There is no `$type` tag: batch records are never polymorphic.
  *   - `Option[A]` is written as the value or as an explicit JSON `null`. It is read from a value,
  *     from `null`, or from an absent key (so writers that drop nulls, such as Spark, still read).
  *   - Enums are lowercase strings (see [[WireEnum]]). An unknown string fails the read.
  *   - Maps have string keys and are written in key order (the record fields use `SortedMap`).
  *   - Batch files are JSON Lines: one compact object per line, UTF-8, newline separated.
  */
object ScholarJson extends upickle.AttributeTagged:

  // Defaults are written too, so every Option field is always present (as null when empty).
  override def serializeDefaults: Boolean = true

  override implicit def OptionWriter[T: Writer]: Writer[Option[T]] =
    new Writer[Option[T]]:
      override def write0[V](out: Visitor[?, V], v: Option[T]): V = v match
        case None => out.visitNull(-1)
        case Some(x) => implicitly[Writer[T]].write0(out, x)

  override implicit def OptionReader[T: Reader]: Reader[Option[T]] =
    new Reader.Delegate[Any, Option[T]](implicitly[Reader[T]].map(Some(_))):
      override def visitNull(index: Int): Option[T] = None

  /** ReadWriter for an enum that is a lowercase string on the wire. Unknown strings are rejected.
    */
  def wireEnum[E <: WireEnum](typeName: String, values: => Seq[E]): ReadWriter[E] =
    lazy val byWire: Map[String, E] = values.map(e => e.wire -> e).toMap
    val r: Reader[E] =
      new Reader.Delegate[Any, E](
        implicitly[Reader[String]].map[E](s =>
          byWire.getOrElse(s, throw Abort(s"unknown $typeName value: '$s'"))
        )
      ):
        override def visitNull(index: Int): E = throw Abort(s"$typeName must not be null")
    val w: Writer[E] = implicitly[Writer[String]].comap[E](_.wire)
    ReadWriter.join(r, w)

/** Entry points for reading and writing contract records. */
object Codec:

  /** Compact JSON for one record (one JSON Lines line, without the newline). */
  def write[A](a: A)(using c: RecordContract[A]): String = ScholarJson.write(a)(using c.rw)

  /** Parse only. Never throws. Does not apply the field rules. */
  def read[A](json: String)(using c: RecordContract[A]): Validated[A] =
    try
      val a = ScholarJson.read[A](json)(using c.rw)
      if a.asInstanceOf[AnyRef] == null then
        Left(List(ValidationError("$", "wire.malformed", "a JSON null is not a record")))
      else Right(a)
    catch
      case NonFatal(e) =>
        Left(
          List(ValidationError("$", "wire.malformed", Option(e.getMessage).getOrElse(e.toString)))
        )

  /** Parse, then apply every validation rule of the record. Never throws. */
  def parse[A](json: String)(using c: RecordContract[A]): Validated[A] =
    read[A](json).flatMap { a =>
      try Validation.toValidated(a, c.validate(a))
      catch
        case NonFatal(e) =>
          Left(
            List(
              ValidationError(
                "$",
                "wire.malformed",
                s"record has null members: ${e.getClass.getSimpleName}"
              )
            )
          )
    }

  /** Parse one JSON Lines file body. Blank lines are skipped. Errors carry the 1-based line. */
  def parseLines[A](text: String)(using c: RecordContract[A]): Validated[Vector[A]] =
    val results = text.linesIterator.zipWithIndex
      .filter(_._1.trim.nonEmpty)
      .map { (line, i) =>
        parse[A](line).left.map(_.map(e => e.copy(path = s"line ${i + 1}: ${e.path}")))
      }
      .toVector
    val errors = results.flatMap(_.left.toOption.toList.flatten).toList
    if errors.isEmpty then Right(results.flatMap(_.toOption)) else Left(errors)

/** What every persisted record type provides: its schema family, wire format and rules. */
trait RecordContract[A]:
  def family: SchemaFamily
  def rw: ScholarJson.ReadWriter[A]
  def validate(a: A): List[ValidationError]

object RecordContract:
  def apply[A](fam: SchemaFamily, check: A => List[ValidationError])(using
      readWriter: ScholarJson.ReadWriter[A]
  ): RecordContract[A] =
    new RecordContract[A]:
      val family: SchemaFamily = fam
      val rw: ScholarJson.ReadWriter[A] = readWriter
      def validate(a: A): List[ValidationError] = check(a)
