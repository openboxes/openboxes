package org.pih.warehouse.exporter

import org.apache.poi.ss.usermodel.Cell
import org.apache.poi.ss.usermodel.CellStyle
import org.apache.poi.ss.usermodel.CellType
import org.apache.poi.ss.usermodel.ConditionalFormattingRule
import org.apache.poi.ss.usermodel.Font
import org.apache.poi.ss.usermodel.PatternFormatting
import org.apache.poi.ss.usermodel.Row
import org.apache.poi.ss.usermodel.Sheet
import org.apache.poi.ss.usermodel.SheetConditionalFormatting
import org.apache.poi.ss.usermodel.Workbook
import org.apache.poi.ss.util.CellRangeAddress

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
 * You must create a new styler for each Excel sheet since it holds state that is specific to the workbook and to
 * the sheet (such as column widths).
 *
 * Cells are always given the styling that they need for their data to display correctly (such as date formats).
 * Everything else is applied conditionally, based on the given {@link ExcelStyleConfig}.
 *
 * Formatting that applies to every cell regardless of its position or value (such as borders) belongs in the cell
 * styles. Conditional formatting is only for formatting that depends on a cell's position or value (such as row
 * banding). Some spreadsheet apps (such as LibreOffice) only apply the first matching conditional format to a cell,
 * so conditional formatting rules cannot be stacked on top of each other. They must be built under the same rule.
 */
class ExcelSheetStyler {

    private final Workbook workbook
    private final Sheet sheet
    private final int columnCount
    private final ExcelStyleConfig styleConfig
    private final CellStyleProvider cellStyleProvider
    private final ExcelColumnWidthCalculator columnWidthCalculator

    /**
     * The style of each column. The index into the array represents the column index.
     * A null value means the column doesn't need styling.
     */
    private final CellStyle[] columnStyles

    /**
     * The style to apply to header cells.
     */
    private CellStyle headerStyle

    ExcelSheetStyler(Sheet sheet, int columnCount, ExcelStyleConfig styleConfig) {
        this.sheet = sheet
        this.workbook = sheet.workbook
        this.columnCount = columnCount
        this.styleConfig = styleConfig
        this.cellStyleProvider = new CellStyleProvider(workbook)
        this.columnWidthCalculator = new ExcelColumnWidthCalculator(columnCount)
        this.columnStyles = new CellStyle[columnCount]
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

        if (styleConfig.fitToContent) {
            trackFixedWidth(column, columnStyle)
        }
    }

    /**
     * Styles a header cell. Must be called after the cell's value is set.
     *
     * @param cell The header cell
     * @param headerText The text of the header cell
     */
    void styleHeaderCell(Cell cell, String headerText) {
        CellStyle style = getHeaderStyle()
        if (style) {
            cell.setCellStyle(style)
        }

        if (styleConfig.fitToContent) {
            columnWidthCalculator.trackHeader(
                    cell.columnIndex, headerText, styleConfig.boldHeader, styleConfig.filterableHeader)
        }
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

        if (styleConfig.fitToContent && !trackFixedWidth(cell.columnIndex, style)) {
            columnWidthCalculator.trackData(cell.columnIndex, excelCellValue.value)
        }

        // Borders are added to the individual table cells (as opposed to the column styles) so that
        // we don't draw them for the entire column, which would go beyond the end of the table.
        if (styleConfig.borders) {
            style = cellStyleProvider.getDerivedStyle(style, CellStyleOverrides.TABLE_BORDERS)
        }

        if (style) {
            cell.setCellStyle(style)
        }
    }

    /**
     * Applies any styling that requires the full sheet (ie all rows) to have been written.
     *
     * @param hasHeaderRow true if the first row of the sheet is a header row
     */
    void finish(boolean hasHeaderRow) {
        if (hasHeaderRow && styleConfig.frozenHeader) {
            sheet.createFreezePane(0, 1)
        }
        if (hasHeaderRow && styleConfig.filterableHeader) {
            addAutoFilter()
        }

        int firstDataRow = hasHeaderRow ? 1 : 0
        if (styleConfig.fitToContent) {
            columnWidthCalculator.applyTo(sheet)
            fitRowHeights(firstDataRow)
        }
        if (styleConfig.banding) {
            addRowBanding(firstDataRow)
        }
    }

