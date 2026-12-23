package org.pih.warehouse.core.pagination

import org.grails.testing.GrailsUnitTest
import org.springframework.validation.beanvalidation.LocalValidatorFactoryBean
import spock.lang.Specification
import spock.lang.Unroll

import org.pih.warehouse.core.dtos.ListRequest

@Unroll
class PaginatesValidatorSpec extends Specification implements GrailsUnitTest {

    void setupSpec() {
        defineBeans {
            // Validatable performs javax validation through this bean.
            defaultValidator(LocalValidatorFactoryBean)

            // Fetched by Validatable via @ValidatedBy on Paginates.
            paginatesValidator(TestPaginatesValidator)
        }
    }

    void 'validate should give errors #expectedErrors when max: #max, offset: #offset, required: #required, format: #format'() {
        given:
        TestPaginatesValidator.format = format
        TestListRequest request = new TestListRequest(max: max, offset: offset, required: required)

        when:
        request.validate()

        then:
        assert request.errors.allErrors*.code == expectedErrors

        cleanup:
        TestPaginatesValidator.format = null

        where:
        max  | offset | required | format || expectedErrors
        10   | 0      | true     | null   || []
        100  | 20     | true     | 'json' || []
        null | null   | false    | null   || []
        null | null   | false    | 'csv'  || []
        10   | 0      | false    | 'xls'  || []
        null | null   | true     | null   || ["paginates.maxAndOffset.required"]
        10   | null   | true     | null   || ["paginates.maxAndOffset.required"]
        null | 0      | true     | null   || ["paginates.maxAndOffset.required"]
        10   | null   | false    | null   || ["paginates.maxAndOffset.together"]
        null | 0      | false    | null   || ["paginates.maxAndOffset.together"]
        0    | 0      | true     | null   || ["paginates.max.invalid"]
        -1   | 0      | true     | null   || ["paginates.max.invalid"]
        101  | 0      | true     | null   || ["paginates.max.invalid"]
        10   | -1     | true     | null   || ["paginates.offset.invalid"]
        0    | -1     | true     | 'csv'  || ["paginates.max.invalid", "paginates.offset.invalid"]
    }

    void 'validate should use the max page size override of the implementing class'() {
        given:
        SmallPageListRequest request = new SmallPageListRequest(max: 26, offset: 0)

        when:
        request.validate()

        then:
        assert request.errors.allErrors*.code == ["paginates.max.invalid"]
        assert request.errors.allErrors[0].arguments.toList() == [25, 26]
    }

    /**
     * Lets us set the requested format without needing a web request.
     */
    static class TestPaginatesValidator extends PaginatesValidator {
        static String format

        @Override
        protected String requestedFormat() {
            return format
        }
    }

    static class TestListRequest implements ListRequest<Object, Object> {
        boolean required

        @Override
        boolean isPaginationRequired() {
            return required
        }
    }

    static class SmallPageListRequest implements ListRequest<Object, Object> {
        @Override
        Integer maxPageSizeOverride() {
            return 25
        }
    }
}
