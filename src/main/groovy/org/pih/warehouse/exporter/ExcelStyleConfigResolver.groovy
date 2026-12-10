package org.pih.warehouse.exporter

import java.util.concurrent.ConcurrentHashMap
import org.springframework.stereotype.Component

import org.pih.warehouse.core.ConfigService

/**
 * Resolves the {@link ExcelStyleConfig} to use for each {@link ExcelStyle}: the style's default config, with any
 * overrides from application config applied on top.
 *
 * Overrides are set per field. Any field without an override keeps the style's default.
 */
@Component
class ExcelStyleConfigResolver {

    /**
     * The prefix of the application config properties that override the default config of an {@link ExcelStyle}.
     */
    static final String OVERRIDE_PROPERTY_PREFIX = "openboxes.export.excel.style.override"

    private final ConfigService configService

    /**
     * The resolved config of each style. Lazily populated as each style is first requested.
     * The resolved config is built from app code and config, and so this "cache" only repopulates on server restart.
     */
    private final Map<ExcelStyle, ExcelStyleConfig> resolvedConfigs = new ConcurrentHashMap<>()

    ExcelStyleConfigResolver(ConfigService configService) {
        this.configService = configService
    }

    /**
     * @return The default config of the given style, with any overrides from the application config applied.
     */
    ExcelStyleConfig getConfig(ExcelStyle excelStyle) {
        // We assume that a null style means no style.
        ExcelStyle styleToUse = excelStyle ?: ExcelStyle.PLAIN

        return resolvedConfigs.computeIfAbsent(styleToUse) { ExcelStyle style -> resolveConfig(style) }
    }

    private ExcelStyleConfig resolveConfig(ExcelStyle excelStyle) {
        Map<String, Object> overrides = getOverrides(excelStyle)
        return overrides ? excelStyle.defaultConfig.copyWith(overrides) : excelStyle.defaultConfig
    }

    /**
     * @return The app config overrides for the given style, keyed on the config option's name.
     */
    private Map<String, Object> getOverrides(ExcelStyle excelStyle) {
        Map<String, Object> overrides = [:]
        for (es in ExcelStyleConfig.OPTION_TYPES) {
            String option = es.key
            Class type = es.value

            // Such as "openboxes.export.excel.style.override.TABLE.banding"
            String property = "${OVERRIDE_PROPERTY_PREFIX}.${excelStyle.name()}.${option}"

            Object value = configService.getProperty(property, type)
            if (value != null) {
                overrides[option] = value
            }
        }
        return overrides
    }
}
