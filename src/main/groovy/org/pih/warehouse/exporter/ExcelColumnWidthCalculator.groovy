package org.pih.warehouse.exporter

import groovy.transform.CompileStatic
import org.apache.poi.ss.formula.eval.BoolEval
import org.apache.poi.ss.usermodel.Sheet

/**
 * Tracks the widest cell value in each column of an Excel sheet so that we can accurately size the columns
 * to fit all their content.
 *
 * We don't use {@link Sheet#autoSizeColumn} because it is slow (roughly 300 ms per column per 10k rows). Instead,
 * we estimate the width of each character using the proportions of Excel's default font (see FONT_CHAR_WIDTHS). This
 * approach is roughly 50 times faster.
 *
 * Throughout this file we reference characters by their integer char representations instead of their string
 * (ie 0x7E instead of '~'). This avoids "X as char" conversions, which made this flow ~10x slower since we do these
 * comparison checks for every single character in the sheet (which is also why the class is statically compiled).
 */
@CompileStatic
class ExcelColumnWidthCalculator {

    /**
     * POI's Sheet.setColumnWidth takes widths in 1/256ths of a char unit, so this converts char units to POI units.
     */
    private static final int WIDTH_UNITS_PER_CHAR = 256

    /**
     * The max number of chars wide that Excel allows a column to be.
     */
    private static final double MAX_EXCEL_WIDTH = 255d

    /**
     * The max number of chars wide that we allow a column to be.
     */
    private static final double MAX_DATA_WIDTH = 75d

    /**
     * The amount of chars worth of padding to add to all cell widths to account for imprecision in our estimates.
     */
    private static final double PADDING = 2d

    /**
     * The percentage wider that we assume bold text to be compared to regular text.
     */
    private static final double BOLD_WIDTH_FACTOR = 1.1d

    /**
     * The amount of char widths that the auto-filter dropdown takes up.
     */
    private static final double FILTER_BUTTON_WIDTH = 3d

    /**
     * By default, Excel's "general number format" displays 11 characters max for numbers, rounding the number to fit.
     */
    private static final int MAX_GENERAL_NUMBER_CHARS = 11

    /**
     * The width of each printable ASCII character in relation to the size of the "0" character (which is how Excel
     * measures column widths). These are constructed using Arial, the default font for .xls files.
     *
     * These are the font's design proportions, which don't quite match how the text is displayed on screen.
     * Use RENDERED_CHAR_WIDTHS (which corrects for this) when measuring text.
     */
    private static final double[] FONT_CHAR_WIDTHS = [
            0.50d, 0.50d, 0.64d, 1.00d, 1.00d, 1.60d, 1.20d, 0.34d,  // ' !"#$%&''
            0.60d, 0.60d, 0.70d, 1.05d, 0.50d, 0.60d, 0.50d, 0.50d,  // '()*+,-./'
            1.00d, 1.00d, 1.00d, 1.00d, 1.00d, 1.00d, 1.00d, 1.00d,  // '01234567'
            1.00d, 1.00d, 0.50d, 0.50d, 1.05d, 1.05d, 1.05d, 1.00d,  // '89:;<=>?'
            1.83d, 1.20d, 1.20d, 1.30d, 1.30d, 1.20d, 1.10d, 1.40d,  // '@ABCDEFG'
            1.30d, 0.50d, 0.90d, 1.20d, 1.00d, 1.50d, 1.30d, 1.40d,  // 'HIJKLMNO'
            1.20d, 1.40d, 1.30d, 1.20d, 1.10d, 1.30d, 1.20d, 1.70d,  // 'PQRSTUVW'
            1.20d, 1.20d, 1.10d, 0.50d, 0.50d, 0.50d, 0.84d, 1.00d,  // 'XYZ[\]^_'
            0.60d, 1.00d, 1.00d, 0.90d, 1.00d, 1.00d, 0.50d, 1.00d,  // '`abcdefg'
            1.00d, 0.40d, 0.40d, 0.90d, 0.40d, 1.50d, 1.00d, 1.00d,  // 'hijklmno'
            1.00d, 1.00d, 0.60d, 0.90d, 0.50d, 1.00d, 0.90d, 1.30d,  // 'pqrstuvw'
            0.90d, 0.90d, 0.90d, 0.60d, 0.47d, 0.60d, 1.05d,         // 'xyz{|}~'
    ] as double[]
    private static final int FIRST_ASCII_CHAR = 0x20  // ' '
    private static final int LAST_ASCII_CHAR = 0x7E   // '~'
    private static final int FIRST_DIGIT_CHAR = 0x30  // '0'
    private static final int LAST_DIGIT_CHAR = 0x39   // '9'
    private static final int NEWLINE = 0x0A           // '\n'

