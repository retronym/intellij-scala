package org.jetbrains.plugins.scala.lang.psi.impl.toplevel.typedef

import com.intellij.openapi.diagnostic.{ControlFlowException, Logger}
import com.intellij.openapi.extensions.ExtensionPointName
import com.intellij.openapi.project.{DumbService, Project}
import com.intellij.openapi.util.Key
import com.intellij.psi.PsiElement
import org.jetbrains.plugins.scala.caches.{ModTracker, cachedInUserData}
import org.jetbrains.plugins.scala.components.libextensions.DynamicExtensionPoint
import org.jetbrains.plugins.scala.lang.psi.ScalaPsiUtil
import org.jetbrains.plugins.scala.lang.psi.api.base.types.ScTypeElement
import org.jetbrains.plugins.scala.lang.psi.api.statements.{ScFunction, ScParameterOwner, ScValueOrVariable}
import org.jetbrains.plugins.scala.lang.psi.api.base.ScModifierList
import org.jetbrains.plugins.scala.lang.psi.api.toplevel.{ScModifierListOwner, ScNamedElement}
import org.jetbrains.plugins.scala.lang.psi.api.statements.params.{ScClassParameter, ScParameter, ScParameters}
import org.jetbrains.plugins.scala.lang.psi.api.toplevel.templates.ScTemplateBody
import org.jetbrains.plugins.scala.lang.psi.api.toplevel.typedef.{ScClass, ScMember, ScObject, ScTemplateDefinition, ScTypeDefinition}
import org.jetbrains.plugins.scala.lang.psi.impl.ScalaPsiElementFactory

import scala.collection.immutable.ArraySeq
import scala.jdk.CollectionConverters._
import scala.util.control.ControlThrowable

class SyntheticMembersInjector {
  /**
    * This method allows to add custom functions to any class, object or trait.
    * This includes synthetic companion object.
    *
    * Context for this method will be class. So inner types and imports of this class
    * will not be available. But you can use anything outside of it.
    *
    * @param source class to inject functions
    * @return sequence of functions text
    */
  def injectFunctions(source: ScTypeDefinition): Seq[String] = Seq.empty

  /**
    * This method allows to add custom inner classes or objects to any class, object or trait.
    * This includes synthetic companion object.
    *
    * Context for this inner will be class. So inner types and imports of this class
    * will not be available. But you can use anything outside of it.
    *
    * @param source class to inject functions
    * @return sequence of inners text
    */
  def injectInners(source: ScTypeDefinition): Seq[String] = Seq.empty

  /**
    * Use this method to mark class or trait, that it requires companion object.
    * Note that object as source is not possible.
    *
    * @param source class or trait
    * @return if this source requires companion object
    */
  def needsCompanionObject(source: ScTypeDefinition): Boolean = false

  /**
    * Use this method to add supers to class, trait or object. This supers will be added to the end of source supers.
    * Be careful and avoid cycles as you can't use information about current supers of this class.
    *
    * @param source class, trait or object
    * @return sequence of strings, containing super types.
    */
  def injectSupers(source: ScTypeDefinition): Seq[String] = Seq.empty

  def injectMembers(source: ScTypeDefinition): Seq[String] = Seq.empty

  /**
    * Names of the plain primary constructor parameters of `source` that the compiler turns into public members,
    * as `case class` does for its first parameter clause.
    *
    * This is asked while the members of `source` are being computed. The answer must come from the syntax of `source`
    * alone: no resolve, no type inference, and no use of the members or supers of `source`.
    *
    * @param source class whose parameters are promoted
    * @return names of the promoted parameters
    */
  def promotedParameters(source: ScClass): Set[String] = Set.empty

  /**
    * Names of the members written in `source` that the compiler removes or replaces. A replacement is added with
    * [[injectFunctions]] or [[injectMembers]].
    *
    * As for [[promotedParameters]], the answer must come from the syntax of `source` alone.
    *
    * @param source class, trait or object
    * @return names of the hidden members
    */
  def hiddenMembers(source: ScTypeDefinition): Set[String] = Set.empty

  /**
    * The type the compiler sees in place of a written type, as source text that is resolved where `typeElement` stands.
    *
    * This is asked for every written type, so it should decide from the syntax of `typeElement` and return quickly.
    * The returned text is asked about in turn and must not be rewritten again.
    *
    * @param typeElement type as written
    * @return text of the replacement type, or `None` to keep the written type
    */
  def rewriteType(typeElement: ScTypeElement): Option[String] = None

  /**
    * The modifiers the compiler gives a class, member, constructor or parameter in place of the written ones,
    * as source text such as `"final"` or `"private[this] final"`.
    *
    * This is asked for every declaration, so it should decide from the syntax of `owner` and return quickly.
    * It must read the written modifiers from `written`, not from `owner`.
    *
    * @param owner   declaration as written
    * @param written modifiers as written
    * @return text of all modifiers of the declaration, or `None` to keep the written ones
    */
  def rewriteModifiers(owner: ScModifierListOwner, written: ScModifierList): Option[String] = None

