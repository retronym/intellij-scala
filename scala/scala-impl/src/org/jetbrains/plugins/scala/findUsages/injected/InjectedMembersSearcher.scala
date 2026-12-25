package org.jetbrains.plugins.scala.findUsages.injected

import com.intellij.psi.search.searches.ReferencesSearch
import com.intellij.psi.search.{PsiSearchHelper, TextOccurenceProcessor, UsageSearchContext}
import com.intellij.psi.util.PsiTreeUtil
import com.intellij.psi.{PsiElement, PsiReference}
import com.intellij.util.{Processor, QueryExecutor}
import org.jetbrains.plugins.scala.extensions.inReadAction
import org.jetbrains.plugins.scala.lang.psi.ScalaPsiUtil
import org.jetbrains.plugins.scala.lang.psi.api.base.ScReference
import org.jetbrains.plugins.scala.lang.psi.api.statements.{ScFunction, ScValueOrVariable}
import org.jetbrains.plugins.scala.lang.psi.api.toplevel.ScNamedElement
import org.jetbrains.plugins.scala.lang.psi.api.toplevel.typedef.{ScMember, ScTypeDefinition}

/**
 * Usages of a written element include the usages of the members a
 * [[org.jetbrains.plugins.scala.lang.psi.impl.toplevel.typedef.SyntheticMembersInjector]] derived from it.
 */
class InjectedMembersSearcher extends QueryExecutor[PsiReference, ReferencesSearch.SearchParameters] {

  import InjectedMembersSearcher._

  override def execute(parameters: ReferencesSearch.SearchParameters, consumer: Processor[_ >: PsiReference]): Boolean = {
    val element = parameters.getElementToSearch
    val names = inReadAction {
      element match {
        case named: ScNamedElement if named.isValid => namesOfMembersInjectedFor(named)
        case _                                      => Set.empty[String]
      }
    }
    if (names.isEmpty) return true

    val scope = inReadAction(parameters.getEffectiveSearchScope)
    val processor = new TextOccurenceProcessor {
      override def execute(occurrence: PsiElement, offsetInElement: Int): Boolean = inReadAction {
        occurrence match {
          case reference: ScReference if injectedMember(reference.resolve()).exists(_.syntheticNavigationElement == element) =>
            consumer.process(reference)
          case _ => true
        }
      }
    }
    val helper = PsiSearchHelper.getInstance(parameters.getProject)
    names.forall(helper.processElementsWithWord(processor, scope, _, UsageSearchContext.IN_CODE, true))
  }
}

object InjectedMembersSearcher {
  private def namesOfMembersInjectedFor(element: ScNamedElement): Set[String] = {
    val owner = Option(PsiTreeUtil.getContextOfType(element, true, classOf[ScTypeDefinition]))
    val owners = owner.toSeq ++ owner.flatMap(o => ScalaPsiUtil.getCompanionModule(o).orElse(o.fakeCompanionModule))
    owners
      .flatMap(o => o.syntheticMethods ++ o.syntheticMembers)
      .filter(_.syntheticNavigationElement == element)
      .flatMap {
        case value: ScValueOrVariable => value.declaredNames
        case function: ScFunction     => Seq(function.name)
        case _                        => Seq.empty
      }
      .toSet
  }

  private def injectedMember(resolved: PsiElement): Option[ScMember] = resolved match {
    case function: ScFunction  => Some(function)
    case named: ScNamedElement => Option(named.nameContext).collect { case member: ScValueOrVariable => member }
    case _                     => None
  }
}