    /**
     * How much wider text is displayed on screen than the font's proportions (FONT_CHAR_WIDTHS) suggest.
     *
     * Excel draws characters with a whole number of pixels. At the default size, the "0" character (the unit of
     * column width) is ~7.4 pixels, but is drawn as 7 pixels, while other characters round to the nearest pixel.
     * Narrow characters (" ", ".", "i", ...) round up by a large fraction of their width. This means that text
     * ends up ~4-6% wider (relative to "0") than the font's proportions suggest.
     */
    private static final double RENDERING_FACTOR = 1.06d

    /**
     * FONT_CHAR_WIDTHS, corrected for how the characters are displayed on screen (see RENDERING_FACTOR).
     */
    private static final double[] RENDERED_CHAR_WIDTHS = computeRenderedCharWidths()
    private static final double SPACE_WIDTH = RENDERED_CHAR_WIDTHS[0]

    /**
     * Most "square" characters (Chinese, Japanese...) are just under twice as wide as the '0' character.
     * This is far from a perfect assumption, but there are far too many characters to list individually.
     */
    private static final double WIDE_CHAR_WIDTH = 1.8d

    /**
     * For all other non-ASCII, non-wide characters we broadly assume that they're slightly larger than the '0'
     * character. This is far from a perfect assumption, but there are far too many characters to list individually.
     */
    private static final double OTHER_CHAR_WIDTH = 1.1d

    private final double[] headerWidths
    private final double[] dataWidths

    ExcelColumnWidthCalculator(int columnCount) {
        headerWidths = new double[columnCount]
        dataWidths = new double[columnCount]
    }

    /**
     * Records the width of the header cell of the given column. The header is always fully displayed,
     * so its width is the minimum width of the column.
     */
    void trackHeader(int column, String headerText, boolean isBold, boolean hasFilterButton) {
        double width = measureText(headerText) * (isBold ? BOLD_WIDTH_FACTOR : 1d) +
                (hasFilterButton ? FILTER_BUTTON_WIDTH : 0d)
        headerWidths[column] = Math.max(headerWidths[column], width)
    }

    /**
     * Records any relevant information (such as column width) about a data cell of the given column.
     *
     * @param excelCellValue The value that was given to POI to write to the cell.
     */
    void trackData(int column, Object excelCellValue) {
        trackDataWidth(column, measureValue(excelCellValue))
    }

    /**
     * Records the width of a data cell of the given column when its width is already known.
     */
    void trackDataWidth(int column, double width) {
        dataWidths[column] = Math.max(dataWidths[column], width)
    }

    /**
     * @return true if the column contains values that are wider than the column, meaning that the values will
     *         overflow the column unless they are wrapped.
     */
    boolean isTruncated(int column) {
        return dataWidths[column] > getContentWidth(column)
    }

    /**
     * @return The estimated number of lines that the given text takes up when it is wrapped within the given column.
     */
    int estimateWrappedLineCount(int column, String text) {
        if (!text) {
            return 1
        }
        double width = getContentWidth(column)
        int lines = 0
        for (String paragraph : text.split('\n', -1)) {
            lines += countWrappedLines(paragraph, width)
        }
        return lines
    }

    /**
     * Sets the width of each column in the sheet to fit its contents.
     */
    void applyTo(Sheet sheet) {
        for (int i = 0; i < headerWidths.length; i++) {
            double width = Math.min(getContentWidth(i) + PADDING, MAX_EXCEL_WIDTH)
            sheet.setColumnWidth(i, (int) Math.ceil(width * WIDTH_UNITS_PER_CHAR))
        }
    }

    /**
     * @return The width available to the column's content (so excluding padding).
     */
    private double getContentWidth(int column) {
        return Math.max(headerWidths[column], Math.min(dataWidths[column], MAX_DATA_WIDTH))
    }

