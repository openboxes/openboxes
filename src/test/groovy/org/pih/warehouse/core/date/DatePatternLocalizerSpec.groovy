package org.pih.warehouse.core.date

import spock.lang.Specification
import spock.lang.Unroll

import org.pih.warehouse.core.localization.MessageLocalizer

@Unroll
class DatePatternLocalizerSpec extends Specification {

    MessageLocalizer messageLocalizerStub

    DatePatternLocalizer datePatternLocalizer

    void setup() {
        messageLocalizerStub = Stub(MessageLocalizer)
        datePatternLocalizer = new DatePatternLocalizer(messageLocalizer: messageLocalizerStub)
    }

    void 'localizePattern returns the localized pattern for scenario: #scenario'() {
        given:
        messageLocalizerStub.localize('default.date.only.format', null, Locale.ENGLISH) >> 'dd/MMM/yyyy'
        messageLocalizerStub.localize('default.date.only.format', null, Locale.FRENCH) >> 'dd.MM.yyyy'

        expect:
        datePatternLocalizer.localizePattern(DateDisplayStyle.DATE, locale) == expectedPattern

        where:
        locale         || expectedPattern | scenario
        Locale.ENGLISH || 'dd/MMM/yyyy'   | 'english'
        Locale.FRENCH  || 'dd.MM.yyyy'    | 'french'
    }

    void 'localizePattern returns null when the localized pattern is blank for scenario: #scenario'() {
        given:
        messageLocalizerStub.localize('default.date.only.format', null, Locale.ENGLISH) >> localizedPattern

        expect:
        datePatternLocalizer.localizePattern(DateDisplayStyle.DATE, Locale.ENGLISH) == null

        where:
        localizedPattern | scenario
        null             | 'null pattern'
        ''               | 'empty pattern'
        '  '             | 'whitespace pattern'
    }
}
