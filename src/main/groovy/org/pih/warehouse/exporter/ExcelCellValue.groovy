package org.pih.warehouse.exporter

/**
 * A value that has been converted into a form that POI knows how to write to an Excel cell.
 */
class ExcelCellValue {

    /**
     * The value to give to POI to write to the cell.
     */
    final Object value

    /**
     * The Excel type of the value.
     *
     * Needed because the value's actual type can be ambiguous. For example, date-only (DATE)
     * and datetime (DATE_TIME) values are styled differently, but both are given to POI as a Calendar.
     */
    final ExcelCellType type

    ExcelCellValue(Object value, ExcelCellType type) {
        this.value = value
        this.type = type
    }
}
