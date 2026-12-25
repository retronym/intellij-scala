package org.jetbrains.plugins.scala.lang.macros

import com.intellij.openapi.application.ApplicationManager
import com.intellij.psi.PsiElement
import org.jetbrains.plugins.scala.lang.navigation.GoToDeclarationTestBase
import org.jetbrains.plugins.scala.lang.psi.api.statements.ScValueOrVariable
import org.jetbrains.plugins.scala.lang.psi.api.statements.params.ScClassParameter
import org.jetbrains.plugins.scala.lang.psi.api.toplevel.ScNamedElement
import org.jetbrains.plugins.scala.lang.psi.api.toplevel.typedef.{ScClass, ScMember, ScTypeDefinition}
import org.jetbrains.plugins.scala.lang.psi.impl.toplevel.typedef.SyntheticMembersInjector

/** Navigation from a use of an injected member to the written element it stands for. */
class SyntheticMembersInjectorNavigationTest extends GoToDeclarationTestBase {

  import SyntheticMembersInjectorNavigationTest._

  private val Prelude = "class data extends scala.annotation.StaticAnnotation\n"

  private def register(injector: SyntheticMembersInjector): Unit =
    ApplicationManager.getApplication.getExtensionArea
      .getExtensionPoint(SyntheticMembersInjector.EP_NAME)
      .registerExtension(injector, getTestRootDisposable)

  def testFunctionToParameter(): Unit = {
    register(new Withers(linked = true))
    doTest(Prelude + s"@data class Foo(n: Int)\nobject U { (null: Foo).with${CARET}N(1) }\n", (is[ScClassParameter], "n"))
  }

  def testFunctionWithoutLink(): Unit = {
    register(new Withers(linked = false))
    doTest(Prelude + s"@data class Foo(n: Int)\nobject U { (null: Foo).with${CARET}N(1) }\n", (is[ScClass], "Foo"))
  }

  def testValToParameter(): Unit = {
    register(new Withers(linked = true))
    doTest(Prelude + s"@data class Foo(n: Int)\nobject U { (null: Foo).n${CARET}Info }\n", (is[ScClassParameter], "n"))
  }

  def testValWithoutLink(): Unit = {
    register(new Withers(linked = false))
    doTest(Prelude + s"@data class Foo(n: Int)\nobject U { (null: Foo).n${CARET}Info }\n", (is[ScClass], "Foo"))
  }
}

object SyntheticMembersInjectorNavigationTest {
  /** For each parameter `n` of a `@data` class: `def withN(n: T): C` and `val nInfo: String`. */
  class Withers(linked: Boolean) extends SyntheticMembersInjector {
    private def parameters(source: ScTypeDefinition): Seq[ScClassParameter] = source match {
      case c: ScClass if c.annotations.exists(_.typeElement.getText == "data") => c.parameters
      case _ => Seq.empty
    }

    override def injectFunctions(source: ScTypeDefinition): Seq[String] =
      parameters(source).map(p => s"def with${p.name.capitalize}(${p.name}: ${p.typeElement.fold("Any")(_.getText)}): ${source.name} = ???")

    override def injectMembers(source: ScTypeDefinition): Seq[String] =
      parameters(source).map(p => s"val ${p.name}Info: String = ???")

    override def sourceElement(source: ScTypeDefinition, injected: ScMember): Option[PsiElement] =
      if (!linked) None
      else {
        val name = injected match {
          case v: ScValueOrVariable => v.declaredNames.headOption.map(_.stripSuffix("Info"))
          case n: ScNamedElement    => Some(n.name.stripPrefix("with")).map(s => s.take(1).toLowerCase + s.drop(1))
          case _                    => None
        }
        parameters(source).find(p => name.contains(p.name))
      }
  }
}
