package org.pih.warehouse.core.dtos

import org.pih.warehouse.core.pagination.Paginates
import org.pih.warehouse.core.validation.ObjectValidatable
import org.pih.warehouse.core.validation.ObjectValidator

/**
 * Base class for request DTOs that will be used to query for a list of objects.
 *
 * For use when the DTO has a {@link ObjectValidator}. If no validator is required, use {@link ListRequest} instead.
 *
 * @param <E> The domain entity getting paginated
 * @param <R> The response DTO representation of the Entity being paginated
 * @param <V> The validator associated with the request DTO
 *
 * TODO: Add a "Filters" and "Sorts" like we have for "Paginates"
 */
trait ListRequestWithValidator<E, R, V extends ObjectValidator> implements Paginates<R>, ObjectValidatable<V> {

}