  /**
    * The parameter clauses the compiler gives the primary constructor of `source` in place of the written ones,
    * as source text such as `"(a: Int, validTime: Instant = ???)"`. Only the presence of a default argument matters.
    *
    * The class body still sees the written parameters. As for [[promotedParameters]], the answer must come from
    * the syntax of `source` alone.
    *
    * @param source class whose primary constructor is changed
    * @return text of all parameter clauses, or `None` to keep the written ones
    */
  def rewriteConstructorParameters(source: ScClass): Option[String] = None

  /**
    * The written element an injected member stands for, such as the constructor parameter behind an accessor.
    * Navigation from a use of the injected member leads there. Without one it leads to `source`.
    *
    * When the element is a constructor or method, or a parameter of one, a named argument of an injected method
    * is a use of the written parameter of the same name.
    *
    * @param source   class, trait or object the member was injected into
    * @param injected member created from the text this injector returned
    * @return element in the source file
    */
  def sourceElement(source: ScTypeDefinition, injected: ScMember): Option[PsiElement] = None
}

object SyntheticMembersInjector {
  type Kind = Kind.Value
  object Kind extends Enumeration {
    val Class, Object, Trait = Value
  }

  private val CLASS_NAME = "org.intellij.scala.syntheticMemberInjector"

  val EP_NAME: ExtensionPointName[SyntheticMembersInjector] = ExtensionPointName.create(CLASS_NAME)
  val DYN_EP: DynamicExtensionPoint[SyntheticMembersInjector] = new DynamicExtensionPoint[SyntheticMembersInjector]

  private def implementations(implicit p: Project): Seq[SyntheticMembersInjector] =
    EP_NAME.getExtensions.toSeq ++ DYN_EP.getExtensions

  /**
   * The injectors that override the method `name`. The questions about what was written are asked for every
   * declaration, so an injector that does not answer one is not asked.
   */
  private final class Implementing(name: String) {
    private val overrides = new ClassValue[java.lang.Boolean] {
      override def computeValue(injector: Class[_]): java.lang.Boolean =
        injector.getMethods.exists(m => m.getName == name && m.getDeclaringClass != classOf[SyntheticMembersInjector])
    }

    def apply()(implicit project: Project): Iterator[SyntheticMembersInjector] =
      EP_NAME.getExtensionList.iterator().asScala.filter(i => overrides.get(i.getClass)) ++
        DYN_EP.getExtensions.iterator.filter(i => overrides.get(i.getClass))
  }

  private val promoting             = new Implementing("promotedParameters")
  private val hiding                = new Implementing("hiddenMembers")
  private val rewritingTypes        = new Implementing("rewriteType")
  private val rewritingModifiers    = new Implementing("rewriteModifiers")
  private val rewritingConstructors = new Implementing("rewriteConstructorParameters")

  private val LOG: Logger = Logger.getInstance(getClass)

  /**
    * Called when an injector asks for the type of `element` while the members, parents or companion of a class are
    * being collected. That is where cycles start: the type may depend on the members being collected.
    * Unset in production; a test sets it to find such injectors.
    */
  @volatile var onTypeRequestedWhileCollecting: (SyntheticMembersInjector, PsiElement) => Unit = _

  private val collectingFor = new ThreadLocal[SyntheticMembersInjector]

  private def collecting[T](injector: SyntheticMembersInjector)(body: => T): T = {
    val outer = collectingFor.get
    collectingFor.set(injector)
    try body
    finally collectingFor.set(outer)
  }

  /**
   * Called when a question to an injector about `element` leads back to the same question while it is being answered.
   * The inner question gets the answer of an injector that does nothing. Intended for tests of injectors.
   */
  @volatile var onReentered: (SyntheticMembersInjector, String, PsiElement) => Unit = _

  private val beingAsked = ThreadLocal.withInitial[Set[(SyntheticMembersInjector, String, PsiElement)]](() => Set.empty)

  /**
   * Asks `injector` one question about `element`, answering `default` if answering it asks the same question again.
   * What the plugin computed between the two questions used that default and may have been cached.
   */
  private def asking[T](injector: SyntheticMembersInjector, question: String, element: PsiElement, default: T)(body: => T): T = {
    val key = (injector, question, element)
    val outer = beingAsked.get
    if (outer.contains(key)) {
      val listener = onReentered
      if (listener != null) listener(injector, question, element)
      default
    } else {
      beingAsked.set(outer + key)
      try collecting(injector)(body)
      finally beingAsked.set(outer)
    }
  }

