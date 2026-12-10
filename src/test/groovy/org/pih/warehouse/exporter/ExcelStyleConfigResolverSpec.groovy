package org.pih.warehouse.exporter

import org.apache.poi.ss.usermodel.IndexedColors
import spock.lang.Specification
import spock.lang.Unroll

import org.pih.warehouse.core.ConfigService

@Unroll
class ExcelStyleConfigResolverSpec extends Specification {

    private static final String PREFIX = ExcelStyleConfigResolver.OVERRIDE_PROPERTY_PREFIX

    // Tests can add to this to set the application config. Keyed on the full property name.
    Map<String, Object> appConfig = [:]

    ConfigService configServiceStub

    ExcelStyleConfigResolver resolver

    void setup() {
        configServiceStub = Stub(ConfigService) {
            getProperty(_ as String, _ as Class) >> { String property, Class type -> appConfig[property] }
        }
        resolver = new ExcelStyleConfigResolver(configServiceStub)
    }

    void "getConfig returns the default config of #excelStyle when there are no overrides"() {
        expect:
        assert resolver.getConfig(excelStyle).is(excelStyle.defaultConfig)

        where:
        excelStyle << ExcelStyle.values()
    }

    void "getConfig applies overrides on top of the default config"() {
        given:
        appConfig["${PREFIX}.TABLE.banding".toString()] = false
        appConfig["${PREFIX}.TABLE.frozenHeader".toString()] = false

        expect:
        assert resolver.getConfig(ExcelStyle.TABLE) ==
                ExcelStyle.TABLE.defaultConfig.copyWith(banding: false, frozenHeader: false)
    }

    void "getConfig only applies the overrides of the given style"() {
        given:
        appConfig["${PREFIX}.PLAIN.banding".toString()] = true

        expect:
        assert resolver.getConfig(ExcelStyle.PLAIN) == ExcelStyle.PLAIN.defaultConfig.copyWith(banding: true)
        assert resolver.getConfig(ExcelStyle.TABLE).is(ExcelStyle.TABLE.defaultConfig)
    }

    void "getConfig applies a non-boolean override"() {
        given: "the config property has been converted to its type (which the app config does for us)"
        appConfig["${PREFIX}.TABLE.bandingColor".toString()] = IndexedColors.LIGHT_GREEN

        expect:
        assert resolver.getConfig(ExcelStyle.TABLE) ==
                ExcelStyle.TABLE.defaultConfig.copyWith(bandingColor: IndexedColors.LIGHT_GREEN)
    }
}
