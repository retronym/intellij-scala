package org.jetbrains.plugins.scala.lang.macros

import com.intellij.openapi.application.ApplicationManager
import org.jetbrains.plugins.scala.annotator.ScalaHighlightingTestBase
import org.jetbrains.plugins.scala.lang.psi.ScalaPsiUtil
import org.jetbrains.plugins.scala.lang.psi.api.statements.{ScFunctionDefinition, ScPatternDefinition}
import org.jetbrains.plugins.scala.lang.psi.api.toplevel.typedef.{ScClass, ScObject, ScTypeDefinition}
import org.jetbrains.plugins.scala.lang.psi.impl.toplevel.typedef.{InjectedTextProblems, SyntheticMembersInjector}

import scala.collection.mutable

/**
 * A companion member whose type is computed from a member of the class, as the Optimus entity plugin adds
 * `Foo.x: PropertyInfo[Foo, R]` for `val x: R`. When `R` is inferred, an injector that asks for it while the
 * companion's members are being collected can re-enter that collection. One that leaves the type to be inferred cannot.
 */
class SyntheticMembersInjectorLazinessTest extends ScalaHighlightingTestBase {

  import SyntheticMembersInjectorLazinessTest._

  private val Prelude =
    """class entity extends scala.annotation.StaticAnnotation
      |trait PropertyInfo[E, R] { def :=(r: R): Unit }
      |""".stripMargin

  private val Independent =
    """@entity class Foo { val x = 1; val s = "a" }
      |object U { Foo.x := 2; Foo.s := "b" }
      |""".stripMargin

  /** The inferred type of `y` depends on the companion member for `x`. scalac completes both. */
  private val ThroughCompanion =
    """@entity class Foo { val x = 1; val y = Foo.x }
      |object U {
      |  Foo.x := 2
      |  val px: PropertyInfo[Foo, Int] = Foo.x
      |  val py: PropertyInfo[Foo, PropertyInfo[Foo, Int]] = Foo.y
      |}
      |""".stripMargin

  private def register(injector: SyntheticMembersInjector): Unit =
    ApplicationManager.getApplication.getExtensionArea
      .getExtensionPoint(SyntheticMembersInjector.EP_NAME)
      .registerExtension(injector, getTestRootDisposable)

  private def typeRequestsWhileCollecting(injector: SyntheticMembersInjector)(body: => Unit): Int = {
    val requests = mutable.Buffer.empty[String]
    SyntheticMembersInjector.onTypeRequestedWhileCollecting = (by, element) =>
      if (by eq injector) requests.synchronized(requests += element.getText)
    try body
    finally SyntheticMembersInjector.onTypeRequestedWhileCollecting = null
    requests.size
  }

  def testLazyIndependent(): Unit = {
    register(new LazyPropertyInfos)
    assertNoErrors(Prelude + Independent)
  }

  def testLazyThroughCompanion(): Unit = {
    register(new LazyPropertyInfos)
    assertNoErrors(Prelude + ThroughCompanion)
  }

  def testLazyInjectorRequestsNoTypes(): Unit = {
    val injector = new LazyPropertyInfos
    register(injector)
    val requests = typeRequestsWhileCollecting(injector)(assertNoErrors(Prelude + ThroughCompanion))
    org.junit.Assert.assertEquals(0, requests)
  }

  def testEagerIndependent(): Unit = {
    register(new EagerPropertyInfos)
    assertNoErrors(Prelude + Independent)
  }

  def testEagerInjectorRequestsTypes(): Unit = {
    val injector = new EagerPropertyInfos
    register(injector)
    val requests = typeRequestsWhileCollecting(injector)(errorsFromScalaCode(Prelude + Independent))
    org.junit.Assert.assertTrue(requests > 0)
  }

  private val DefsThroughCompanion =
    """@entity class Foo { val x = 1; def y = Foo.x; def z = Foo.y }
      |object U {
      |  val py: PropertyInfo[Foo, PropertyInfo[Foo, Int]] = Foo.y
      |  val pz: PropertyInfo[Foo, PropertyInfo[Foo, PropertyInfo[Foo, Int]]] = Foo.z
      |}
      |""".stripMargin

  def testLazyDefsThroughCompanion(): Unit = {
    register(new LazyPropertyInfos)
    assertNoErrors(Prelude + DefsThroughCompanion)
  }

  /** One step through the companion recovers: a result reached through a recursion is not cached, and is recomputed. */
  def testEagerThroughCompanion(): Unit = {
    register(new EagerPropertyInfos)
    assertNoErrors(Prelude + ThroughCompanion)
  }

  /** Two steps do not: the type the injector asked for during the recursion was unknown, and it wrote `Any` into the member. */
  def testEagerDefsThroughCompanion(): Unit = {
    register(new EagerPropertyInfos)
    assertErrorsText(
      Prelude + DefsThroughCompanion,
      "Error(Foo.z,Expression of type PropertyInfo[Foo, Any] doesn't conform to expected type PropertyInfo[Foo, PropertyInfo[Foo, PropertyInfo[Foo, Int]]])"
    )
  }

  /**
   * A question that looks syntactic can need the members of the class: whether a parameter has a default argument
   * looks at the overridden method. The inner question is answered as if the injector did nothing, and is reported.
   */
  def testReentrantShapeQuestionIsCutAndReported(): Unit = {
    val injector = new ReentrantHiddenMembers
    register(injector)
    val reported = mutable.Buffer.empty[String]
    SyntheticMembersInjector.onReentered = (by, question, _) => if (by eq injector) reported.synchronized(reported += question)
    try assertNoErrors("class C { def f(a: Int): Int = a }\nobject U { new C().f(1) }\n")
    finally SyntheticMembersInjector.onReentered = null
    org.junit.Assert.assertTrue(reported.toString, reported.contains("hiddenMembers"))
  }

