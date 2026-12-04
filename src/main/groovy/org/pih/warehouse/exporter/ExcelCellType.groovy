package org.pih.warehouse.exporter

/**
 * Enumerates the possible types of values that an Excel cell can hold.
 * These types are mapped one-to-one to a cell style. See {@link ExcelCellStyles#getStyle}
 */
enum ExcelCellType {

    /**
     * The cell has no value.
     */
    BLANK,

    /**
     * A string. Formatted values (such as those produced by a custom formatter) are always text.
     */
    TEXT,

    /**
     * A native Excel number.
     */
    NUMBER,

    /**
     * A native Excel boolean.
     */
    BOOLEAN,

    /**
     * A native Excel date, with no time component.
     */
    DATE,

    /**
     * A native Excel date with a time component.
     */
    DATE_TIME,
}
