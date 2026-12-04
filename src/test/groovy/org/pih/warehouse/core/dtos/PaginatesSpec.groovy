package org.pih.warehouse.core.dtos

import spock.lang.Specification
import spock.lang.Unroll

@Unroll
class PaginatesSpec extends Specification {

    // Static so that the test request classes below can use it. Unit tests have no app context, meaning the paginator
    // uses its default page size settings and there is no web request, so no requested format.
    static Paginator paginator = new Paginator()

    void 'should apply defaults when nothing is requested'() {
        given:
        TestRequest request = new TestRequest()

        expect:
        assert request.paginated
        assert request.max == 10
        assert request.offset == 0
        assert request.paginationParams == [max: 10, offset: 0]
    }

    void 'should handle a max larger than the allowed maximum'() {
        given:
        TestRequest request = new TestRequest(max: 1000, offset: 20)

        expect: 'The max is capped at the app defined maximum (100), even when a larger value is specified'
        assert request.paginated
        assert request.max == 100
        assert request.offset == 20
        assert request.paginationParams == [max: 100, offset: 20]
    }

    void 'paginationParams should be #expectedParams when #scenario'() {
        expect:
        assert request.paginated == expectedPaginated
        assert request.paginationParams == expectedParams

        where:
        scenario                                  | request                                     || expectedPaginated | expectedParams
        'pagination is not required'              | new NoPaginationRequest()                   || false             | [:]
        'not required but given an offset'        | new NoPaginationRequest(offset: 20)         || true              | [max: 10, offset: 20]
        'not required but given an offset of 0'   | new NoPaginationRequest(offset: 0)          || true              | [max: 10, offset: 0]
        'not required but given a max'            | new NoPaginationRequest(max: 1000)          || true              | [max: 1000, offset: 0]
        'not required but given a max and offset' | new NoPaginationRequest(max: 5, offset: 20) || true              | [max: 5, offset: 20]
    }

    void 'should use the overrides of the implementing class'() {
        given:
        SmallPageRequest request = new SmallPageRequest(max: 50)

        expect: 'The max is capped at the command object defined maximum (25), even when a larger value is specified'
        assert request.max == 25
    }

    void 'setMax should error when given #max'() {
        when:
        new TestRequest().max = max

        then:
        thrown(IllegalArgumentException)

        where:
        max << [0, -1]
    }

    void 'setOffset should error when given a negative value'() {
        when:
        new TestRequest().offset = -1

        then:
        thrown(IllegalArgumentException)
    }

    private static class TestRequest implements Paginates {
        @Override
        Paginator paginator() {
            return paginator
        }
    }

    private static class NoPaginationRequest extends TestRequest {
        @Override
        boolean isPaginationRequired() {
            return false
        }
    }

    private static class SmallPageRequest extends TestRequest {
        @Override
        Integer maxPageSizeOverride() {
            return 25
        }
    }
}
