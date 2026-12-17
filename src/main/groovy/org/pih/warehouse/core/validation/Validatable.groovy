package org.pih.warehouse.core.validation

import grails.util.Holders
import grails.validation.ValidationException
import java.lang.reflect.Method
import java.lang.reflect.Modifier
import java.lang.reflect.Parameter
import javax.validation.ConstraintViolation
import javax.validation.Valid
import org.grails.web.servlet.mvc.GrailsWebRequest
import org.springframework.core.ResolvableType
import org.springframework.validation.Errors
import org.springframework.web.context.request.RequestContextHolder

import org.pih.warehouse.core.AppUtil

/**
 * Hooks our custom validation logic into the validation flow of a Grails framework-aware class (such as a domain
 * entity or request DTO).
 *
 * Validators that do not rely on framework behaviour (such as {@link PlainObjectValidator}) do not need their objects
 * to implement this trait.
 *
 * There are three supported validation methods:
 * 1) Via javax.validation.constraints.* annotations: for simple validations
 * 2) Via a custom *Validator component: for complex validations that depend on other components. Given either as
 *    the V of Validatable<V>, or attached to a trait/interface of the object via {@link ValidatedBy}.
 * 3) Via Grails' static "constraints" block: Uses Grails validation. Prefer the other options when possible.
 *
 * When X.validate() is called, constraints defined in any/all of the above approaches will be triggered. As such,
 * you can rely on more than one of the above validation solutions at the same time. Similarly, if multiple
 * *Validator components apply to the object, all of them will be triggered.
 *
 * @param <V> Optional. The {@link Validator} component containing additional validation to perform on this object.
 *            If not provided, will only validate via Grails constraints, Javax annotations, and the validators of
 *            any traits/interfaces annotated with {@link ValidatedBy}.
 */
@SuppressWarnings('GroovyUnusedDeclaration')  // V is only ever read reflectively (see genericValidatorClasses).
trait Validatable<V extends Validator> {

    /**
     * @return The Errors object. This will be populated with any validation errors that occur.
     */
    abstract Errors getErrors()

    /**
     * Enhances Grails validation by providing additional methods for validation.
     *
     * @param grailsValidationResult True if the object is considered valid according to the checks in Grails'
     *                               constraints block, false otherwise.
     * @param fieldsToValidate The subset of fields to validate. If null, will validate all fields.
     * @return True if the object is valid, false otherwise.
     */
    boolean performAdditionalValidation(boolean grailsValidationResult, List fieldsToValidate=null) {
        boolean javaxValid = performJavaxValidation(fieldsToValidate as Set<String>)

        /*
         * Each Validator adds all of its errors to an Errors object. For all Validatable implementations,
         * this Errors object will be the "errors" field of the Validatable. This means we don't need to parse
         * the ObjectValidationResult here because the errors will be already attached to the object.
         *
         * We run all validators, even if an earlier one fails. This way all errors are reported together.
         * We set errorOnFailure to false because we will throw our own exception later in this method.
         */
        boolean validatorsValid = true
        for (Validator validator in validators()) {
            if (!validator.validate(this, false).valid) {
                validatorsValid = false
            }
        }

        // The object is only considered valid if all of the validation steps return valid
        boolean validOverall = grailsValidationResult && javaxValid && validatorsValid

        // Automatically throw an exception for invalid objects that are annotated with @Valid within
        // a controller action. This is done to mirror Spring's behaviour.
        if (!validOverall && errorOnInvalid()) {
            // Spring would throw a org.springframework.web.bind.MethodArgumentNotValidException in this scenario
            // but it is much easier to throw a simple ValidationException here for now.
            throw new ValidationException("Validation failed for ${this.class.simpleName}", errors)
        }

        return validOverall
    }

    /**
     * Validates against any javax.validation.constraints.* annotations on the object.
     *
     * @return True if the object is valid, false otherwise
     */
    private boolean performJavaxValidation(Set<String> fieldsToValidate) {
        // Javax validations are quick, so the simplest thing to do is always perform them all, then
        // filter down to only the ones we need if we're only validating a subset of the fields.
        Set<ConstraintViolation> violations = javaxValidator().validate(this)
        if (fieldsToValidate != null) {
            violations = violations.findAll { it.propertyPath.toString() in fieldsToValidate }
        }

        // Add any validation failures to the base error object so that they will be detected by Grails.
        // Javax validations are always performed at the field level. There are no object level validations.
        for (violation in violations) {
            // Custom, localizable Javax message codes are expected to be wrapped in "{}", but our message localizer
            // doesn't work that way so we need to strip them out. Example: @NotNull(message="{default.notNull.label}")
            String messageTemplate = violation.messageTemplate
            String code = messageTemplate.startsWith("{") ? messageTemplate.replaceAll(/[{}]/, "") : null

            errors.rejectValue(
                    violation.propertyPath.toString(),  // Field name
                    code,                               // localization code
                    null,                               // We assume annotation-based error messages have no args
                    violation.message                   // Fallback default message for the annotation
            )
        }

        return violations.empty
    }

