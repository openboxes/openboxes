package org.pih.warehouse.exporter

import org.apache.commons.collections4.map.MultiKeyMap
import org.apache.poi.ss.usermodel.BorderStyle
import org.apache.poi.ss.usermodel.CellStyle
import org.apache.poi.ss.usermodel.IndexedColors
import org.apache.poi.ss.usermodel.Workbook

/**
 * Holds the configuration for styling the individual cells of an Excel file.
 *
 * Cell styles are always associated with a workbook (they cannot exist in isolation) so we can't make them static.
 */
class ExcelCellStyles {

    // We standardize on ISO strings for dates, so that they display the same for every user regardless
    // of their timezone, locale, or the configuration of their Excel install.
    //
    // CSV exports use the same patterns (see the getCsvFormatter implementations), since CSVs are often opened in
    // Excel. If you change these, change those as well. Note that Excel can't store timezones, so datetimes are
    // written in the user's timezone (see ExcelWriter), which is also what imports assume.
    //
    // NOTE: These are Excel number format codes, NOT Java DateTimeFormatter patterns. In Excel, "mm" means month
    //       unless it directly follows "hh" or precedes "ss", in which case it means minutes.
    private static final String DATE_FORMAT = "yyyy-mm-dd"
    private static final String DATE_TIME_FORMAT = "yyyy-mm-dd hh:mm:ss"

    /**
     * Excel's built-in "Text" format. Cells with this format keep whatever the user types into them as-is, so if\
     * a user edits a value like "00123", Excel won't convert it to the number 123 and drop the leading zeroes.
     */
    private static final String TEXT_FORMAT = "@"

    /**
     * The background colour of every second row when styling a table of data as "banded rows".
     */
    private static final IndexedColors BANDED_ROW_COLOR = IndexedColors.LIGHT_TURQUOISE

    /**
     * The colour of the borders around the cells of a table. Excel doesn't print gridlines by default,
     * nor draw them over cells that have a background colour (such as banded rows), so we draw our own.
     */
    private static final IndexedColors TABLE_BORDER_COLOR = IndexedColors.BLACK

    private final Workbook workbook

    // The cell styles are cached as fields so that we only need to construct them once per export.
    private CellStyle dateStyle
    private CellStyle dateTimeStyle
    private CellStyle textStyle

    /**
     * A cache of cell styles that are copies of other styles with overrides applied (see getDerivedStyle).
     *
     * Keyed on:
     * - Short: the index of the base style that the derived style copies (null for no base style)
     * - CellStyleOverrides: the overrides applied to the copy
     */
    private final MultiKeyMap<Object, CellStyle> derivedStyles = new MultiKeyMap<>()

    ExcelCellStyles(Workbook workbook) {
        this.workbook = workbook
    }

    /**
     * Fetches the {@link CellStyle} to use for cells of the given type.
     *
     * @return The style to apply to the cell, or null if the cell doesn't need styling
     */
    CellStyle getStyle(ExcelCellType type) {
        switch (type) {
            case ExcelCellType.TEXT:
                return getTextStyle()
            case ExcelCellType.DATE:
                return getDateStyle()
            case ExcelCellType.DATE_TIME:
                return getDateTimeStyle()
            default:
                // Numbers and booleans are written as their native Excel types, which display fine with no styling.
                return null
        }
    }

    private CellStyle getTextStyle() {
        if (textStyle == null) {
            textStyle = createStyle(TEXT_FORMAT)
        }
        return textStyle
    }

    /**
     * Builds/fetches a copy of the given style with the given overrides applied. The resulting style
     * is cached, so cells that need the same overrides to the same style will share a single style.
     *
     * @param baseStyle The style to copy. If null, the copy is otherwise unstyled.
     * @param overrides The changes to apply to the copy
     */
    CellStyle getDerivedStyle(CellStyle baseStyle, CellStyleOverrides overrides) {
        CellStyle derivedStyle = derivedStyles.get(baseStyle?.index, overrides)
        if (derivedStyle != null) {
            return derivedStyle
        }

        derivedStyle = workbook.createCellStyle()
        if (baseStyle != null) {
            derivedStyle.cloneStyleFrom(baseStyle)
        }
        applyOverrides(derivedStyle, overrides)

        derivedStyles.put(baseStyle?.index, overrides, derivedStyle)
        return derivedStyle
    }

    private void applyOverrides(CellStyle style, CellStyleOverrides overrides) {
        if (overrides.wrapText != null) {
            style.setWrapText(overrides.wrapText)
        }
        if (overrides.verticalAlignment != null) {
            style.setVerticalAlignment(overrides.verticalAlignment)
        }
        if (overrides.tableBorders != null) {
            setTableBorders(style, overrides.tableBorders)
        }
    }

    private void setTableBorders(CellStyle style, boolean enabled) {
        BorderStyle borderStyle = enabled ? BorderStyle.THIN : BorderStyle.NONE
        style.setBorderTop(borderStyle)
        style.setBorderBottom(borderStyle)
        style.setBorderLeft(borderStyle)
        style.setBorderRight(borderStyle)

        short borderColor = enabled ? TABLE_BORDER_COLOR.index : IndexedColors.AUTOMATIC.index
        style.setTopBorderColor(borderColor)
        style.setBottomBorderColor(borderColor)
        style.setLeftBorderColor(borderColor)
        style.setRightBorderColor(borderColor)
    }

    /**
     * @return The index of the colour to use for the background of banded (alternating) rows.
     */
    short getBandedRowColorIndex() {
        return BANDED_ROW_COLOR.index
    }

    /**
     * @return If the cell values have a fixed character width, return it. Else return null
     *         if the width depends on the cell value.
     */
    Integer getFixedDisplayChars(CellStyle style) {
        if (style == null) {
            return null
        }
        // Our dates and datetimes produce a value with the same number of characters as the format itself.
        // Ex: "yyyy-mm-dd" -> "2000-01-01"
        if (style.is(dateStyle)) {
            return DATE_FORMAT.length()  // 10 chars
        }
        if (style.is(dateTimeStyle)) {
            return DATE_TIME_FORMAT.length()  // 19 chars
        }
        return null
    }

    private CellStyle getDateStyle() {
        if (dateStyle == null) {
            dateStyle = createStyle(DATE_FORMAT)
        }
        return dateStyle
    }

    private CellStyle getDateTimeStyle() {
        if (dateTimeStyle == null) {
            dateTimeStyle = createStyle(DATE_TIME_FORMAT)
        }
        return dateTimeStyle
    }

    private CellStyle createStyle(String dataFormat) {
        CellStyle style = workbook.createCellStyle()
        style.setDataFormat(workbook.creationHelper.createDataFormat().getFormat(dataFormat))
        return style
    }
}
