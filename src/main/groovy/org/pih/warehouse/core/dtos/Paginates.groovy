package org.pih.warehouse.core.dtos

import org.pih.warehouse.core.AppUtil

/**
 * Holds the context for paginating a collection of objects.
 *
 * Binds the "max" and "offset" query params (ex: "?max=10&offset=20").
 * The given values may be overridden. See {@link Paginator}.
 */
trait Paginates {

    // The exact "max" and "offset" values specified in the request. The getters below may override these values.
    private Integer requestedMax
    private Integer requestedOffset

    /**
     * Binds the "max" query param.
     */
    void setMax(Integer max) {
        // Hibernate treats a max of 0 as "no limit", which would bypass our max page size.
        if (max != null && max < 1) {
            throw new IllegalArgumentException("max must be at least 1")
        }
        requestedMax = max
    }

    /**
     * Binds the "offset" query param.
     */
    void setOffset(Integer offset) {
        if (offset != null && offset < 0) {
            throw new IllegalArgumentException("offset must not be negative")
        }
        requestedOffset = offset
    }

    /**
     * @return true if the results should be limited to a page,
     *         false if all results should be returned together, unpaginated.
     */
    boolean isPaginated() {
        return paginator().isPaginated(requestedMax, requestedOffset, isPaginationRequired())
    }

    /**
     * @return The maximum number of records to return.
     */
    Integer getMax() {
        return paginator().resolveMax(requestedMax, requestedOffset, isPaginationRequired(), maxPageSizeOverride())
    }

    /**
     * @return The number of records to skip.
     */
    Integer getOffset() {
        return paginator().resolveOffset(requestedMax, requestedOffset, isPaginationRequired())
    }

    /**
     * Constructs a map of pagination params for use by Hibernate queries.
     *
     * Ex: Product.createCriteria().list(command.paginationParams) { ... }
     *
     * Empty if not paginated, so that the query returns all results.
     */
    Map<String, Integer> getPaginationParams() {
        if (!isPaginated()) {
            return [:]
        }
        return [max: max, offset: offset]
    }

    /**
     * For API safety, we default to always requiring pagination. However, child implementations
     * can override this method to bypass this logic and make pagination optional.
     */
    boolean isPaginationRequired() {
        return true
    }

    /**
     * An overridable hook for child implementations that want to set a different max page size
     * than the default configured one.
     */
    Integer maxPageSizeOverride() {
        return null
    }

    Paginator paginator() {
        return AppUtil.getBean(Paginator)
    }
}
