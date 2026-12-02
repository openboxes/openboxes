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
import org.apache.poi.ss.util.CellRangeAddress

/**
 * Styles a sheet using the {@link ExcelStyle#TABLE} style.
 *
 * Styling includes:
 * - a bold, frozen, filterable, and sortable header row
 * - columns are sized to fit their contents
 * - text wraps (including any text that the user adds), and rows are tall enough to fit their wrapped text
 * - alternating row colours
 * - borders around every cell (so that the table has a grid when printed)
 *
 * Formatting that applies to every cell regardless of its position or value (such as borders) belongs in the cell
 * styles. Conditional formatting is only for formatting that depends on a cell's position or value (such as row
 * banding). Some spreadsheet apps (such as LibreOffice) only apply the first matching conditional format to a cell,
 * so conditional formatting rules cannot be stacked on top of each other. They must be built under the same rule.
 */
class TableExcelSheetStyler extends ExcelSheetStyler {

    private final ExcelColumnWidths columnWidths

    private CellStyle headerStyle

    TableExcelSheetStyler(Sheet sheet, int columnCount) {
        super(sheet, columnCount)
        columnWidths = new ExcelColumnWidths(columnCount)
    }

    @Override
    void styleHeaderCell(Cell cell, String headerText) {
        cell.setCellStyle(getHeaderStyle())

        // The header is bold and has a filter button
        columnWidths.trackHeader(cell.columnIndex, headerText, true, true)
    }

    @Override
    protected void onColumnInitialized(int column, CellStyle columnStyle) {
        trackFixedWidth(column, columnStyle)
    }

    /**
     * Text cells wrap so that values that are too wide for their column display in full instead of overflowing into
     * the next column (or being cut off if the next cell isn't empty). This includes text that the user adds after
     * exporting, since the column style of text columns wraps as well.
     */
    @Override
    protected CellStyle getStyleForType(ExcelCellType type) {
        CellStyle style = super.getStyleForType(type)
        return type == ExcelCellType.TEXT ? cellStyles.getDerivedStyle(style, CellStyleOverrides.WRAP_TEXT) : style
    }

    @Override
    protected void onDataCellStyled(Cell cell, CellStyle style, ExcelCellValue excelCellValue) {
        if (!trackFixedWidth(cell.columnIndex, style)) {
            columnWidths.trackData(cell.columnIndex, excelCellValue.value)
        }

        // Borders are added to the individual table cells (as opposed to the column styles) so that
        // we don't draw them for the entire column, far below the end of the table.
        cell.setCellStyle(cellStyles.getDerivedStyle(style, CellStyleOverrides.TABLE_BORDERS))
    }

    @Override
    void finish(boolean hasHeaderRow) {
        if (hasHeaderRow) {
            sheet.createFreezePane(0, 1)  // Freeze the header row
            addAutoFilter()
        }
        columnWidths.applyTo(sheet)

        int firstDataRow = hasHeaderRow ? 1 : 0
        fitRowHeights(firstDataRow)
        addRowBanding(firstDataRow)
    }

    /**
     * Tracks the width of the column if the given style always produces values of the same width (such as dates).
     *
     * @return true if the width was tracked, false if the width depends on the cell value.
     */
    private boolean trackFixedWidth(int column, CellStyle style) {
        Integer fixedChars = cellStyles.getFixedDisplayChars(style)
        if (fixedChars == null) {
            return false
        }
        columnWidths.trackDataWidth(column, fixedChars)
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
            truncatedColumns[column] = columnWidths.isTruncated(column)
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
                cell.setCellStyle(cellStyles.getDerivedStyle(cell.cellStyle, CellStyleOverrides.ALIGN_TOP))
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
                lineCount = Math.max(lineCount, columnWidths.estimateWrappedLineCount(column, text))
            }
        }
        return lineCount
    }

    private CellStyle getHeaderStyle() {
        if (headerStyle == null) {
            Font headerFont = workbook.createFont()
            headerFont.setBold(true)

            CellStyle boldStyle = workbook.createCellStyle()
            boldStyle.setFont(headerFont)
            headerStyle = cellStyles.getDerivedStyle(boldStyle, CellStyleOverrides.TABLE_BORDERS)
        }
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
        short color = cellStyles.bandedRowColorIndex
        PatternFormatting fill = rule.createPatternFormatting()
        fill.setFillPattern(PatternFormatting.SOLID_FOREGROUND)
        fill.setFillForegroundColor(color)
        fill.setFillBackgroundColor(color)

        CellRangeAddress dataRange = new CellRangeAddress(firstDataRow, sheet.lastRowNum, 0, columnCount - 1)
        conditionalFormatting.addConditionalFormatting([dataRange] as CellRangeAddress[], rule)
    }
}
