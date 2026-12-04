package org.pih.warehouse.core.dtos

import spock.lang.Specification
import spock.lang.Unroll

@Unroll
class PaginatorSpec extends Specification {

    TestPaginator paginator = new TestPaginator()

    void 'resolveMax should return #expected when max: #max, offset: #offset, required: #required, override: #override'() {
        expect:
        paginator.resolveMax(max, offset, required, override) == expected

        where:
        max  | offset | required | override || expected
        null | null   | true     | null     || 10                 // default page size
        5    | null   | true     | null     || 5                  // uses the given max
        1000 | null   | true     | null     || 100                // capped at the configured max
        1000 | null   | true     | 500      || 500                // capped at the override
        null | null   | true     | 5        || 5                  // the override applies to the default too
        null | null   | false    | null     || Integer.MAX_VALUE  // pagination not required: return everything
        1000 | null   | false    | null     || 1000               // pagination not required: no cap
        null | 20     | false    | null     || 10                 // an offset alone asks for a page
        null | 0      | false    | null     || 10                 // an offset of 0 alone asks for a page
    }

    void 'isPaginated should return #expected when max: #max, offset: #offset, required: #required'() {
        expect:
        paginator.isPaginated(max, offset, required) == expected

        where:
        max  | offset | required || expected
        null | null   | true     || true
        5    | null   | true     || true
        null | null   | false    || false
        5    | null   | false    || true
        null | 20     | false    || true
        null | 0      | false    || true
    }

    void 'resolveOffset should return #expected when max: #max, offset: #offset, required: #required'() {
        expect:
        paginator.resolveOffset(max, offset, required) == expected

        where:
        max  | offset | required || expected
        null | null   | true     || 0
        null | 0      | true     || 0
        null | 20     | true     || 20
        null | 20     | false    || 20  // the offset makes it paginated
        null | null   | false    || 0   // not paginated
    }

    void 'should not paginate when the requested format is #format'() {
        given:
        paginator.format = format

        expect:
        paginator.exportRequest
        !paginator.isPaginated(5, 20, true)
        paginator.resolveMax(5, 20, true, null) == Integer.MAX_VALUE
        paginator.resolveOffset(5, 20, true) == 0

        where:
        format << ['csv', 'xls', 'xlsx', 'CSV']
    }

    void 'should paginate when the requested format is #format'() {
        given:
        paginator.format = format

        expect:
        !paginator.exportRequest
        paginator.isPaginated(5, 20, true)
        paginator.resolveMax(5, 20, true, null) == 5
        paginator.resolveOffset(5, 20, true) == 20

        where:
        format << [null, 'json', 'pdf']
    }

    void 'getRequestedFormat should return null when outside of a web request'() {
        expect:
        new Paginator().requestedFormat == null
    }

    /**
     * Lets us set the requested format without needing a web request.
     */
    private static class TestPaginator extends Paginator {
        String format

        @Override
        String getRequestedFormat() {
            return format
        }
    }
}
