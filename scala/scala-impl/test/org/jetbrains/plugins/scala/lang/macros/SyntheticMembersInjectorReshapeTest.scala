package org.jetbrains.plugins.scala.lang.macros

import com.intellij.openapi.application.ApplicationManager
import org.jetbrains.plugins.scala.annotator.ScalaHighlightingTestBase
import org.jetbrains.plugins.scala.lang.psi.api.base.types.{ScAnnotTypeElement, ScFunctionalTypeElement, ScParenthesisedTypeElement, ScTupleTypeElement, ScTypeElement}
import org.jetbrains.plugins.scala.lang.psi.api.statements.ScPatternDefinition
import org.jetbrains.plugins.scala.lang.psi.api.toplevel.typedef.ScTypeDefinition
import org.jetbrains.plugins.scala.lang.psi.impl.toplevel.typedef.SyntheticMembersInjector

/**
 * Two reshapings the Optimus entity compiler plugin performs before typer, against stand-in definitions:
 * a function type annotated `@node` is a `NodeFunctionN`, and an `@async val` is a `def` with a `$queued` sibling.
 */
class SyntheticMembersInjectorReshapeTest extends ScalaHighlightingTestBase {

  import SyntheticMembersInjectorReshapeTest._

  private val Prelude =
    """class node extends scala.annotation.StaticAnnotation
      |class async extends scala.annotation.StaticAnnotation
      |trait NodeFunction1[-A, +B] { def nodeOnly: Int }
      |trait NodeFunction2[-A, -B, +C] { def nodeOnly: Int }
      |trait NodeFuture[T]
      |""".stripMargin

  private val NodeFunctionCode =
    """class G(val f: Int => String @node) { def k: Int = f.nodeOnly }
      |object U {
      |  def make(nf: NodeFunction1[Int, String]): G = new G(nf)
      |  def nested(fs: List[(Int, Int) => String @node]): Int = fs.head.nodeOnly
      |  def result(g: G): NodeFunction1[Int, String] = g.f
      |}
      |""".stripMargin

  private val AsyncValCode =
    """class C { @async val x: Int = 1; def inside: Int = x + 1 }
      |object U {
      |  def queued(c: C): NodeFuture[Int] = c.x$queued
      |  def value(c: C): Int = c.x
      |}
      |""".stripMargin

  private def register(injector: SyntheticMembersInjector): Unit =
    ApplicationManager.getApplication.getExtensionArea
      .getExtensionPoint(SyntheticMembersInjector.EP_NAME)
      .registerExtension(injector, getTestRootDisposable)

  def testNodeFunctionType(): Unit = {
    register(new NodeFunctionTypes)
    assertNoErrors(Prelude + NodeFunctionCode)
  }

  def testNodeFunctionTypeWithoutInjector(): Unit =
    assertTrue(errorsFromScalaCode(Prelude + NodeFunctionCode).nonEmpty)

  def testAsyncVal(): Unit = {
    register(new AsyncVals)
    assertNoErrors(Prelude + AsyncValCode)
  }

  def testAsyncValIsNotStable(): Unit = {
    register(new AsyncVals)
    val errors = errorsFromScalaCode(Prelude + "class C { @async val x: String = \"\" }; object U { def t(c: C): c.x.type = c.x }")
    assertTrue(errors.toString, errors.nonEmpty)
  }

  private def assertTrue(condition: Boolean): Unit = org.junit.Assert.assertTrue(condition)
  private def assertTrue(message: String, condition: Boolean): Unit = org.junit.Assert.assertTrue(message, condition)
}

object SyntheticMembersInjectorReshapeTest {

  class NodeFunctionTypes extends SyntheticMembersInjector {
    override def rewriteType(typeElement: ScTypeElement): Option[String] = typeElement match {
      case fn: ScFunctionalTypeElement =>
        fn.returnTypeElement.collect {
          case annotated: ScAnnotTypeElement if annotated.getText.endsWith("@node") =>
            val params = fn.paramTypeElement match {
              case tuple: ScTupleTypeElement                         => tuple.components.map(_.getText)
              case ScParenthesisedTypeElement(inner)                 => Seq(inner.getText)
              case single                                            => Seq(single.getText)
            }
            s"NodeFunction${params.size}[${(params :+ annotated.typeElement.getText).mkString(", ")}]"
        }
      case _ => None
    }
  }

  class AsyncVals extends SyntheticMembersInjector {
    private def asyncVals(source: ScTypeDefinition): Seq[ScPatternDefinition] =
      source.members.collect {
        case v: ScPatternDefinition if v.annotations.exists(_.typeElement.getText == "async") => v
      }

    override def hiddenMembers(source: ScTypeDefinition): Set[String] =
      asyncVals(source).flatMap(_.declaredNames).toSet

    override def injectFunctions(source: ScTypeDefinition): Seq[String] =
      for {
        v    <- asyncVals(source)
        tpe  <- v.typeElement.map(_.getText).toSeq
        name <- v.declaredNames
        text <- Seq(s"def $name: $tpe = ???", s"def $name$$queued: NodeFuture[$tpe] = ???")
      } yield text
  }
}
