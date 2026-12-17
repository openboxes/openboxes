package org.pih.warehouse.core.exception

/**
 * The client must log in before proceeding.
 */
class NotAuthenticatedException extends ApplicationException {
    NotAuthenticatedException() {
        super("This resource requires a logged in client.")
    }
}
