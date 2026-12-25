package org.jetbrains.plugins.scala.lang.macros

import com.intellij.openapi.application.ApplicationManager
import org.jetbrains.plugins.scala.annotator.ScalaHighlightingTestBase
import org.jetbrains.plugins.scala.lang.psi.api.base.{ScModifierList, ScPrimaryConstructor}
import org.jetbrains.plugins.scala.lang.psi.api.statements.ScFunctionDefinition
import org.jetbrains.plugins.scala.lang.psi.api.toplevel.ScModifierListOwner
import org.jetbrains.plugins.scala.lang.psi.api.toplevel.typedef.{ScClass, ScMember}
import org.jetbrains.plugins.scala.lang.psi.impl.toplevel.typedef.SyntheticMembersInjector

/**
 * Changes a compiler plugin makes to what was written: modifiers and the parameters of the primary constructor.
 */
class SyntheticMembersInjectorSignatureTest extends ScalaHighlightingTestBase {

  import SyntheticMembersInjectorSignatureTest._

  private val Prelude =
    """class data extends scala.annotation.StaticAnnotation
      |class event extends scala.annotation.StaticAnnotation
      |class key extends scala.annotation.StaticAnnotation
      |class Instant
      |""".stripMargin

  private def register(injector: SyntheticMembersInjector): Unit =
    ApplicationManager.getApplication.getExtensionArea
      .getExtensionPoint(SyntheticMembersInjector.EP_NAME)
      .registerExtension(injector, getTestRootDisposable)

  private def check(name: String, code: String, expected: String*): Unit = {
    getFixture.configureByText(s"$name.scala", s"package $name\n" + Prelude + code)
    org.junit.Assert.assertEquals(expected.mkString("\n"), errorsFromScalaCode(getFixture.getFile).mkString("\n"))
  }

  def testFinalClass(): Unit = {
    register(new Modifiers)
    check("finalClass", "@data class A(n: Int)\nobject A { class B extends A(1) }\n",
      "Error(A,Illegal inheritance from final class 'A')")
  }

  def testPrivateConstructor(): Unit = {
    register(new Modifiers)
    check("privateConstructor", "@data class A(n: Int)\nobject A { def make = new A(1) }\nobject U { val a = new A(1) }\n",
      "Error((1),No constructor accessible from here)")
  }

  def testFinalMember(): Unit = {
    register(new Modifiers)
    check("finalMember", "class A { @key def k: Int = 1 }\nclass B extends A { override def k: Int = 2 }\n",
      "Error(k,Method 'k' cannot override final member)")
  }

  def testModifiersWithoutInjector(): Unit =
    check("noInjector", "@data class A(n: Int)\nclass B extends A(1)\nclass C { @key def k = 1 }\nclass D extends C { override def k = 2 }\n")

  def testDroppedDefaults(): Unit = {
    register(new ConstructorParameters)
    check("droppedDefaults", "@data class Foo(n: Int = 0, s: String) { def m = n; def sum: Int = n + 1; def u = n; val v: Int = u }\nobject U { new Foo(1, \"\"); new Foo(s = \"\") }\n",
      "Error((s = \"\"),Unspecified value parameters: n: Int)")
  }

  /** The message still names the written constructor. */
  def testAddedParameter(): Unit = {
    register(new ConstructorParameters)
    check("addedParameter",
      """@event class E(val a: Int, n: Int = 1) { def m = a; def twice: Int = n * 2 }
        |class F extends E(1)
        |object U {
        |  val t = new Instant
        |  new E(1); new E(1, 2, t); new E(1, validTime = t); new E(a = 1, validTime = t)
        |  new E(1, 2, 3); new E(1, 2, t, t)
        |}
        |""".stripMargin,
      "Error(3,Type mismatch, expected: Instant, actual: Int)",
      "Error(, t,Too many arguments for constructor E(Int, Int))")
  }

  def testAddedParameterWithoutInjector(): Unit =
    check("addedParameterNoInjector", "@event class E(val a: Int)\nobject U { val t = new Instant; new E(1, t) }\n",
      "Error(, t,Too many arguments for constructor E(Int))")
}

object SyntheticMembersInjectorSignatureTest {
  private def annotated(owner: ScMember, name: String): Boolean =
    owner.annotations.exists(_.typeElement.getText == name)

  /** `@data` classes are final with a private constructor; `@key` members are final. */
  class Modifiers extends SyntheticMembersInjector {
    override def rewriteModifiers(owner: ScModifierListOwner, written: ScModifierList): Option[String] = owner match {
      case c: ScClass if annotated(c, "data")              => Some(written.getText + " final")
      case f: ScFunctionDefinition if annotated(f, "key")  => Some(written.getText + " final")
      case p: ScPrimaryConstructor if p.getParent.isInstanceOf[ScClass] &&
        annotated(p.getParent.asInstanceOf[ScClass], "data") => Some("private")
      case _ => None
    }
  }

  /** `@data` drops default arguments from the constructor; `@event` appends `validTime` with a default. */
  class ConstructorParameters extends SyntheticMembersInjector {
    override def rewriteConstructorParameters(source: ScClass): Option[String] =
      if (annotated(source, "data"))
        source.constructor.map(_.parameterList.clauses.map(_.parameters.map(p => s"${p.name}: ${p.typeElement.fold("Any")(_.getText)}").mkString("(", ", ", ")")).mkString)
      else if (annotated(source, "event"))
        source.constructor.map { c =>
          val written = c.parameterList.clauses.flatMap(_.parameters).map(_.getText)
          (written :+ "validTime: Instant = ???").mkString("(", ", ", ")")
        }
      else None
  }
}