  /** Errors in injected text are not shown in the editor. `InjectedTextProblems` reports them to a test. */
  def testProblemsInInjectedText(): Unit = {
    register(new InjectsTypos)
    register(new InjectsConstructor)
    getFixture.configureByText("typos.scala", "object First\nclass Asked(a: Int, b: Int)\nobject O { class C }\n")
    val asked = getFixture.getFile.asInstanceOf[org.jetbrains.plugins.scala.lang.psi.api.ScalaFile].typeDefinitions(1)
    org.junit.Assert.assertEquals(1, asked.syntheticMethods.size)
    org.junit.Assert.assertEquals("", InjectedTextProblems.in(asked).mkString("\n"))
    val o = getFixture.getFile.asInstanceOf[org.jetbrains.plugins.scala.lang.psi.api.ScalaFile].typeDefinitions(2)
    org.junit.Assert.assertEquals(
      """InjectsTypos: Cannot resolve symbol ???: at `???:` in `val typo = (???: Int).toString`
        |InjectsTypos: Cannot resolve symbol Missing at `Missing` in `val unknown: Missing = ???`
        |InjectsTypos: Expression of type String doesn't conform to expected type Int at `""` in `val mismatch: Int = ""`""".stripMargin,
      InjectedTextProblems.in(o).map(_.toString).mkString("\n")
    )
  }
}

object SyntheticMembersInjectorLazinessTest {
  class InjectsConstructor extends SyntheticMembersInjector {
    override def injectFunctions(source: ScTypeDefinition): Seq[String] =
      if (source.name == "Asked" && source.isInstanceOf[ScClass]) Seq("def this(a: Int) = this(a, 0)") else Seq.empty
  }

  class InjectsTypos extends SyntheticMembersInjector {
    override def injectMembers(source: ScTypeDefinition): Seq[String] =
      if (source.name != "O") Seq.empty
      else Seq(
        "val fine = (??? : Int).toString",
        "val typo = (???: Int).toString",
        "val unknown: Missing = ???",
        "val mismatch: Int = \"\"",
        "val top: C = ???",
        "val ascribed = (null: C)",
        "val inBlock = { val x: C = null; 1 }",
        "val qualified = { val x: O.C = null; 1 }",
        "val function: C => Int = (c: C) => 1",
        "val tupled = { val t: (C, Int) = null; val c: C = t._1; 1 }",
        "final def one: Int = 1",
        "override def toString: String = \"\"",
      )
  }

  class ReentrantHiddenMembers extends SyntheticMembersInjector {
    override def hiddenMembers(source: ScTypeDefinition): Set[String] = {
      source.functions.foreach(_.parameters.foreach(_.isDefaultParam))
      Set.empty
    }
  }

  private def entityVals(companion: ScTypeDefinition): Seq[(ScClass, ScPatternDefinition)] =
    entityClass(companion).flatMap(c => c.members.collect { case v: ScPatternDefinition => (c, v) })

  private def entityDefs(companion: ScTypeDefinition): Seq[(ScClass, ScFunctionDefinition)] =
    entityClass(companion).flatMap(c => c.members.collect { case f: ScFunctionDefinition if f.parameters.isEmpty => (c, f) })

  private def entityClass(companion: ScTypeDefinition): Seq[ScClass] = companion match {
    case o: ScObject =>
      ScalaPsiUtil.getCompanionModule(o).toSeq.collect {
        case c: ScClass if c.annotations.exists(_.typeElement.getText == "entity") => c
      }
    case _ => Seq.empty
  }

  private def isEntity(source: ScTypeDefinition): Boolean =
    source.isInstanceOf[ScClass] && source.annotations.exists(_.typeElement.getText == "entity")

  /** Asks for the type of each `val` while the companion's members are collected. */
  class EagerPropertyInfos extends SyntheticMembersInjector {
    override def needsCompanionObject(source: ScTypeDefinition): Boolean = isEntity(source)
    override def injectMembers(source: ScTypeDefinition): Seq[String] = {
      for {
        (c, v) <- entityVals(source)
        name   <- v.declaredNames
      } yield s"val $name: PropertyInfo[${c.name}, ${v.`type`().fold(_ => "Any", _.canonicalText)}] = ???"
    } ++ entityDefs(source).map { case (c, f) =>
      s"val ${f.name}: PropertyInfo[${c.name}, ${f.returnType.fold(_ => "Any", _.canonicalText)}] = ???"
    }
  }

  /** Names the members from syntax and leaves each type to be inferred when the member is used. */
  class LazyPropertyInfos extends SyntheticMembersInjector {
    override def needsCompanionObject(source: ScTypeDefinition): Boolean = isEntity(source)
    override def injectMembers(source: ScTypeDefinition): Seq[String] = {
      for {
        (c, v) <- entityVals(source)
        name   <- v.declaredNames
      } yield lazyInfo(c, name)
    } ++ entityDefs(source).map { case (c, f) => lazyInfo(c, f.name) }

    private def lazyInfo(c: ScClass, name: String) =
      s"val $name = { def info[R](r: R): PropertyInfo[${c.name}, R] = ???; info((??? : ${c.name}).$name) }"
  }
}
