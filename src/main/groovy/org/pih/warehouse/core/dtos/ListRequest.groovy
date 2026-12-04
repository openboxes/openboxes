package org.pih.warehouse.core.dtos

import org.pih.warehouse.core.validation.ObjectValidatable

/**
 * Base class for request DTOs that will be used to query for a list of objects.
 *
 * TODO: Add a "Filters" and "Sorts" like we have for "Paginates"
 */
trait ListRequest implements Paginates, ObjectValidatable {

}
