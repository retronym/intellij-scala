package org.jetbrains.plugins.scala.lang.psi.impl.toplevel.typedef

import com.intellij.codeInsight.intention.CommonIntentionAction
import com.intellij.lang.annotation.{AnnotationSession, HighlightSeverity}
import com.intellij.openapi.editor.colors.TextAttributesKey
import com.intellij.openapi.util.TextRange
import org.jetbrains.plugins.scala.annotator.{DummyScalaAnnotationBuilder, ScalaAnnotationBuilder, ScalaAnnotationHolder, ScalaAnnotator}
import org.jetbrains.plugins.scala.extensions.PsiElementExt
import org.jetbrains.plugins.scala.lang.psi.api.toplevel.typedef.{ScMember, ScTypeDefinition}

import scala.annotation.nowarn

/**
 * The errors in the text that injectors returned for a class. The editor never shows them, because the text is in
 * no file: a member whose text has an error just gets a wrong or missing type. Intended for tests of injectors.
 */
object InjectedTextProblems {

  /**
   * @param injector whose text it is
   * @param member   the injected member
   * @param range    of the error, within the text of `member`
   * @param message  as the editor would word it
   */
  final case class Problem(injector: SyntheticMembersInjector, member: ScMember, range: TextRange, message: String) {
    override def toString: String =
      s"${injector.getClass.getSimpleName}: $message at `${range.substring(member.getText)}` in `${member.getText.linesIterator.nextOption().getOrElse("")}`"
  }

  /** The errors in the members injected into `source`, which may be a companion that an injector asked for. */
  def in(source: ScTypeDefinition): Seq[Problem] = {
    val members: Seq[ScMember] = source.syntheticMethods ++ source.syntheticMembers ++ source.syntheticTypeDefinitions
    for {
      member   <- members
      injector <- SyntheticMembersInjector.injectedBy(member).toSeq
      problem  <- errorsIn(member, injector)
    } yield problem
  }

  private def errorsIn(member: ScMember, injector: SyntheticMembersInjector): Seq[Problem] = {
    val problems = Seq.newBuilder[Problem]
    val start = member.getTextRange.getStartOffset

    implicit val holder: ScalaAnnotationHolder = new ScalaAnnotationHolder {
      //noinspection ApiStatus,UnstableApiUsage
      override def getCurrentAnnotationSession: AnnotationSession = new AnnotationSession(member.getContainingFile): @nowarn("cat=deprecation")

      override def isBatchMode: Boolean = false

      override def newAnnotation(severity: HighlightSeverity, message: String): ScalaAnnotationBuilder = builder(severity, message)

      override def newSilentAnnotation(severity: HighlightSeverity): ScalaAnnotationBuilder = builder(severity, null)

      private def builder(severity: HighlightSeverity, message: String) = new DummyScalaAnnotationBuilder(severity, message) {
        override def onCreate(severity: HighlightSeverity, message: String, range: TextRange, enforcedAttributes: TextAttributesKey, fixes: Seq[CommonIntentionAction]): Unit =
          if (severity == HighlightSeverity.ERROR && message != null)
            problems += Problem(injector, member, range.shiftLeft(start), message)
      }
    }

    val annotator = new ScalaAnnotator
    member.depthFirst().foreach(annotator.annotate(_, typeAware = true, checkShouldInspect = false))
    // Which modifiers a member may have is decided from where it is written, and this one is written nowhere.
    val ownModifiers = member.getModifierList.getTextRange.shiftLeft(start)
    problems.result().filterNot(problem => ownModifiers.contains(problem.range))
  }
}
