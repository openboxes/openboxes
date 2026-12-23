package org.pih.warehouse.core.localization

import org.grails.testing.GrailsUnitTest
import spock.lang.Specification

import org.pih.warehouse.LocalizationUtil
import org.pih.warehouse.core.session.SessionManager

class LocaleManagerSpec extends Specification implements GrailsUnitTest {

    void 'dedicated localization mode remains available when its locale is not selectable'() {
        given:
        grailsApplication.config.openboxes.locale.supportedLocales = ['en', 'fr']
        grailsApplication.config.openboxes.crowdin.inContextLocalization.enabled = true
        grailsApplication.config.openboxes.crowdin.inContextLocalization.locale = 'ach'
        Locale sessionLocale = Locale.FRENCH
        Locale previousLocale
        boolean localizationMode = false
        SessionManager sessionManager = Stub(SessionManager) {
            getLocale() >> { sessionLocale }
            setLocale(_) >> { Locale locale -> sessionLocale = locale }
            getPreviousLocale() >> { previousLocale }
            setPreviousLocale(_) >> { Locale locale -> previousLocale = locale }
            isInLocalizationMode() >> { localizationMode }
            setIsInLocalizationMode(_) >> { boolean enabled -> localizationMode = enabled }
        }
        LocaleManager localeManager = new LocaleManager(
                sessionManager: sessionManager,
                defaultLocale: Locale.ENGLISH,
                inContextLocalizationEnabled: true,
                localizationModeLocale: new Locale('ach'),
        )

        when:
        localeManager.enableLocalizationMode()

        then:
        assert sessionLocale == new Locale('ach')
        assert localizationMode == true
        assert LocalizationUtil.supportedLocaleCodes == ['en', 'fr']

        when:
        localeManager.disableLocalizationMode(null)

        then:
        assert sessionLocale == Locale.FRENCH
        assert localizationMode == false
    }

    void 'localization mode is unavailable when in-context localization is disabled'() {
        given:
        Locale sessionLocale = Locale.FRENCH
        Locale previousLocale
        boolean localizationMode = false
        SessionManager sessionManager = Stub(SessionManager) {
            getLocale() >> { sessionLocale }
            setLocale(_) >> { Locale locale -> sessionLocale = locale }
            getPreviousLocale() >> { previousLocale }
            setPreviousLocale(_) >> { Locale locale -> previousLocale = locale }
            isInLocalizationMode() >> { localizationMode }
            setIsInLocalizationMode(_) >> { boolean enabled -> localizationMode = enabled }
        }
        LocaleManager localeManager = new LocaleManager(
                sessionManager: sessionManager,
                defaultLocale: Locale.ENGLISH,
                inContextLocalizationEnabled: false,
                localizationModeLocale: new Locale('ach'),
        )

        when: 'enabling localization mode is requested'
        localeManager.enableLocalizationMode()

        then: 'the session stays on the current locale'
        assert sessionLocale == Locale.FRENCH
        assert localizationMode == false

        when: 'the configured Crowdin locale is set directly'
        localeManager.setCurrentLocale('ach')

        then: 'it is treated like any other locale instead of entering localization mode'
        assert sessionLocale == new Locale('ach')
        assert previousLocale == Locale.FRENCH
        assert localizationMode == false
    }
}