    /**
     * Fetches the style to use for cells (and columns) of the given type.
     *
     * When fitting to content, text cells wrap so that values that are too wide for their column display in full
     * instead of overflowing into the next column (or being cut off if the next cell isn't empty). This includes
     * text that the user adds after exporting, since the column style of text columns wraps as well.
     *
     * @return The style to apply, or null if cells of the given type don't need styling
     */
    private CellStyle getStyleForType(ExcelCellType type) {
        CellStyle style = cellStyleProvider.getStyle(type)
        return styleConfig.fitToContent && type == ExcelCellType.TEXT ?
                cellStyleProvider.getDerivedStyle(style, CellStyleOverrides.WRAP_TEXT) :
                style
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

    /**
     * Tracks the width of the column if the given style always produces values of the same width (such as dates).
     *
     * @return true if the width was tracked, false if the width depends on the cell value.
     */
    private boolean trackFixedWidth(int column, CellStyle style) {
        Integer fixedChars = cellStyleProvider.getFixedDisplayChars(style)
        if (fixedChars == null) {
            return false
        }
        columnWidthCalculator.trackDataWidth(column, fixedChars)
        return true
    }

    /**
     * Sets the height of each data row to fit its tallest wrapped text value.
     *
     * Excel doesn't reliably adjust row heights to fit wrapped text when opening a file (though it does
     * when a user edits a cell value), so we set them ourselves.
     */
    private void fitRowHeights(int firstDataRow) {
        // Text only spans multiple lines if it is too wide for its column or contains a line break.
        boolean[] truncatedColumns = new boolean[columnCount]
        for (int column = 0; column < columnCount; column++) {
            truncatedColumns[column] = columnWidthCalculator.isTruncated(column)
        }

        float lineHeight = sheet.defaultRowHeightInPoints
        for (int rowIndex = firstDataRow; rowIndex <= sheet.lastRowNum; rowIndex++) {
            Row row = sheet.getRow(rowIndex)
            if (row == null) {
                continue
            }

            int lineCount = getWrappedLineCount(row, truncatedColumns)
            if (lineCount <= 1) {
                continue
            }

            row.setHeightInPoints((float) (lineCount * lineHeight))

            // We opt to align the cells of multi-line rows to the top. (Excel aligns to the bottom by default.)
            for (Cell cell : row) {
                cell.setCellStyle(cellStyleProvider.getDerivedStyle(cell.cellStyle, CellStyleOverrides.ALIGN_TOP))
            }
        }
    }

    /**
     * @return The number of lines that the tallest of the row's wrapped text values takes up.
     */
    private int getWrappedLineCount(Row row, boolean[] truncatedColumns) {
        int lineCount = 1
        for (Cell cell : row) {
            if (cell.cellTypeEnum != CellType.STRING) {
                continue
            }

            int column = cell.columnIndex
            String text = cell.stringCellValue
            if (truncatedColumns[column] || text.indexOf('\n') >= 0) {
                lineCount = Math.max(lineCount, columnWidthCalculator.estimateWrappedLineCount(column, text))
            }
        }
        return lineCount
    }

    /**
     * @return The style to apply to header cells, or null if header cells don't need styling.
     */
    private CellStyle getHeaderStyle() {
        if (headerStyle != null || !(styleConfig.boldHeader || styleConfig.borders)) {
            return headerStyle
        }

        CellStyle baseStyle = null
        if (styleConfig.boldHeader) {
            Font headerFont = workbook.createFont()
            headerFont.setBold(true)

            baseStyle = workbook.createCellStyle()
            baseStyle.setFont(headerFont)
        }

        headerStyle = styleConfig.borders ?
                cellStyleProvider.getDerivedStyle(baseStyle, CellStyleOverrides.TABLE_BORDERS) :
                baseStyle

        return headerStyle
    }

    /**
     * Adds filter dropdowns to the header row, covering all of the data rows. The dropdowns also allow the user
     * to sort the table.
     */
    private void addAutoFilter() {
        if (columnCount == 0) {
            return
        }
        sheet.setAutoFilter(new CellRangeAddress(0, sheet.lastRowNum, 0, columnCount - 1))
    }

    /**
     * Gives every second data row a background colour to make the rows easier to read.
     *
     * We use conditional formatting instead of styling the cells directly so that the banding is based on each row's
     * current position. If we styled the cells, sorting the table would move the coloured rows around with their data.
     * Conditional formatting is a single rule for the whole range, so it also doesn't cost anything per row.
     */
    private void addRowBanding(int firstDataRow) {
        if (columnCount == 0 || sheet.physicalNumberOfRows <= firstDataRow) {
            return
        }

        // ROW() is 1-indexed. Leave the first data row uncoloured, then colour every second row after it.
        SheetConditionalFormatting conditionalFormatting = sheet.sheetConditionalFormatting
        ConditionalFormattingRule rule = conditionalFormatting.createConditionalFormattingRule(
                "MOD(ROW()-${firstDataRow + 1},2)=1")

        // Excel uses the background colour for solid fills in conditional formats (unlike in cell styles,
        // where it uses the foreground colour). We set both to avoid any ambiguity.
        short color = styleConfig.bandingColor.index
        PatternFormatting fill = rule.createPatternFormatting()
        fill.setFillPattern(PatternFormatting.SOLID_FOREGROUND)
        fill.setFillForegroundColor(color)
        fill.setFillBackgroundColor(color)

        CellRangeAddress dataRange = new CellRangeAddress(firstDataRow, sheet.lastRowNum, 0, columnCount - 1)
        conditionalFormatting.addConditionalFormatting([dataRange] as CellRangeAddress[], rule)
    }
}
