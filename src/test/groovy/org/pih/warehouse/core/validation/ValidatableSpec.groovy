package org.pih.warehouse.core.validation

import grails.validation.Validateable
import org.grails.testing.GrailsUnitTest
import org.springframework.validation.Errors
import org.springframework.validation.beanvalidation.LocalValidatorFactoryBean
import spock.lang.Specification
import spock.lang.Unroll

@Unroll
class ValidatableSpec extends Specification implements GrailsUnitTest {

    static final String OWN_ERROR = "own.invalid"
    static final String TRAIT_ERROR = "trait.invalid"

    void setupSpec() {
        defineBeans {
            // Validatable performs javax validation through this bean.
            defaultValidator(LocalValidatorFactoryBean)

            // Validators are fetched via AppUtil.getBean, which uses the uncapitalized simple class name.
            testOwnValidator(TestOwnValidator)
            testTraitValidator(TestTraitValidator)
            testPassingValidator(TestPassingValidator)
        }
    }

    void 'validate should run the validators of #description'() {
        when:
        boolean valid = toValidate.validate()

        then:
        assert !valid
        assert toValidate.errors.allErrors*.code == expectedErrors

        where:
        toValidate                      || expectedErrors           | description
        new TestOwnValidatorOnly()      || [OWN_ERROR]              | "the class's own V"
        new TestTraitOnly()             || [TRAIT_ERROR]            | "an annotated trait"
        new TestTransitiveTraitOnly()   || [TRAIT_ERROR]            | "a transitively implemented annotated trait"
        new TestTraitThenOwnValidator() || [TRAIT_ERROR, OWN_ERROR] | "both an annotated trait and V (trait first)"
        new TestOwnValidatorThenTrait() || [TRAIT_ERROR, OWN_ERROR] | "both an annotated trait and V (V first)"
        new TestSubclassOfTraitAndOwn() || [TRAIT_ERROR, OWN_ERROR] | "a parent class"
        new TestSameValidatorTwice()    || [OWN_ERROR]              | "a validator declared twice, only once"
    }

    void 'validate should be valid when all validators pass'() {
        expect:
        assert new TestPassingTraitAndOwnValidator().validate()
    }

    void 'validate should be valid when there are no validators'() {
        expect:
        assert new TestNoValidator().validate()
    }
}

// ============= Validators =============

class TestOwnValidator extends ObjectValidator<ObjectValidatable> {
    @Override
    protected ObjectValidationResult doValidate(ObjectValidatable toValidate) {
        return new ObjectValidationResult(rejectObject(ValidatableSpec.OWN_ERROR))
    }
}

class TestTraitValidator extends Validator<Object> {
    @Override
    protected ObjectValidationResult doValidate(Object toValidate) {
        return new ObjectValidationResult(rejectObject(ValidatableSpec.TRAIT_ERROR))
    }

    @Override
    Errors getErrors(Object toValidate) {
        return (toValidate as Validateable).errors
    }
}

class TestPassingValidator extends ObjectValidator<ObjectValidatable> {
    @Override
    protected ObjectValidationResult doValidate(ObjectValidatable toValidate) {
        return ObjectValidationResult.valid()
    }
}

// =============== Traits ===============

@ValidatedBy(TestTraitValidator)
trait TestAnnotatedTrait {
}

@ValidatedBy(TestTraitValidator)
trait TestAnnotatedValidatableTrait implements ObjectValidatable {
}

trait TestTransitiveTrait implements TestAnnotatedTrait {
}

@ValidatedBy(TestOwnValidator)
trait TestOwnAnnotatedTrait implements ObjectValidatable {
}

@ValidatedBy(TestPassingValidator)
trait TestPassingTrait implements ObjectValidatable {
}

// ========== Concrete classes ==========

// All of these implementations are valid approaches, and will result in successfully
// triggering all declared validation throughout their hierarchy.

/**
 * Tests when the class has no parent, it declares ObjectValidatable with its own validator.
 */
class TestOwnValidatorOnly implements ObjectValidatable<TestOwnValidator> {
}

/**
 * Tests when the child class does no validation. The parent is ValidatedBy and uses ValidatedBy.
 */
class TestTraitOnly implements TestAnnotatedValidatableTrait {
}

/**
 * Tests when only the child class declares the ObjectValidatable, the parent trait passes through to
 * the grandparent, and the grandparent uses ValidatedBy.
 */
class TestTransitiveTraitOnly implements TestTransitiveTrait, ObjectValidatable {
}

/**
 * Tests base class declaration ordering (both orderings should work). The parent before ObjectValidatable.
 */
class TestTraitThenOwnValidator implements TestAnnotatedValidatableTrait, ObjectValidatable<TestOwnValidator> {
}

/**
 * Tests base class declaration ordering (both orderings should work). The parent after ObjectValidatable.
 */
class TestOwnValidatorThenTrait implements ObjectValidatable<TestOwnValidator>, TestAnnotatedValidatableTrait {
}

/**
 * Tests that defining an unparameterized ObjectValidatable in the child still invokes the parameterized validator
 * that TestTraitThenOwnValidator declares.
 *
 * Grails' Validateable can't validate a plain subclass of a Validateable class (its static helpers aren't visible to
 * the subclass), so for this approach to work, subclasses must re-implement ObjectValidatable.
 */
class TestSubclassOfTraitAndOwn extends TestTraitThenOwnValidator implements ObjectValidatable {
}

/**
 * Tests that we allow both the child and the parent trait to be ObjectValidatable and both declare
 * the same (failing) validator
 */
class TestSameValidatorTwice implements TestOwnAnnotatedTrait, ObjectValidatable<TestOwnValidator> {
}

/**
 * Tests that we allow both the child and the parent trait to be ObjectValidatable and both declare
 * the same (passing) validator
 */
class TestPassingTraitAndOwnValidator implements TestPassingTrait, ObjectValidatable<TestPassingValidator> {
}

/**
 * Tests when no validator is used.
 */
class TestNoValidator implements ObjectValidatable {
}
