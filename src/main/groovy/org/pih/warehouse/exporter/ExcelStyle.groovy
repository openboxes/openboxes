package org.pih.warehouse.exporter

/**
 * Style templates for use when generating Excel files.
 *
 * Each style has a default {@link ExcelStyleConfig}, which can be overridden via application config.
 */
enum ExcelStyle {

    /**
     * No styling. Simply display the rows as given.
     */
    PLAIN(new ExcelStyleConfig(
            boldHeader: false,
            frozenHeader: false,
            filterableHeader: false,
            borders: false,
            banding: false,
            bandingColor: ExcelStyleConfig.DEFAULT_BANDING_COLOR,
            fitToContent: false,
    )),

    /**
     * Formats the rows as a table of data with a header row.
     */
    TABLE(new ExcelStyleConfig(
            boldHeader: true,
            frozenHeader: true,
            filterableHeader: true,
            borders: true,
            banding: true,
            bandingColor: ExcelStyleConfig.DEFAULT_BANDING_COLOR,
            fitToContent: true,
    ))

    /**
     * The styling to apply when no overrides are configured.
     */
    final ExcelStyleConfig defaultConfig

    ExcelStyle(ExcelStyleConfig defaultConfig) {
        this.defaultConfig = defaultConfig
    }
}
