package org.pih.warehouse.api

import org.springframework.http.HttpStatus
import org.springframework.validation.ObjectError

import org.pih.warehouse.core.exception.ExceptionThrower

/**
 * Convenience endpoints for testing exception throwing.
 */
class ExceptionThrowerApiController extends BaseApiController {

    /**
     * Throws an exception matching the given HTTP code.
     * For testing purposes only.
     */
    def throwException(Integer httpCode) {
        switch (httpCode) {
            // 400
            case HttpStatus.BAD_REQUEST.value():
                ExceptionThrower.badRequest([new ObjectError("request", [] as String[], null, "Default message")])
                break

            // 401
            case HttpStatus.UNAUTHORIZED.value():
                ExceptionThrower.notAuthenticated()
                break

            // 403
            case HttpStatus.FORBIDDEN.value():
                ExceptionThrower.forbidden()
                break

            // 404
            case HttpStatus.NOT_FOUND.value():
                ExceptionThrower.notFound("FAKE-ID", Object)
                break

            // 500
            case HttpStatus.INTERNAL_SERVER_ERROR.value():
                throw new RuntimeException("This is a fake internal server error for testing purposes")

            // 204
            default:
                renderNoContentResponse()
        }
    }
}