    /**
     * Simulates how Excel wraps a line of text: it breaks the line at spaces, and only breaks within a word
     * if the word is too long to fit on a line by itself.
     */
    private static int countWrappedLines(String line, double width) {
        int lines = 1
        double currentLineWidth = 0d
        for (String word : line.split(' ')) {
            double wordWidth = measureText(word)

            // The whole word is longer than one line, so it starts a new line and is broken across multiple.
            // Excel can only break between characters, so we fill each line one character at a time to determine
            // where the breaks are.
            if (wordWidth > width) {
                if (currentLineWidth > 0d) {
                    lines++
                }
                currentLineWidth = 0d
                for (int i = 0; i < word.length(); i++) {
                    double charWidth = measureChar(word.charAt(i))

                    // This char doesn't fit on the current line, so it starts a new one.
                    if (currentLineWidth > 0d && currentLineWidth + charWidth > width) {
                        lines++
                        currentLineWidth = 0d
                    }

                    currentLineWidth += charWidth
                }
                continue
            }

            // The word doesn't fit on the current line, so it starts a new one.
            if (currentLineWidth > 0d && currentLineWidth + SPACE_WIDTH + wordWidth > width) {
                lines++
                currentLineWidth = 0d
            }

            currentLineWidth += currentLineWidth > 0d ? SPACE_WIDTH + wordWidth : wordWidth
        }
        return lines
    }

    private static double measureValue(Object excelCellValue) {
        switch (excelCellValue) {
            case null:
                return 0d
            case String:
                return measureText(excelCellValue as String)
            case Boolean:
                return measureText(BoolEval.valueOf(excelCellValue as Boolean).stringValue)
            case Number:
                return measureText(toGeneralNumberFormat(excelCellValue as Number))
            default:
                return measureText(excelCellValue.toString())
        }
    }

    /**
     * @return Approximately how Excel displays the number using its default "General" format.
     */
    private static String toGeneralNumberFormat(Number number) {
        if (number instanceof Double && !Double.isFinite(number as Double)) {
            return "0" * MAX_GENERAL_NUMBER_CHARS
        }
        String plainNumber = new BigDecimal(number.toString()).stripTrailingZeros().toPlainString()
        return plainNumber.length() > MAX_GENERAL_NUMBER_CHARS ?
                plainNumber.substring(0, MAX_GENERAL_NUMBER_CHARS) :
                plainNumber
    }

    /**
     * @return The estimated width of the longest line of the given text.
     */
    static double measureText(String text) {
        if (!text) {
            return 0d
        }

        double longestLine = 0d
        double currentLine = 0d
        for (int i = 0; i < text.length(); i++) {
            char c = text.charAt(i)
            if ((int) c == NEWLINE) {
                longestLine = Math.max(longestLine, currentLine)
                currentLine = 0d
                continue
            }
            currentLine += measureChar(c)
        }
        return Math.max(longestLine, currentLine)
    }

    private static double measureChar(char c) {
        int codePoint = (int) c
        if (codePoint >= FIRST_ASCII_CHAR && codePoint <= LAST_ASCII_CHAR) {
            return RENDERED_CHAR_WIDTHS[codePoint - FIRST_ASCII_CHAR]
        }
        return isWideChar(c) ? WIDE_CHAR_WIDTH : OTHER_CHAR_WIDTH
    }

    private static double[] computeRenderedCharWidths() {
        double[] widths = new double[FONT_CHAR_WIDTHS.length]
        for (int i = 0; i < widths.length; i++) {
            int codePoint = i + FIRST_ASCII_CHAR

            // Digits don't need to be scaled since they are exactly 1 unit of width wide.
            boolean isDigit = codePoint >= FIRST_DIGIT_CHAR && codePoint <= LAST_DIGIT_CHAR
            widths[i] = isDigit ? FONT_CHAR_WIDTHS[i] : FONT_CHAR_WIDTHS[i] * RENDERING_FACTOR
        }
        return widths
    }

    /**
     * @return true if the character is from a script that is displayed with roughly square (wide) characters.
     */
    private static boolean isWideChar(char c) {
        int codePoint = (int) c
        return (codePoint >= 0x1100 && codePoint <= 0x115F) ||   // Hangul Jamo
                (codePoint >= 0x2E80 && codePoint <= 0xA4CF) ||  // CJK, Hiragana, Katakana, Yi, ...
                (codePoint >= 0xAC00 && codePoint <= 0xD7A3) ||  // Hangul syllables
                (codePoint >= 0xF900 && codePoint <= 0xFAFF) ||  // CJK compatibility ideographs
                (codePoint >= 0xFF00 && codePoint <= 0xFF60)     // Fullwidth forms
    }
}
