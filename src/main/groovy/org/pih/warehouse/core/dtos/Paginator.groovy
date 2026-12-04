package org.pih.warehouse.core.dtos

import org.grails.web.servlet.mvc.GrailsWebRequest
import org.springframework.beans.factory.annotation.Value
import org.springframework.stereotype.Component

/**
 * Resolves the pagination rules to apply to a request.
 * See {@link Paginates} for usages.
 */
@Component
class Paginator {

    private static final int NO_OFFSET = 0
    private static final int DEFAULT_OFFSET = NO_OFFSET

    /**
     * Requests for these formats are bulk data exports, and so should not be paginated.
     */
    private static final Set<String> EXPORT_FORMATS = ['csv', 'xls', 'xlsx'] as Set

    @Value('${openboxes.api.pagination.pageSize}')
    int defaultPageSize = 10

    @Value('${openboxes.api.pagination.maxPageSize}')
    int defaultMaxPageSize = 100

    /**
     * @param requestedMax The max that was requested, or null if none was given.
     * @param requestedOffset The offset that was requested, or null if none was given.
     * @param paginationRequired If false, the request is allowed to not paginate.
     * @return true if the results should be limited to a single page of results. Giving either a max or an offset
     *         (including an offset of 0) is treated as asking for a page. Exports are never paginated.
     */
    boolean isPaginated(Integer requestedMax, Integer requestedOffset, boolean paginationRequired) {
        if (isExportRequest()) {
            return false
        }
        return paginationRequired || requestedMax != null || requestedOffset != null
    }

    /**
     * @param requestedMax The max that was requested, or null if none was given.
     * @param requestedOffset The offset that was requested, or null if none was given.
     * @param paginationRequired If false, the request is allowed to not paginate.
     * @param maxOverride An optional max page size override to use in place of the configured one.
     * @return The max number of results to return. Integer.MAX_VALUE if not paginated.
     */
    Integer resolveMax(Integer requestedMax, Integer requestedOffset, boolean paginationRequired, Integer maxOverride) {
        if (!isPaginated(requestedMax, requestedOffset, paginationRequired)) {
            return Integer.MAX_VALUE
        }

        // The client is allowed to opt out of pagination, so if they did ask for a page, it's not capped.
        // If they only gave an offset, they still asked for a page, so use the default page size.
        if (!paginationRequired) {
            return requestedMax ?: defaultPageSize
        }

        int limit = maxOverride ?: defaultMaxPageSize
        return Math.min(requestedMax ?: defaultPageSize, limit)
    }

    /**
     * @param requestedMax The max that was requested, or null if none was given.
     * @param requestedOffset The offset that was requested, or null if none was given.
     * @param paginationRequired If false, the request is allowed to not paginate.
     * @return The number of results to skip. 0 if not paginated.
     */
    Integer resolveOffset(Integer requestedMax, Integer requestedOffset, boolean paginationRequired) {
        // When not paginated (ex: exports), we return everything, regardless of what was requested.
        if (!isPaginated(requestedMax, requestedOffset, paginationRequired)) {
            return NO_OFFSET
        }

        return Math.max(requestedOffset ?: DEFAULT_OFFSET, NO_OFFSET)
    }

    /**
     * @return true if the current request is for an export format (such as csv), which should not be paginated.
     */
    boolean isExportRequest() {
        String format = requestedFormat
        return format != null && EXPORT_FORMATS.contains(format.toLowerCase())
    }

    /**
     * @return The format of the current request, given either via the URI extension (ex: "/api/products.csv") or the
     *         "format" query param (ex: "/api/products?format=csv"). Null if there is no format or no current request.
     */
    String getRequestedFormat() {
        // lookup() returns null when outside of a web request, such as in a background job.
        Object format = GrailsWebRequest.lookup()?.params?.format

        // A repeated param (ex: "?format=csv&format=json") is a String[]. That's ambiguous, so we ignore it.
        return format instanceof String ? format : null
    }
}
