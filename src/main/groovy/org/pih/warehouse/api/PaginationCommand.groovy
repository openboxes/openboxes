package org.pih.warehouse.api

import grails.validation.Validateable
import org.pih.warehouse.core.PaginationParams

/**
 * @deprecated Replaced with {@link org.pih.warehouse.core.pagination.Paginates}
 */
@Deprecated
class PaginationCommand extends PaginationParams implements Validateable {

    private static final int ABSOLUTE_MAX = 100
    private static final int DEFAULT_MAX = 10

    @Override
    Integer getMax() {
        if (!isPaginationEnabled()) {
            return Integer.MAX_VALUE
        }
        return Math.min(super.max ?: DEFAULT_MAX, ABSOLUTE_MAX)
    }

    // For API safety, we default to always requiring pagination.
    // A child implementation can override this method if it wants to support disabling pagination.
    boolean isPaginationEnabled() {
        return true
    }

    @Override
    Integer getOffset() {
        return Math.max(super.offset ?: 0, 0)
    }

    Map<String, Integer> getPaginationParams() {
        return [
            max: getMax(),
            offset: getOffset(),
        ]
    }
}
