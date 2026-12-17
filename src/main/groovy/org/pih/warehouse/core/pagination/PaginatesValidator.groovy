package org.pih.warehouse.core.pagination

import grails.validation.Validateable
import org.grails.web.servlet.mvc.GrailsWebRequest
import org.springframework.beans.factory.annotation.Value
import org.springframework.stereotype.Component
import org.springframework.validation.Errors
import org.springframework.validation.ObjectError

import org.pih.warehouse.core.validation.ObjectValidationResult
import org.pih.warehouse.core.validation.Validator

/**
 * Validates the pagination params of any {@link Paginates} request. Attached to Paginates via @ValidatedBy, so it
 * runs alongside the request's own validator (if it has one).
 */
@Component
class PaginatesValidator extends Validator<Paginates> {

    @Value('${openboxes.api.pagination.maxPageSize}')
    int defaultMaxPageSize = 100

    @Override
    Errors getErrors(Paginates toValidate) {
        // Paginates is not ObjectValidatable (because it is a trait), but we assume that all
        // implementations of Paginates are Validateable (ideally by being ObjectValidatable).
        return (toValidate as Validateable)?.errors
    }

    @Override
    protected ObjectValidationResult doValidate(Paginates request) {
        return new ObjectValidationResult(
                validateMaxAndOffsetGiven(request),
                validateMax(request),
                validateOffset(request),
        )
    }

    /**
     * Max and offset must be given together (or not at all). If pagination is required, they must be given.
     *
     * We opt to error instead of defaulting to some page size or offset because we don't want the client to
     * mistakenly think it is getting the full result set when in reality it is only getting a single page.
     */
    private ObjectError validateMaxAndOffsetGiven(Paginates request) {
        boolean hasMax = request.max() != null
        boolean hasOffset = request.offset() != null

        if (hasMax && hasOffset) {
            return null
        }
        if (request.paginationRequired) {
            return rejectObject("paginates.maxAndOffset.required")
        }
        return hasMax || hasOffset ? rejectObject("paginates.maxAndOffset.together") : null
    }

    private ObjectError validateMax(Paginates request) {
        Integer max = request.max()
        if (max == null) {
            return null
        }

        // Hibernate treats a max of 0 as "no limit", which would bypass our max page size.
        Integer maxPageSize = request.maxPageSizeOverride() ?: defaultMaxPageSize
        return max < 1 || max > maxPageSize ? rejectObject("paginates.max.invalid", [maxPageSize, max]) : null
    }

    private ObjectError validateOffset(Paginates request) {
        Integer offset = request.offset()
        return offset != null && offset < 0 ? rejectObject("paginates.offset.invalid", [offset]) : null
    }

    /**
     * @return The format of the current request, given either via the URI extension (ex: "/api/products.csv") or the
     *         "format" query param (ex: "/api/products?format=csv"). Null if there is no format or no current request.
     */
    protected String requestedFormat() {
        Object format = GrailsWebRequest.lookup()?.params?.format

        // A repeated param (ex: "?format=csv&format=json") is a String[]. That's ambiguous, so we ignore it.
        return format instanceof String ? format : null
    }
}