  def typeRequested(element: PsiElement): Unit = {
    val listener = onTypeRequestedWhileCollecting
    if (listener != null) {
      val injector = collectingFor.get
      if (injector != null) listener(injector, element)
    }
  }


  def inject(source: ScTypeDefinition): Seq[ScFunction] = {
    if (!source.isValid) return Seq.empty

    implicit val ctx: Project = source.getProject
    val builder = ArraySeq.newBuilder[ScFunction]

    for {
      injector <- implementations
      template <- collecting(injector)(injector.injectFunctions(source))
    } try {
      val context = source match {
        case o: ScObject if o.isSyntheticObject => ScalaPsiUtil.getCompanionModule(o).getOrElse(source)
        case _ => source
      }
      val function = ScalaPsiElementFactory.createMethodWithContext(template, context, source)
      if (function == null)
        throw new RuntimeException(s"Failed to parse method for class $source: '$template'")
      function.syntheticNavigationElement = context
      function.syntheticContainingClass = source
      function.putUserData(injectedByKey, injector)
      injector.sourceElement(source, function).foreach { element =>
        function.syntheticNavigationElement = element
        // named arguments of the injected method are then uses of the written parameters of the same names
        element match {
          case owner: ScParameterOwner => function.originalParametersOwner = owner
          case parameter: ScParameter  => parameter.owner match {
            case owner: ScParameterOwner => function.originalParametersOwner = owner
            case _                       =>
          }
          case _ =>
        }
      }
      builder += function
    } catch {
      case c: ControlFlowException => throw c
      case e: Throwable =>
        logError(s"Error during parsing template from injector: ${injector.getClass.getName}", e)
    }
    builder.result()
  }

  def injectInners(source: ScTypeDefinition): Seq[ScTypeDefinition] = {
    if (!source.isValid) return Seq.empty

    val builder = ArraySeq.newBuilder[ScTypeDefinition]
    implicit val ctx: Project = source.getProject
    for {
      injector <- implementations
      template <- collecting(injector)(injector.injectInners(source))
    } try {
      val contextClass = source match {
        case o: ScObject if o.isSyntheticObject => ScalaPsiUtil.getCompanionModule(o).getOrElse(source)
        case _ => source
      }
      val context = templateBodyOrSynthetic(contextClass)
      val td = ScalaPsiElementFactory.createTypeDefinitionWithContext(template, context, source)
      td.syntheticContainingClass = source
      updateSynthetic(td, context)
      td.putUserData(injectedByKey, injector)
      builder += td
    } catch {
      case c: ControlFlowException => throw c
      case e: Throwable =>
        logError(s"Error during parsing template from injector: ${injector.getClass.getName}", e)
    }
    builder.result()
  }

  def promotesParameter(parameter: ScClassParameter): Boolean = parameter.containingClass match {
    case c: ScClass => promotedParameterNames(c).contains(parameter.name)
    case _          => false
  }

  private def promotedParameterNames(source: ScClass): Set[String] =
    cachedInUserData("promotedParameterNames", source, ModTracker.libraryAware(source)) {
      implicit val ctx: Project = source.getProject
      promoting().flatMap(i => asking(i, "promotedParameters", source, Set.empty[String])(i.promotedParameters(source))).toSet
    }

  def withoutHiddenMembers(source: ScTemplateDefinition, members: Seq[ScMember]): Seq[ScMember] = source match {
    case td: ScTypeDefinition =>
      val hidden = hiddenMemberNames(td)
      if (hidden.isEmpty) members
      else members.filterNot(declaredNames(_).exists(hidden))
    case _ => members
  }

  private def hiddenMemberNames(source: ScTypeDefinition): Set[String] =
    cachedInUserData("hiddenMemberNames", source, ModTracker.libraryAware(source)) {
      implicit val ctx: Project = source.getProject
      hiding().flatMap(i => asking(i, "hiddenMembers", source, Set.empty[String])(i.hiddenMembers(source))).toSet
    }

  private def declaredNames(member: ScMember): Seq[String] = member match {
    case v: ScValueOrVariable => v.declaredNames
    case n: ScNamedElement    => Seq(n.name)
    case _                    => Seq.empty
  }

  def rewrittenType(typeElement: ScTypeElement): Option[ScTypeElement] = {
    implicit val ctx: Project = typeElement.getProject
    rewritingTypes()
      .flatMap(i => asking(i, "rewriteType", typeElement, Option.empty[String])(i.rewriteType(typeElement)))
      .nextOption()
      .map(ScalaPsiElementFactory.createTypeElementFromText(_, typeElement.getContext, typeElement))
  }

  def rewrittenModifiers(owner: ScModifierListOwner, written: ScModifierList): Option[ScModifierList] = {
    implicit val ctx: Project = owner.getProject
    rewritingModifiers()
      .flatMap(i => asking(i, "rewriteModifiers", owner, Option.empty[String])(i.rewriteModifiers(owner, written)))
      .nextOption()
      .map(ScalaPsiElementFactory.createModifierListWithContext(_, owner))
  }

