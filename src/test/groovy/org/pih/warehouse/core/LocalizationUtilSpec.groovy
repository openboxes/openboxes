package org.pih.warehouse.core

import org.grails.testing.GrailsUnitTest
import spock.lang.Specification
import spock.lang.Unroll

import org.pih.warehouse.LocalizationUtil

class LocalizationUtilSpec extends Specification implements GrailsUnitTest {

    @Unroll
    void 'supported locales exclude the Crowdin locale only when in-context localization is enabled: #translationLocale, enabled: #enabled'() {
        given:
        grailsApplication.config.openboxes.locale.supportedLocales = configuredLocales
        grailsApplication.config.openboxes.crowdin.inContextLocalization.enabled = enabled
        grailsApplication.config.openboxes.crowdin.inContextLocalization.locale = translationLocale

        expect:
        assert LocalizationUtil.supportedLocaleCodes == expectedCodes
        assert LocalizationUtil.supportedLocales == expectedCodes.collect { LocalizationUtil.getLocale(it) }

        and: 'reading the selectable locales does not alter the configured translation resources'
        assert grailsApplication.config.openboxes.locale.supportedLocales == configuredLocales

        where:
        configuredLocales                 | translationLocale | enabled || expectedCodes
        ['en', 'ach', 'fr', 'es_MX']       | 'ach'             | true    || ['en', 'fr', 'es_MX']
        ['en', 'fr', 'es_MX']              | 'ach'             | true    || ['en', 'fr', 'es_MX']
        ['en', 'ach', 'fr', 'es_MX']       | 'fr'              | true    || ['en', 'ach', 'es_MX']
        // Both spellings denote the deliberately reserved Mexican Spanish locale; generic Spanish stays selectable.
        ['en', 'es_MX', 'es-MX', 'es']     | 'es_MX'           | true    || ['en', 'es']
        []                                | 'ach'             | true    || []
        // With the feature disabled the reserved locale is not treated specially, even if an installation still lists it.
        ['en', 'ach', 'fr', 'es_MX']       | 'ach'             | false   || ['en', 'ach', 'fr', 'es_MX']
        ['en', 'fr']                       | 'ach'             | false   || ['en', 'fr']
    }

    void 'reading supported locale codes returns a copy so callers cannot mutate the configured list'() {
        given: 'a configured locale list and in-context localization disabled'
        grailsApplication.config.openboxes.locale.supportedLocales = ['en', 'fr']
        grailsApplication.config.openboxes.crowdin.inContextLocalization.enabled = false

        when: 'a caller mutates the list that was returned'
        List<String> codes = LocalizationUtil.supportedLocaleCodes
        codes << 'ach'

        then: 'the configured translation resources are left untouched'
        assert grailsApplication.config.openboxes.locale.supportedLocales == ['en', 'fr']
    }
}