    private javax.validation.Validator javaxValidator() {
        // There are two javax Validator beans in a Spring application (we use number 2):
        // 1) mvcValidator: for use in Spring MVC data binding during web request processing
        // 2) defaultValidator: for use in Hibernate validation (JSR-303 Bean Validation using constraint annotations)
        return AppUtil.getBean(javax.validation.Validator, "defaultValidator")
    }

    /**
     * @return All the Validator components to run against this validatable object, in the order they should run:
     *         first those attached to traits/interfaces via {@link ValidatedBy}, then those given as the "V" of
     *         Validatable<V>. Each validator is only included once, even if it is declared in multiple places.
     */
    private List<Validator> validators() {
        Set<Class<? extends Validator>> validatorClasses = new LinkedHashSet<>()
        validatorClasses.addAll(validatedByClasses())
        validatorClasses.addAll(genericValidatorClasses(ResolvableType.forClass(getClass())))

        return validatorClasses.collect { AppUtil.getBean(it) } as List<Validator>
    }

    /**
     * @return The validators of any trait/interface in this object's hierarchy annotated with {@link ValidatedBy}.
     */
    private Set<Class<? extends Validator>> validatedByClasses() {
        Set<Class<? extends Validator>> validatorClasses = new LinkedHashSet<>()
        for (Class<?> anInterface in allInterfaces(getClass())) {
            ValidatedBy validatedBy = anInterface.getAnnotation(ValidatedBy)
            if (validatedBy) {
                validatorClasses.addAll(validatedBy.value())
            }
        }
        return validatorClasses
    }

    /**
     * @return Every interface (including traits) implemented by the given class, directly or transitively.
     */
    private static Set<Class<?>> allInterfaces(Class<?> clazz, Set<Class<?>> found=new LinkedHashSet<>()) {
        // ClassUtils.getAllInterfacesForClassAsSet only looks at immediate parents. We want to include
        // annotations declared through the full class hierarchy, so we collect the interfaces manually.
        for (Class<?> c = clazz; c != null; c = c.superclass) {
            for (Class<?> anInterface in c.interfaces) {
                if (found.add(anInterface)) {
                    allInterfaces(anInterface, found)
                }
            }
        }
        return found
    }

    /**
     * Collects the validator classes (given as the "V" of Validatable<V>) that are defined anywhere in the type
     * hierarchy of this object.
     *
     * We can't simply use GenericTypeResolver.resolveTypeArgument here because it stops at the first Validatable
     * that it finds. If a trait implements a raw Validatable (ex: "trait A implements ObjectValidatable") and the
     * class also implements a parameterized one (ex: "class X implements A, ObjectValidatable<XValidator>"),
     * depending on the order of the interfaces it could resolve the raw one and silently drop XValidator.
     *
     * If the validator generic is omitted (ie "X implements Validatable" instead of
     * "X implements Validatable<XValidator>"), we skip it because it means there is no custom validator to use.
     *
     * @param type The type in the hierarchy currently being checked.
     * @param found The concrete validator classes found so far.
     * @param visited The types already checked.
     * @return The concrete validator classes.
     */
    private static Set<Class<? extends Validator>> genericValidatorClasses(
            ResolvableType type,
            Set<Class<? extends Validator>> found=new LinkedHashSet<>(),
            Set<String> visited=new HashSet<>()) {

        if (type == ResolvableType.NONE || !visited.add(type.toString())) {
            return found
        }

        if (type.resolve() == Validatable) {
            Class<?> validatorClass = type.getGeneric(0).resolve()
            if (validatorClass && !Modifier.isAbstract(validatorClass.modifiers)) {
                found.add(validatorClass.asSubclass(Validator))
            }
        }

        for (ResolvableType anInterface in type.interfaces) {
            genericValidatorClasses(anInterface, found, visited)
        }
        genericValidatorClasses(type.superType, found, visited)
        return found
    }

    /**
     * @return true if we should throw an exception if the validatable object is invalid.
     */
    private boolean errorOnInvalid() {
        try {
            return isAnnotatedWithValid()
        } catch (Exception ignored) {
            return false
        }
    }

    /**
     * Returns true if the object being validated is a controller action parameter that is annotated with
     * javax.validation @Valid. The goal is to mirror the same annotation behaviour that Spring uses.
     *
     * For example: def someAction(@Valid XCommand requestBody) { ... }
     */
    private boolean isAnnotatedWithValid() {
        GrailsWebRequest webRequest = RequestContextHolder.currentRequestAttributes() as GrailsWebRequest
        Class controllerClass = Holders.grailsApplication.getArtefactByLogicalPropertyName(
                "Controller", webRequest.controllerName)?.clazz
        if (!controllerClass) {
            return false
        }

        // Grails compiles every action with parameters into two methods: the original one and a generated
        // no-arg wrapper. Class.getMethods() returns them in no particular order, so to reliably find the
        // annotated parameter we need to check all of the same-named overloads, not just the first match.
        List<Method> actionMethods = controllerClass.methods.findAll { it.name == webRequest.actionName }
        if (!actionMethods) {
            return false
        }

        return actionMethods.any { Method actionMethod ->
            actionMethod.parameters.any { Parameter param ->
                param.type.isAssignableFrom(this.class) && param.isAnnotationPresent(Valid)
            }
        }
    }
}
