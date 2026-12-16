package org.pih.warehouse.core

import javax.servlet.RequestDispatcher
import org.springframework.http.HttpStatus
import org.springframework.validation.ObjectError

import org.pih.warehouse.core.exception.ApplicationException
import org.pih.warehouse.core.exception.BadRequestException
import org.pih.warehouse.core.exception.NotFoundException
import org.pih.warehouse.core.http.ContentType
import org.pih.warehouse.core.http.RenderType
import org.pih.warehouse.core.localization.MessageLocalizer

/**
 * Handles the {@link ApplicationException} types thrown via {@link org.pih.warehouse.core.exception.ExceptionThrower},
 * mapping each of them from a 500 error (see UrlMappings) into the appropriate HTTP status and (localized) response.
 *
 * JSON responses are structured like:
 * {
 *     status: 400,
 *     errorMessage: "...",
 *     errorMessages: ["...", ...],
 * }
 */
class CustomErrorsController extends BaseController {

    MessageLocalizer messageLocalizer

    /**
     * 400: The request is invalid due to a malformed request or other client error.
     */
    void handleBadRequest() {
        BadRequestException exception = findException(BadRequestException)
        List<String> errorMessages = exception?.errors?.collect { ObjectError error ->
            messageLocalizer.localize(error)
        } ?: []

        renderErrorResponse(
                HttpStatus.BAD_REQUEST,
                messageLocalizer.localize("errors.badRequest.message"),
                "/error",
                errorMessages)
    }

    /**
     * 401: The client must log in before proceeding.
     */
    void handleNotAuthenticated() {
        if (isHtmlRequest()) {
            redirect(controller: "auth", action: "login")
            return
        }

        renderErrorResponse(HttpStatus.UNAUTHORIZED, messageLocalizer.localize("errors.notAuthenticated.message"))
    }

    /**
     * 403: The client does not have access rights to the requested resource.
     */
    void handleForbidden() {
        renderErrorResponse(
                HttpStatus.FORBIDDEN,
                messageLocalizer.localize("errors.accessDenied.message"),
                "/errors/accessDenied")
    }

    /**
     * 404: The requested resource does not exist.
     */
    void handleNotFound() {
        NotFoundException exception = findException(NotFoundException)

        String errorMessage = exception?.resourceId ?
                messageLocalizer.localize("errors.resourceWithIdNotFound.message", [
                        exception.resourceClass?.simpleName ?: "Resource",
                        exception.resourceId,
                ]) :
                messageLocalizer.localize("errors.resourceNotFound.message")

        renderErrorResponse(HttpStatus.NOT_FOUND, errorMessage, "/errors/notFound")
    }

    /**
     * Renders the error as an HTML page for browser page loads, and as JSON otherwise.
     * Even if the client requests some other format (such as CSV), they will receive JSON.
     *
     * @param status The HTTP status to return
     * @param errorMessage The localized, user-facing summary of the error
     * @param view The GSP view to render for HTML requests. If null, we always respond with JSON.
     * @param errorMessages Localized details of the error, such as individual validation errors
     */
    private void renderErrorResponse(HttpStatus status,
                                     String errorMessage,
                                     String view=null,
                                     List<String> errorMessages=[]) {
        log.info("Responding with ${status.value()} ${status.reasonPhrase} to request [${requestUri}]: ${errorMessage}")

        // The exception is forwarded to us as a 500 error, so we need to explicitly override the status.
        response.status = status.value()

        Map<String, Object> errorFields = [
                errorMessage: errorMessage,
                errorMessages: errorMessages,
        ]

        if (view && isHtmlRequest()) {
            renderHtmlResponse(errorFields, RenderType.VIEW, view)
            return
        }

        renderJsonResponse(null, errorFields, status.value())
    }

    /**
     * @return true if the client should receive an HTML page in response to the error.
     */
    private boolean isHtmlRequest() {
        return contentType == ContentType.HTML
    }

    /**
     * The URI of the original request that errored (as opposed to the URI of this error handler).
     */
    private String getRequestUri() {
        return request.getAttribute(RequestDispatcher.ERROR_REQUEST_URI) ?: request.forwardURI
    }

    /**
     * Finds the exception of the given type that caused this error. The exception that was originally thrown
     * may have been wrapped (ex: by Grails), so we walk the cause chain to find it.
     */
    private <T extends Throwable> T findException(Class<T> type) {
        Throwable throwable = (request.getAttribute("exception") ?:
                request.getAttribute(RequestDispatcher.ERROR_EXCEPTION)) as Throwable
        while (throwable != null) {
            if (type.isInstance(throwable)) {
                return type.cast(throwable)
            }
            throwable = throwable.cause == throwable ? null : throwable.cause
        }
        return null
    }
}