  def rewrittenConstructorParameters(source: ScClass, context: PsiElement): Option[ScParameters] = {
    implicit val ctx: Project = source.getProject
    rewritingConstructors()
      .flatMap(i => asking(i, "rewriteConstructorParameters", source, Option.empty[String])(i.rewriteConstructorParameters(source)))
      .nextOption()
      .map { text =>
        val rewritten = ScalaPsiElementFactory.createClassParamClausesWithContext(text, context)
        val written = source.constructor.toSeq.flatMap(_.parameterList.params)
        // a named argument for a rewritten parameter is a use of the written parameter of the same name
        rewritten.params.foreach(p => written.find(_.name == p.name).foreach(p.putUserData(writtenParameterKey, _)))
        rewritten
      }
  }

  private val injectedByKey = Key.create[SyntheticMembersInjector]("SyntheticMembersInjector.injectedBy")

  /** The injector whose text `member` was created from. */
  def injectedBy(member: ScMember): Option[SyntheticMembersInjector] = Option(member.getUserData(injectedByKey))

  private val writtenParameterKey = Key.create[ScParameter]("SyntheticMembersInjector.writtenParameter")

  /** The written parameter that a parameter of a rewritten constructor stands for. */
  def writtenParameter(parameter: ScParameter): Option[ScParameter] = Option(parameter.getUserData(writtenParameterKey))

  def needsCompanion(source: ScTypeDefinition): Boolean = {
    if (!source.isValid && DumbService.getInstance(source.getProject).isDumb) return false

    implicit val ctx: Project = source.getProject
    implementations.exists(i => collecting(i)(i.needsCompanionObject(source)))
  }

  def injectSupers(source: ScTypeDefinition): Seq[ScTypeElement] = {
    if (!source.isValid) return Seq.empty

    val builder = Seq.newBuilder[ScTypeElement]
    implicit val ctx: Project = source.getProject
    for {
      injector <- implementations
      supers <- collecting(injector)(injector.injectSupers(source))
    } try {
      val context = source match {
        case o: ScObject if o.isSyntheticObject => ScalaPsiUtil.getCompanionModule(o).getOrElse(source)
        case _ => source
      }
      builder += ScalaPsiElementFactory.createTypeElementFromText(supers, context, source)
    } catch {
      case c: ControlFlowException => throw c
      case e: Throwable =>
        logError(s"Error during parsing type element from injector: ${injector.getClass.getName}", e)
    }
    builder.result()
  }

  def injectMembers(source: ScTypeDefinition): Seq[ScMember] = {
    if (!source.isValid) return Seq.empty

    val builder = ArraySeq.newBuilder[ScMember]
    implicit val ctx: Project = source.getProject
    for {
      injector <- implementations
      template <- collecting(injector)(injector.injectMembers(source))
    } try {
      val context = source match {
        //        case o: ScObject if o.isSyntheticObject => ScalaPsiUtil.getCompanionModule(o).getOrElse(source)
        case _ => source
      }
      val member = ScalaPsiElementFactory.createDefinitionWithContext(template, context, source)
      member.context = context
      member.syntheticNavigationElement = context
      member.syntheticContainingClass = context

      updateSynthetic(member, context)
      member.putUserData(injectedByKey, injector)
      injector.sourceElement(source, member).foreach(member.syntheticNavigationElement = _)
      if (!member.hasModifierProperty("override")) builder += member
    } catch {
      case c: ControlFlowException => throw c
      case e: Throwable =>
        logError(s"Error during parsing template from injector: ${injector.getClass.getName}", e)
    }
    builder.result()
  }

  private def logError(message: String, t: Throwable): Unit = {
    t match {
      case e@(_: ControlFlowException | _: ControlThrowable) => throw e
      case _ => LOG.error(message, t)
    }
  }

  private def updateSynthetic(element: ScMember, context: PsiElement): Unit = element match {
    case td: ScTypeDefinition =>
      td.syntheticNavigationElement = context
      td.membersWithSynthetic.foreach(updateSynthetic(_, context))
    case fun: ScFunction => fun.syntheticNavigationElement = context
    case _ => //todo: ?
  }

  private def templateBodyOrSynthetic(td: ScTypeDefinition): ScTemplateBody = {
    val extendsBlock = td.extendsBlock

    extendsBlock.templateBody.getOrElse {
      cachedInUserData("templateBodyOrSynthetic", td, ModTracker.libraryAware(td)) {
        val body = ScalaPsiElementFactory.createTemplateBody(isGiven = false, features = extendsBlock)(td.getProject)
        body.context = extendsBlock
        body.child = extendsBlock.getLastChild
        body
      }
    }
  }
}
