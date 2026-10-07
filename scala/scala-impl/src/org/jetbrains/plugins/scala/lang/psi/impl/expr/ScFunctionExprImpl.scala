package org.jetbrains.plugins.scala.lang.psi.impl.expr

import com.intellij.lang.ASTNode
import com.intellij.psi._
import com.intellij.psi.impl.source.tree.LeafPsiElement
import com.intellij.psi.scope._
import org.jetbrains.plugins.scala.lang.lexer.ScalaTokenType
import org.jetbrains.plugins.scala.lang.psi.api.ScalaPsiElement
import org.jetbrains.plugins.scala.lang.psi.api.expr._
import org.jetbrains.plugins.scala.lang.psi.api.statements.params.{ScParameter, ScParameters}
import org.jetbrains.plugins.scala.lang.psi.types.api.{ContextFunctionType, FunctionType, Singleton}
import org.jetbrains.plugins.scala.lang.psi.types.result._
import org.jetbrains.plugins.scala.lang.psi.types.{ScLiteralType, ScType, api}

class ScFunctionExprImpl(node: ASTNode) extends ScExpressionImplBase(node) with ScFunctionExpr {

  override def parameters: Seq[ScParameter] = params.params

  override def params: ScParameters = findChildByClass(classOf[ScParameters])

  override def result: Option[ScExpression] = findChild[ScExpression]

  override def hasParentheses: Boolean = leftParen.isDefined && rightParen.isDefined

  override def leftParen: Option[PsiElement] = params.clauses.head.getFirstChild match {
    case e: LeafPsiElement if e.textMatches("(") => Some(e)
    case _                                       => None
  }

  override def rightParen: Option[PsiElement] = params.clauses.head.getLastChild match {
    case e: LeafPsiElement if e.textMatches(")") => Some(e)
    case _                                       => None
  }

  override def processDeclarations(processor: PsiScopeProcessor,
                                   state: ResolveState,
                                   lastParent: PsiElement,
                                   place: PsiElement): Boolean = {
    result match {
      case Some(x) if x == lastParent || (lastParent.isInstanceOf[ScalaPsiElement] &&
        x == lastParent.asInstanceOf[ScalaPsiElement].getDeepSameElementInContext) =>
        for (p <- parameters) {
          if (!processor.execute(p, state)) return false
        }
        true
      case _ => true
    }
  }

  private[this] def widenSingletonsInRetType(retType: ScType): ScType = retType match {
    case lit: ScLiteralType =>
      this.expectedType() match {
        case Some(FunctionType(expectedRetTpe, _)) =>
          val eTpe = expectedRetTpe.removeAbstracts
          if (!eTpe.isNothing && eTpe.conforms(Singleton)) lit
          else                                             lit.widen
        case _ => lit.widen
      }
    case tpe => tpe
  }

  protected override def innerType: TypeResult = {
    val paramTypes      = parameters.map(_.`type`().getOrNothing)
    // the result may not mention the literal's own parameters, as in scalac's `typedFunction`
    // (`(k: Key) => get(k)` for `def get(k: Key): k.V` is a `Key => Key#V`, not `Key => k.V`)
    val maybeResultType = result.map(r => ScBlock.avoidLocals(widenSingletonsInRetType(r.`type`().getOrAny), this))

    val functionTypeFactory =
      if (isContext) ContextFunctionType
      else           FunctionType

    val functionType = functionTypeFactory(maybeResultType.getOrElse(api.Unit), paramTypes)
    Right(functionType)
  }

  override def controlFlowScope: Option[ScalaPsiElement] = result

  override def toString: String = "FunctionExpression"

  override def isContext: Boolean =
    findChildByType[PsiElement](ScalaTokenType.ImplicitFunctionArrow) ne null
}