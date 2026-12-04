package org.pih.warehouse.exporter

import org.apache.poi.ss.usermodel.Cell
import org.apache.poi.ss.usermodel.CellStyle
import org.apache.poi.ss.usermodel.Sheet
import org.apache.poi.ss.usermodel.Workbook

import org.pih.warehouse.core.date.DateFieldType

/**
 * Styles a single sheet of an Excel file as the {@link ExcelWriter} writes it.
 * The writer decides what each cell contains. The styler decides how the sheet looks.
 *
 * The writer is expected to call the styler in the following order:
 *
 * 1. {@link #initColumn} once per column, before any rows are written
 * 2. {@link #styleHeaderCell} for each header cell (if there is a header row)
 * 3. {@link #styleDataCell} for each data cell
 * 4. {@link #finish} once, after all rows are written
 *
 * You must create a new styler (via {@link #create}) for each Excel sheet since it holds state
 * that is specific to the workbook and to the sheet (such as column widths).
 *
 * This base class contains the styling that is common to all {@link ExcelStyle} styles.
 * Subclasses can add any styling that is specific to their style.
 */
abstract class ExcelSheetStyler {

    protected final Workbook workbook
    protected final Sheet sheet
    protected final int columnCount
    protected final ExcelCellStyles cellStyles

    /**
     * The style of each column. The index into the array represents the column index.
     * A null value means the column doesn't need styling.
     */
    private final CellStyle[] columnStyles

    protected ExcelSheetStyler(Sheet sheet, int columnCount) {
        this.sheet = sheet
        this.workbook = sheet.workbook
        this.columnCount = columnCount
        this.cellStyles = new ExcelCellStyles(workbook)
        this.columnStyles = new CellStyle[columnCount]
    }

    /**
     * @return A new styler for the given sheet and style.
     */
    static ExcelSheetStyler create(ExcelStyle excelStyle, Sheet sheet, int columnCount) {
        switch (excelStyle) {
            case ExcelStyle.TABLE:
                return new TableExcelSheetStyler(sheet, columnCount)
            default:
                return new PlainExcelSheetStyler(sheet, columnCount)
        }
    }

    /**
     * Styles a column based on the type of the column's values. Must be called for each column before any rows
     * are written.
     *
     * @param column The zero-indexed column number
     * @param fieldConfig The config of the field that the column represents
     * @param sampleValue Any non-blank value from the column (unless the column has no values). We expect all values
     *                    in a column to have the same type, so a single value is enough to infer the column's type.
     */
    void initColumn(int column, BulkDataWriterFieldConfig fieldConfig, ExcelCellValue sampleValue) {
        CellStyle columnStyle = resolveColumnStyle(fieldConfig, sampleValue)
        columnStyles[column] = columnStyle

        if (columnStyle) {
            sheet.setDefaultColumnStyle(column, columnStyle)
        }

        onColumnInitialized(column, columnStyle)
    }

    /**
     * Hook for subclasses to apply extra styling once a column's style is known.
     *
     * @param column The zero-indexed column number
     * @param columnStyle The style that was applied to the column, or null if the column wasn't styled.
     */
    protected void onColumnInitialized(int column, CellStyle columnStyle) {
        // To be overwritten
    }

    /**
     * Hook for subclasses to apply extra styling to a header cell. Must be called after the cell's value is set.
     *
     * @param cell The header cell
     * @param headerText The text of the header cell
     */
    void styleHeaderCell(Cell cell, String headerText) {
        // To be overwritten
    }

    /**
     * Styles a data (non-header) cell. Must be called after the cell's value is set.
     *
     * @param cell The data cell
     * @param excelCellValue The value that was written to the cell.
     */
    void styleDataCell(Cell cell, ExcelCellValue excelCellValue) {
        // Empty cells use the column's style so that if the user fills them in, the new value is styled
        // the same as the rest of the column.
        CellStyle style = excelCellValue.type == ExcelCellType.BLANK ?
                columnStyles[cell.columnIndex] :
                getStyleForType(excelCellValue.type)

        if (style) {
            cell.setCellStyle(style)
        }

        onDataCellStyled(cell, style, excelCellValue)
    }

    /**
     * Fetches the style to use for cells (and columns) of the given type.
     * Subclasses can override this to adjust the style as needed.
     *
     * @return The style to apply, or null if cells of the given type don't need styling
     */
    protected CellStyle getStyleForType(ExcelCellType type) {
        return cellStyles.getStyle(type)
    }

    /**
     * Hook for subclasses to apply extra styling after a data cell is styled.
     *
     * @param cell The data cell
     * @param style The style that was applied to the cell, or null if the cell wasn't styled.
     * @param excelCellValue The value that was written to the cell.
     */
    protected void onDataCellStyled(Cell cell, CellStyle style, ExcelCellValue excelCellValue) {
        // To be overwritten
    }

    /**
     * Hook for subclasses to apply extra styling that requires the full sheet to have been written.
     * Must be called after all rows are written.
     *
     * @param hasHeaderRow true if the first row of the sheet is a header row
     */
    void finish(boolean hasHeaderRow) {
        // To be overwritten
    }

    private CellStyle resolveColumnStyle(BulkDataWriterFieldConfig fieldConfig, ExcelCellValue sampleValue) {
        ExcelCellType columnType = sampleValue.type == ExcelCellType.BLANK ?
                inferColumnType(fieldConfig) :
                sampleValue.type

        return getStyleForType(columnType)
    }

    /**
     * With no values to go off of (such as when exporting an empty template), we attempt to determine
     * the type of a column from the field config.
     *
     * @return The type of the column's cells, or null if it can't be inferred.
     */
    private static ExcelCellType inferColumnType(BulkDataWriterFieldConfig fieldConfig) {
        // Custom formatters always produce Strings.
        if (fieldConfig.formatter != null) {
            return ExcelCellType.TEXT
        }

        switch (fieldConfig.dateFieldType) {
            case DateFieldType.LOCAL_DATE:
                return ExcelCellType.DATE
            case DateFieldType.INSTANT:
                return ExcelCellType.DATE_TIME
            default:
                return null
        }
    }
}
