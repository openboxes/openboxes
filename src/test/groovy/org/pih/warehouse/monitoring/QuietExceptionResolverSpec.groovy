package org.pih.warehouse.monitoring

import ch.qos.logback.classic.Level
import ch.qos.logback.classic.Logger
import ch.qos.logback.classic.spi.ILoggingEvent
import ch.qos.logback.core.read.ListAppender
import grails.validation.ValidationException
import org.apache.http.auth.AuthenticationException
import org.grails.exceptions.reporting.DefaultStackTraceFilterer
import org.grails.web.errors.GrailsExceptionResolver
import org.hibernate.ObjectNotFoundException
import org.slf4j.LoggerFactory
import org.springframework.mock.web.MockHttpServletRequest
import org.springframework.validation.BeanPropertyBindingResult
import spock.lang.Specification
import spock.lang.Unroll

class QuietExceptionResolverSpec extends Specification {

    // The two loggers that GrailsExceptionResolver.resolveException writes to when it handles an exception.
    static final List<String> EXCEPTION_LOGGERS = [DefaultStackTraceFilterer.STACK_LOG_NAME, GrailsExceptionResolver.name]

    QuietExceptionResolver resolver
    MockHttpServletRequest request
    ListAppender<ILoggingEvent> appender

    void setup() {
        resolver = new QuietExceptionResolver()
        resolver.stackFilterer = new DefaultStackTraceFilterer()
        request = new MockHttpServletRequest('GET', '/openboxes/api/products/123')

        appender = new ListAppender<>()
        appender.start()
        EXCEPTION_LOGGERS.each { getLogger(it).addAppender(appender) }
    }

    void cleanup() {
        EXCEPTION_LOGGERS.each { getLogger(it).detachAppender(appender) }
        appender.stop()
    }

    @Unroll
    void 'quiet exception #exception.class.simpleName is logged once at INFO without a stack trace'() {
        when:
        resolve(exception)

        then:
        assert errorEvents().isEmpty()
        assert infoEvents().size() == 1
        assert infoEvents()[0].loggerName == GrailsExceptionResolver.name
        assert infoEvents()[0].throwableProxy == null
        assert infoEvents()[0].formattedMessage.contains(exception.class.simpleName)
        assert infoEvents()[0].formattedMessage.contains(exception.message)
        assert infoEvents()[0].formattedMessage.contains('[GET] /openboxes/api/products/123')

        where:
        exception << [
                new ObjectNotFoundException('123', 'Product'),
                new AuthenticationException('Bad credentials'),
        ]
    }

    void 'exception wrapping a quiet exception is still logged at ERROR with its stack trace on both loggers'() {
        given:
        Exception exception = new IllegalStateException('wrapper', new ObjectNotFoundException('123', 'Product'))

        when:
        resolve(exception)

        then:
        assert infoEvents().isEmpty()
        assert errorEvents()*.loggerName.toSet() == EXCEPTION_LOGGERS.toSet()
        assert errorEvents().every { it.throwableProxy != null }
    }

    void 'unmapped exception is still logged at ERROR with its stack trace on both loggers'() {
        given:
        Exception exception = new IllegalStateException('Something unexpected happened')

        when:
        resolve(exception)

        then:
        assert infoEvents().isEmpty()
        assert errorEvents()*.loggerName.toSet() == EXCEPTION_LOGGERS.toSet()
        assert errorEvents().every { it.throwableProxy?.className == IllegalStateException.name }
    }

    void 'validation exception is logged exactly as the default GrailsExceptionResolver logs it'() {
        given:
        GrailsExceptionResolver defaultResolver = new GrailsExceptionResolver()
        defaultResolver.stackFilterer = new DefaultStackTraceFilterer()

        when:
        resolve(defaultResolver, validationException())
        List<List> defaultEvents = summarize(appender.list)
        appender.list.clear()
        resolve(resolver, validationException())

        then:
        assert infoEvents().isEmpty()
        assert errorEvents()*.loggerName.toSet() == EXCEPTION_LOGGERS.toSet()
        assert errorEvents().every { it.throwableProxy?.className == ValidationException.name }
        assert summarize(appender.list) == defaultEvents
    }

    @Unroll
    void 'isQuiet is #expected for #description'() {
        expect:
        assert QuietExceptionResolver.isQuiet(exception) == expected

        where:
        description                            | exception                                                                  | expected
        'null'                                 | null                                                                       | false
        'an unmapped exception'                | new IllegalStateException('boom')                                          | false
        'an unmapped exception with a cause'   | new IllegalStateException('boom', new IllegalArgumentException('why'))     | false
        'a quiet exception'                    | new AuthenticationException('Bad credentials')                             | true
        'a quiet exception with a quiet cause' | new AuthenticationException('outer', new AuthenticationException('inner')) | true
        'a wrapped quiet exception'            | new RuntimeException('wrapper', new ObjectNotFoundException('1', 'User'))  | false
        'a doubly wrapped quiet exception'     | new RuntimeException(new RuntimeException(new AuthenticationException())) | false
        'a quiet exception with another cause' | new AuthenticationException('outer', new IllegalStateException('inner'))   | false
        'a validation exception'               | validationException()                                                      | false
    }

    /**
     * Runs the two steps of GrailsExceptionResolver.resolveException that log the exception.
     */
    private void resolve(Exception exception) {
        resolve(resolver, exception)
    }

    private void resolve(GrailsExceptionResolver exceptionResolver, Exception exception) {
        exceptionResolver.filterStackTrace(exception)
        exceptionResolver.logStackTrace(exception, request)
    }

    private static ValidationException validationException() {
        return new ValidationException('Product is invalid', new BeanPropertyBindingResult(new Object(), 'product'))
    }

    private static List<List> summarize(List<ILoggingEvent> events) {
        return events.collect { [it.level, it.loggerName, it.throwableProxy?.className] }
    }

    private List<ILoggingEvent> errorEvents() {
        return appender.list.findAll { it.level == Level.ERROR }
    }

    private List<ILoggingEvent> infoEvents() {
        return appender.list.findAll { it.level == Level.INFO }
    }

    private static Logger getLogger(String name) {
        return (Logger) LoggerFactory.getLogger(name)
    }
}
