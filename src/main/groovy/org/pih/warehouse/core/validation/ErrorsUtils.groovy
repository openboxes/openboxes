package org.pih.warehouse.core.validation

import org.springframework.validation.Errors
import org.springframework.validation.ObjectError

class ErrorsUtils {

    /**
     * Rejects the target with every error of the source, keeping their message codes and arguments,
     * so they get rendered with their localized messages.
     */
    static void rejectWithErrorsOf(Errors target, Errors source) {
        source.allErrors.each { ObjectError error ->
            target.addError(new ObjectError(target.objectName, error.codes, error.arguments, error.defaultMessage))
        }
    }
}
