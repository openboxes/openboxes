package org.pih.warehouse.core.pagination

import org.springframework.core.GenericTypeResolver

import org.pih.warehouse.core.serialization.TabularSerializable
import org.pih.warehouse.core.validation.ValidatedBy

/**
 * Holds the context for paginating a collection of objects.
 *
 * Binds the "max" and "offset" query params (ex: "?max=10&offset=20"). Both or neither must be given, and if
 * pagination is required, both must be given. There are no defaults. See {@link PaginatesValidator}.
 *
 * @param <ResponseDto> The response DTO representation of the Entity being paginated
 */
@ValidatedBy(PaginatesValidator)
trait Paginates<ResponseDto> {

    private Integer max
    private Integer offset

    /**
     * The maximum number of records to display in the page.
     *
     * If you're trying to build pagination params for a DB query, use {@link #getPaginationParams} instead.
     *
     * Deliberately NOT named getMax() to avoid the non-nullable constraint that Grails applies to all public getters
     * on command objects. Grails has a bug where a constraints block defined in an implementing class completely
     * overwrites ones defined in their traits (as opposed to merging the constraints blocks like it does normally).
     */
    Integer max() {
        return max
    }

    /**
     * The zero-indexed offset to start fetching records at.
     *
     * If you're trying to build pagination params for a DB query, use {@link #getPaginationParams} instead.
     *
     * Deliberately NOT named getOffset(). See {@link #max()} as to why.
     */
    Integer offset() {
        return offset
    }

    void setMax(Integer max) {
        this.max = max
    }

    void setOffset(Integer offset) {
        this.offset = offset
    }

    /**
     * @return true if the results should be limited to a page,
     *         false if all results should be returned together, unpaginated.
     */
    boolean isPaginated() {
        // The validator already ensures that a max is specified if pagination is required,
        // so if it is undefined here we can safely assume that pagination is not required.
        return max != null
    }

    /**
     * Constructs a map of pagination params for use by Hibernate queries.
     * Empty if not paginated, so that the query returns all results.
     *
     * Ex: Product.createCriteria().list(command.paginationParams) { ... }
     */
    Map<String, Integer> getPaginationParams() {
        return paginated ? [max: max, offset: offset] : [:]
    }

    /**
     * Returns true if this endpoint requires pagination. Used during command object validation.
     *
     * For API safety, we default to always requiring pagination unless the object is configured
     * to support bulk data exports (csv/xls). Exports are not paginated, so if we allow exporting,
     * we might as well also allow non-paginated requests in other formats (json).
     *
     * Child implementations can override this method to define their own pagination requirements.
     */
    boolean isPaginationRequired() {
        Class<ResponseDto> responseDtoClass = getPaginatedType()
        return responseDtoClass == null || !TabularSerializable.isAssignableFrom(responseDtoClass)
    }

    /**
     * An overridable hook for child implementations that want to set a different max page size
     * than the default configured one.
     */
    Integer maxPageSizeOverride() {
        return null
    }

    private Class<ResponseDto> getPaginatedType() {
        return (Class<ResponseDto>) GenericTypeResolver.resolveTypeArgument(getClass(), Paginates)
    }
}
