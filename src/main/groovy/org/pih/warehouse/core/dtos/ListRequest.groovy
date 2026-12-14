package org.pih.warehouse.core.dtos

import org.pih.warehouse.core.pagination.Paginates
import org.pih.warehouse.core.validation.ObjectValidatable

/**
 * Base class for request DTOs that will be used to query for a list of objects.
 *
 * @param <E> The domain entity getting paginated
 * @param <R> The response DTO representation of the Entity being paginated
 */
trait ListRequest<E, R> implements Paginates<R>, Sorts, ObjectValidatable {

}
