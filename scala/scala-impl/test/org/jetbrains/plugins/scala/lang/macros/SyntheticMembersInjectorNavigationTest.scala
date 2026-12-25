package org.jetbrains.plugins.scala.lang.macros

import com.intellij.openapi.application.ApplicationManager
import com.intellij.psi.PsiElement
import org.jetbrains.plugins.scala.lang.navigation.GoToDeclarationTestBase
import org.jetbrains.plugins.scala.lang.psi.api.base.ScPrimaryConstructor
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

  def testApplySugarToConstructor(): Unit = {
    register(new Factory)
    doTest(Prelude + s"@data class Foo(n: Int)\nobject Foo\nobject U { Fo${CARET}o(1) }\n", (is[ScPrimaryConstructor], "Foo"))
  }

  def testNamedArgumentOfApplyToParameter(): Unit = {
    register(new Factory)
    doTest(Prelude + s"@data class Foo(n: Int)\nobject Foo\nobject U { Foo(${CARET}n = 1) }\n", (is[ScClassParameter], "n"))
  }

  def testValToParameter(): Unit = {
    register(new Withers(linked = true))
    doTest(Prelude + s"@data class Foo(n: Int)\nobject U { (null: Foo).n${CARET}Info }\n", (is[ScClassParameter], "n"))
  }

  def testValWithoutLink(): Unit = {
    register(new Withers(linked = false))
    doTest(Prelude + s"@data class Foo(n: Int)\nobject U { (null: Foo).n${CARET}Info }\n", (is[ScClass], "Foo"))
  }

  private def usagesOfParameter(code: String): Seq[String] = {
    configureFromFileText(Prelude + code)
    val parameter = com.intellij.psi.util.PsiTreeUtil.findChildrenOfType(getFile, classOf[ScClassParameter]).iterator().next()
    val references = com.intellij.psi.search.searches.ReferencesSearch.search(parameter).findAll()
    import scala.jdk.CollectionConverters._
    references.asScala.toSeq.map(_.getElement.getText).sorted
  }

  private val Uses =
    """@data class Foo(n: Int) { def twice = n * 2 }
      |object U { val foo: Foo = null; foo.withN(1); foo.nInfo; foo.twice }
      |""".stripMargin

  def testUsagesOfParameterIncludeInjectedMembers(): Unit = {
    register(new Withers(linked = true))
    org.junit.Assert.assertEquals(Seq("foo.nInfo", "foo.withN", "n"), usagesOfParameter(Uses))
  }

  def testNamedArgumentOfInjectedMethodIsUsageOfParameter(): Unit = {
    register(new Withers(linked = true))
    org.junit.Assert.assertEquals(
      Seq("foo.withN", "n"),
      usagesOfParameter("@data class Foo(n: Int)\nobject U { val foo: Foo = null; foo.withN(n = 1) }\n")
    )
  }

  def testNamedArgumentOfRewrittenConstructorIsUsageOfParameter(): Unit = {
    register(new SameConstructor)
    org.junit.Assert.assertEquals(
      Seq("n", "n"),
      usagesOfParameter("@data class Foo(n: Int) { def m = n }\nobject U { new Foo(n = 1) }\n")
    )
  }

  def testRenameKeepsDerivedNames(): Unit = {
    register(new Withers(linked = true))
    configureFromFileText(Prelude + s"@data class Foo(${CARET}n: Int) { def m = n }\nobject U { val foo: Foo = null; foo.withN(1); foo.withN(n = 2); foo.nInfo }\n")
    getFixture.renameElementAtCaret("count")
    org.junit.Assert.assertEquals(Prelude + "@data class Foo(count: Int) { def m = count }\nobject U { val foo: Foo = null; foo.withN(1); foo.withN(count = 2); foo.nInfo }", getFile.getText)
  }

  /** What platform actions that know nothing of injected members navigate to. */
  def testNavigationElementOfInjectedMethod(): Unit = {
    def navigationElement(linked: Boolean): String = {
      register(new Withers(linked))
      configureFromFileText(Prelude + s"@data class Foo(n: Int)\nobject U { val foo: Foo = null; foo.with${CARET}N(1) }\n")
      val target = getFile.findReferenceAt(getEditor.getCaretModel.getOffset).resolve().getNavigationElement
      target.getText.linesIterator.next()
    }
    org.junit.Assert.assertEquals("n: Int", navigationElement(linked = true))
  }

  def testNavigationElementOfInjectedMethodWithoutLink(): Unit = {
    register(new Withers(linked = false))
    configureFromFileText(Prelude + s"@data class Foo(n: Int)\nobject U { val foo: Foo = null; foo.with${CARET}N(1) }\n")
    val target = getFile.findReferenceAt(getEditor.getCaretModel.getOffset).resolve().getNavigationElement
    org.junit.Assert.assertEquals("@data class Foo(n: Int)", target.getText)
  }

  def testUsagesOfParameterWithoutLink(): Unit = {
    register(new Withers(linked = false))
    org.junit.Assert.assertEquals(Seq("n"), usagesOfParameter(Uses))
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
      parameters(source).filter(_ => source.name != "NoVals").map(p => s"val ${p.name}Info: String = ???")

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

  /** `apply` on the companion of a `@data` class, standing for the primary constructor. */
  class Factory extends SyntheticMembersInjector {
    private def dataClass(source: ScTypeDefinition): Option[ScClass] = source match {
      case o: org.jetbrains.plugins.scala.lang.psi.api.toplevel.typedef.ScObject =>
        org.jetbrains.plugins.scala.lang.psi.ScalaPsiUtil.getCompanionModule(o).collect {
          case c: ScClass if c.annotations.exists(_.typeElement.getText == "data") => c
        }
      case _ => None
    }

    override def injectFunctions(source: ScTypeDefinition): Seq[String] =
      dataClass(source).toSeq.map(c => s"def apply(${c.constructor.get.parameterList.clauses.flatMap(_.parameters).map(_.getText).mkString(", ")}): ${c.name} = ???")

    override def sourceElement(source: ScTypeDefinition, injected: ScMember): Option[PsiElement] =
      dataClass(source).flatMap(_.constructor)
  }

  class SameConstructor extends SyntheticMembersInjector {
    override def rewriteConstructorParameters(source: ScClass): Option[String] =
      if (source.annotations.exists(_.typeElement.getText == "data")) source.constructor.map(_.parameterList.getText) else None
  }
}
