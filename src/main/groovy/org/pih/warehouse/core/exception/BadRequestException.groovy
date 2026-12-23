package org.pih.warehouse.core.exception

import org.springframework.validation.Errors
import org.springframework.validation.ObjectError

/**
 * The request is invalid due to a malformed request or other client error.
 */
class BadRequestException extends ApplicationException {

    /**
     * The validation errors that occurred on the request object.
     */
    List<ObjectError> errors

    BadRequestException(Errors errors) {
        this(errors.allErrors)
    }

    BadRequestException(List<ObjectError> errors) {
        super("Invalid request.")

        this.errors = errors
    }
}
