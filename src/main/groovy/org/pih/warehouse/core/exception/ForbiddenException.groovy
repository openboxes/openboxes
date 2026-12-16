package org.pih.warehouse.core.exception

/**
 * The client does not have access rights to the requested resource.
 */
class ForbiddenException extends ApplicationException {
    ForbiddenException() {
        super("You do not have access to this resource.")
    }
}
