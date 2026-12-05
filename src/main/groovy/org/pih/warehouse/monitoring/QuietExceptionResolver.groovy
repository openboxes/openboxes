package org.pih.warehouse.monitoring

import javax.servlet.http.HttpServletRequest

import org.apache.http.auth.AuthenticationException
import org.grails.web.errors.GrailsExceptionResolver
import org.hibernate.ObjectNotFoundException

/**
 * Keeps exceptions that we already turn into a 4xx response out of the error logs, and therefore out of Sentry.
 *
 * Note that this bean is registered in grails-app/conf/spring/resources.groovy, replacing the default
 * "exceptionHandler" bean that Grails provides.
 *
 * UrlMappings maps a handful of exceptions to ErrorsController actions that respond with a 4xx status (not found,
 * validation errors, unauthorized). Before Grails forwards to those actions, GrailsExceptionResolver logs the
 * exception at ERROR twice: once with the full stack trace on the "StackTrace" logger (from inside
 * DefaultStackTraceFilterer.filter) and once on its own logger (from logStackTrace). The Sentry Logback appender
 * turns every ERROR into a Sentry event, so each handled 404 or 401 showed up in Sentry as a crash.
 *
 * For the quiet exceptions we skip both ERROR logs and write a single INFO line instead, which Sentry only records
 * as a breadcrumb. Every other exception keeps the default behaviour (stack trace at ERROR, reported to Sentry).
 * The response that the client receives is unchanged either way.
 *
 * ValidationException (400) is deliberately not quiet: a 400 can mean that the frontend and backend validation
 * disagree, which is a bug we want to see in Sentry.
 *
 * The quiet exceptions must stay in sync with the "500" mappings in UrlMappings. UrlMappingsSpec checks this.
 */
class QuietExceptionResolver extends GrailsExceptionResolver {

    static final List<Class<? extends Throwable>> QUIET_EXCEPTIONS = [
            ObjectNotFoundException,
            AuthenticationException,
    ].asImmutable()

    /**
     * Whether both the exception and its root cause are ones that UrlMappings turns into a 4xx response.
     * GrailsExceptionResolver.findWrappedException already unwraps Grails' own wrappers (InvokerInvocationException,
     * GrailsMVCException) before we get here. Any other wrapper around a quiet exception (for example an
     * IllegalStateException thrown by our own code) likely points to a real bug, so it keeps the default ERROR log.
     */
    static boolean isQuiet(Throwable e) {
        if (e == null) {
            return false
        }
        Throwable rootCause = getRootCause(e)
        return isQuietType(e) && isQuietType(rootCause)
    }

    private static boolean isQuietType(Throwable e) {
        return QUIET_EXCEPTIONS.any { Class<? extends Throwable> quietType -> quietType.isInstance(e) }
    }

    /**
     * DefaultStackTraceFilterer logs the full stack trace at ERROR on the "StackTrace" logger before trimming it, so
     * for quiet exceptions we skip the filtering entirely. The only visible effect is that the stack trace we don't
     * log anyway is left untrimmed.
     */
    @Override
    protected void filterStackTrace(Exception e) {
        if (isQuiet(e)) {
            return
        }
        super.filterStackTrace(e)
    }

    @Override
    protected void logStackTrace(Exception e, HttpServletRequest request) {
        if (isQuiet(e)) {
            Throwable rootCause = getRootCause(e)
            LOG.info("${rootCause.class.simpleName} occurred when processing request: " +
                    "[${request.method}] ${request.requestURI}: ${rootCause.message}")
            return
        }
        super.logStackTrace(e, request)
    }
}
