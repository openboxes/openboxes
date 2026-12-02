package org.pih.warehouse.exporter

import org.apache.poi.ss.usermodel.Sheet

/**
 * Styles a sheet using the {@link ExcelStyle#PLAIN} style.
 *
 * Applies no styling beyond what is needed for the data to display correctly
 * (most of which is already handled in {@link ExcelSheetStyler}).
 */
class PlainExcelSheetStyler extends ExcelSheetStyler {

    PlainExcelSheetStyler(Sheet sheet, int columnCount) {
        super(sheet, columnCount)
    }
}
