package spring

import org.springframework.boot.web.servlet.FilterRegistrationBean
import org.springframework.core.Ordered

import org.pih.warehouse.databinding.InstantBindingEditor
import org.pih.warehouse.databinding.InstantValueConverter
import org.pih.warehouse.databinding.LocalDateBindingEditor
import org.pih.warehouse.databinding.LocalDateValueConverter
import org.pih.warehouse.databinding.ZonedDateTimeBindingEditor
import org.pih.warehouse.databinding.ZonedDateTimeValueConverter
import org.pih.warehouse.monitoring.SentryGrailsTracingFilter
import org.pih.warehouse.quartzmonitor.QuartzMonitorJobFactory

// This is where we can register spring-specific beans using the Spring Bean DSL.
// Regular beans that conform to Grails conventions don't need to be registered here.
// https://docs.grails.org/latest/guide/spring.html
beans = {

    // Grails 7 ships its own java.time data binding converters and editors (DefaultConvertersConfiguration). They only
    // accept the formats from grails.databinding.dateFormats, so for example "2028-12-30" fails to bind to a LocalDate.
    // We replace them by declaring ours under the same bean names: beans from this file are registered after the
    // auto-configurations, so they win. Don't annotate these classes with @Component instead, Grails would replace them.
    localDateValueConverter(LocalDateValueConverter)
    zonedDateTimeValueConverter(ZonedDateTimeValueConverter)
    // Grails binds Strings to Instant with instantStringValueConverter. Its instantValueConverter (epoch millis) stays.
    instantStringValueConverter(InstantValueConverter)
    localDateStructuredBindingEditor(LocalDateBindingEditor)
    instantStructuredBindingEditor(InstantBindingEditor)
    zonedDateTimeStructuredBindingEditor(ZonedDateTimeBindingEditor)

    // The /quartz/list page (vendored quartz-monitor) shows the last run of each job. To record it, our job factory
    // wraps every job run. It replaces the grails-quartz plugin's job factory by using the same bean name: plugin beans
    // are registered first and beans from this file override them.
    quartzJobFactory(QuartzMonitorJobFactory)

    // Override Sentry's default tracing filters since Grails behaves slightly differently than SpringBoot.
    sentryTracingFilter(SentryGrailsTracingFilter)
    sentryTracingFilterRegistration(FilterRegistrationBean) {
        filter = sentryTracingFilter
        urlPatterns = ['/*']
        order = Ordered.HIGHEST_PRECEDENCE + 1
    }
}
