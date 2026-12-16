package org.pih.warehouse.core.exception

/**
 * The requested resource does not exist.
 *
 * Meant to be used when fetching identifiable objects, typically from the database.
 */
class NotFoundException extends ApplicationException {
    /**
     * The identifier of the resource that was not found.
     */
    String resourceId

    /**
     * The class type of the resource that was not found.
     */
    Class resourceClass

    NotFoundException(String resourceId, Class resourceClass) {
        super("No resource with the given identifier [${resourceId}] exists for object [${resourceClass?.toString()}]")

        this.resourceId = resourceId
        this.resourceClass = resourceClass
    }
}
