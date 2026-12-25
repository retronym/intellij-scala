package org.jetbrains.plugins.scala.lang.macros

import com.intellij.openapi.application.ApplicationManager
import org.jetbrains.plugins.scala.annotator.ScalaHighlightingTestBase
import org.jetbrains.plugins.scala.lang.psi.api.toplevel.typedef.{ScClass, ScObject, ScTypeDefinition}
import org.jetbrains.plugins.scala.lang.psi.impl.toplevel.typedef.SyntheticMembersInjector

/** Records what an injector can and cannot express for a `@data`-style annotation that turns constructor parameters into members. */
class SyntheticMembersInjectorModelTest extends ScalaHighlightingTestBase {

  import SyntheticMembersInjectorModelTest._

  private val Prelude =
    """class data extends scala.annotation.StaticAnnotation
      |trait HasN { def n: Int }
      |""".stripMargin

  private val Scenarios: Seq[(String, String)] = Seq(
    "insideBare"      -> "@data class Foo(n: Int, s: String) { def m: Int = n + 1 }",
    "insideThis"      -> "@data class Foo(n: Int, s: String) { def m: Int = this.n + 1 }",
    "insideOther"     -> "@data class Foo(n: Int, s: String) { def same(o: Foo): Boolean = n == o.n }",
    "insideTypeOfN"   -> "@data class Foo(n: Int, s: String) { val m = n; val k: Int = m }",
    "outsideSelect"   -> "@data class Foo(n: Int, s: String); object U { def f(x: Foo): Int = x.n }",
    "outsideWith"     -> "@data class Foo(n: Int, s: String); object U { def f(x: Foo): Int = x.withN(1).n }",
    "companionApply"  -> "@data class Foo(n: Int, s: String); object U { val x: Foo = Foo(1, \"\") }",
    "namedNew"        -> "@data class Foo(n: Int, s: String); object U { val x: Foo = new Foo(n = 1, s = \"\") }",
    "implementsTrait" -> "@data class Foo(n: Int, s: String) extends HasN; object U { val x: HasN = new Foo(1, \"\") }",
    "subclassBare"    -> "@data class Foo(n: Int, s: String); class Bar extends Foo(1, \"\") { def m: Int = n }",
    "nestedClassBare" -> "@data class Foo(n: Int, s: String) { class In { def m: Int = n } }",
    "explicitVal"     -> "@data class Foo(val n: Int, s: String) { def m: Int = n + 1 }; object U { def f(x: Foo): Int = x.n }",
  )

  /** Scenarios scalac accepts that the IDE rejects once a member is injected next to a same-named constructor parameter. */
  private val KnownBroken: Map[String, String] = Map(
    "insideBare"  -> "Error(n,Cannot resolve overloaded method 'n')",
    "insideThis"  -> "Error(n,Cannot resolve symbol n)",
    "insideOther" -> "Error(n,Cannot resolve overloaded method 'n'); Error(n,Cannot resolve symbol n)",
  )

  private def check(injector: SyntheticMembersInjector, knownBroken: Map[String, String] = KnownBroken): Unit = {
    ApplicationManager.getApplication.getExtensionArea
      .getExtensionPoint(SyntheticMembersInjector.EP_NAME)
      .registerExtension(injector, getTestRootDisposable)
    def line(name: String, result: String) = s"$name: $result"
    val actual = Scenarios.map { case (name, code) =>
      getFixture.configureByText(s"$name.scala", s"package $name\n" + Prelude + code)
      val errors = errorsFromScalaCode(getFixture.getFile)
      line(name, if (errors.isEmpty) "ok" else errors.mkString("; "))
    }
    val expected = Scenarios.map { case (name, _) => line(name, knownBroken.getOrElse(name, "ok")) }
    org.junit.Assert.assertEquals(expected.mkString("\n"), actual.mkString("\n"))
  }

  def testFunctions(): Unit = check(new DataViaFunctions)
  def testMembers(): Unit = check(new DataViaMembers)
  def testPromotion(): Unit = check(new DataViaPromotion, knownBroken = Map.empty)
}

object SyntheticMembersInjectorModelTest {
  private def isData(td: ScTypeDefinition): Boolean = td.annotations.exists(_.typeElement.getText == "data")

  private def plainParams(c: ScClass) = c.parameters.filterNot(p => p.isVal || p.isVar)

  private def companionApply(source: ScTypeDefinition): Seq[String] = source match {
    case o: ScObject =>
      o.fakeCompanionClassOrCompanionClass match {
        case c: ScClass if isData(c) =>
          val ps = c.parameters.map(p => s"${p.name}: ${p.typeElement.fold("Any")(_.getText)}").mkString(", ")
          Seq(s"def apply($ps): ${c.name} = ???")
        case _ => Nil
      }
    case _ => Nil
  }

  private def withers(c: ScClass): Seq[String] =
    c.parameters.map { p =>
      val tpe = p.typeElement.fold("Any")(_.getText)
      s"def with${p.name.capitalize}(${p.name}: $tpe): ${c.name} = ???"
    }

  private def accessors(c: ScClass, keyword: String): Seq[String] =
    plainParams(c).map(p => s"$keyword ${p.name}: ${p.typeElement.fold("Any")(_.getText)} = ???")

  class DataViaFunctions extends SyntheticMembersInjector {
    override def needsCompanionObject(source: ScTypeDefinition): Boolean = isData(source)
    override def injectFunctions(source: ScTypeDefinition): Seq[String] = source match {
      case c: ScClass if isData(c) => accessors(c, "def") ++ withers(c)
      case _                       => companionApply(source)
    }
  }

  class DataViaMembers extends SyntheticMembersInjector {
    override def needsCompanionObject(source: ScTypeDefinition): Boolean = isData(source)
    override def injectMembers(source: ScTypeDefinition): Seq[String] = source match {
      case c: ScClass if isData(c) => accessors(c, "val")
      case _                       => Nil
    }
    override def injectFunctions(source: ScTypeDefinition): Seq[String] = source match {
      case c: ScClass if isData(c) => withers(c)
      case _                       => companionApply(source)
    }
  }

  class DataViaPromotion extends SyntheticMembersInjector {
    override def needsCompanionObject(source: ScTypeDefinition): Boolean = isData(source)
    override def promotedParameters(source: ScClass): Set[String] =
      if (isData(source)) plainParams(source).map(_.name).toSet else Set.empty
    override def injectFunctions(source: ScTypeDefinition): Seq[String] = source match {
      case c: ScClass if isData(c) => withers(c)
      case _                       => companionApply(source)
    }
  }
}
