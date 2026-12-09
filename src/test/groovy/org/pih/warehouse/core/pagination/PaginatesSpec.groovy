package org.pih.warehouse.core.pagination

import spock.lang.Specification
import spock.lang.Unroll

@Unroll
class PaginatesSpec extends Specification {

    void 'paginationParams should be #expectedParams when max: #max, offset: #offset, required: #required'() {
        given:
        TestRequest request = new TestRequest(max: max, offset: offset, required: required)

        expect:
        assert request.paginated == expectedPaginated
        assert request.paginationParams == expectedParams

        where:
        max  | offset | required || expectedPaginated | expectedParams
        10   | 0      | true     || true              | [max: 10, offset: 0]
        10   | 20     | false    || true              | [max: 10, offset: 20]
        null | null   | false    || false             | [:]
    }

    void 'isPaginationRequired should default to true'() {
        expect:
        assert new UnconfiguredRequest().paginationRequired
    }

    private static class TestRequest implements Paginates {
        boolean required

        @Override
        boolean isPaginationRequired() {
            return required
        }
    }

    private static class UnconfiguredRequest implements Paginates {
    }
}
