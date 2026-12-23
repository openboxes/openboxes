package org.pih.warehouse.core.exception

import org.springframework.validation.Errors
import org.springframework.validation.ObjectError

/**
 * Standardizes how we throw exceptions in the application.
 *
 * By focusing on the type of error, we can abstract away the specific exception class that we throw.
 * This gives us a level of flexibility in our error handling.
 *
 * Methods are intentionally kept simple. Any logic that we need to perform when processing these
 * exceptions should be done in {@link org.pih.warehouse.core.CustomErrorsController}.
 */
class ExceptionThrower {

    /**
     * 401: The client must log in before proceeding.
     */
    static void notAuthenticated() {
        throw new NotAuthenticatedException()
    }

    /**
     * 403: The client does not have access rights to the requested resource.
     */
    static void forbidden() {
        throw new ForbiddenException()
    }

    /**
     * 400: The request is invalid due to a malformed request or other client error.
     *
     * @param errors The validation errors that occurred on the request object.
     */
    static void badRequest(Errors errors) {
        throw new BadRequestException(errors)
    }

    /**
     * 400: The request is invalid due to a malformed request or any other client error.
     *
     * @param errors The validation errors that occurred on the request object.
     */
    static void badRequest(List<ObjectError> errors) {
        throw new BadRequestException(errors)
    }

    /**
     * 400: The request is invalid due to a malformed request or any other client error.
     *
     * @param The validation error that occurred on the request object.
     */
    static void badRequest(ObjectError error) {
        badRequest([error])
    }

    /**
     * 404: The requested resource does not exist.
     *
     * Always throws so never actually returns anything. The T declaration is solely
     * for convenience. It allows us to write inline expressions like:
     *
     *   Product product = Product.get(id) ?: ExceptionThrower.notFound(id, Product)
     *
     * @param resourceId The identifier of the resource that was not found.
     * @param resourceClass The class type of the resource that was not found.
     */
    static <T> T notFound(String resourceId, Class<T> resourceClass) {
        throw new NotFoundException(resourceId, resourceClass)
    }
}
