package org.pih.warehouse.exporter

import org.apache.poi.hssf.usermodel.HSSFWorkbook
import org.apache.poi.ss.usermodel.Sheet
import org.apache.poi.ss.usermodel.Workbook
import spock.lang.Specification
import spock.lang.Unroll

@Unroll
class ExcelColumnWidthsSpec extends Specification {

    void "measureText measures a #scenario"() {
        expect:
        assert ExcelColumnWidthCalculator.measureText(text) == expectedWidth

        where:
        scenario                                  | text          || expectedWidth
        "null value"                              | null          || 0d
        "empty value"                             | ""            || 0d
        "number (digits are the unit of width)"   | "0123456789"  || 10d
        "multi-line value as its longest line"    | "00\n0000\n0" || 4d
    }

    void "measureText measures characters by their width in the default font"() {
        expect: "narrow characters are narrower than digits, which are narrower than wide characters"
        assert ExcelColumnWidthCalculator.measureText("iiii") < ExcelColumnWidthCalculator.measureText("0000")
        assert ExcelColumnWidthCalculator.measureText("0000") < ExcelColumnWidthCalculator.measureText("WWWW")

        and: "upper case text is wider than lower case text"
        assert ExcelColumnWidthCalculator.measureText("abcdef") < ExcelColumnWidthCalculator.measureText("ABCDEF")

        and: "CJK characters are roughly twice as wide as digits"
        assert ExcelColumnWidthCalculator.measureText("测试") == 3.6d  // WIDE_CHAR_WIDTH (1.8d) * 2
    }

    // This is a real world example that I encountered that ends up being right near our 75 char line size limit.
    void "measureText accounts for text being displayed wider than the font's proportions"() {
        given: "a value that is ~72.2 digits wide but displays as a bit over 76 digits wide"
        String text = "Rapid test, S/P/WB, Hepatitis B antigen (HbsAg WB), SD Bioline, 1 test (Abbott 01FK10W)"

        when:
        double width = ExcelColumnWidthCalculator.measureText(text)

        then:
        assert width >= 76d
        assert width <= 77d
    }

    void "estimateWrappedLineCount counts #expectedLines lines for #scenario"() {
        given: "a column that is 10 digits wide"
        ExcelColumnWidthCalculator widths = new ExcelColumnWidthCalculator(1)
        widths.trackHeader(0, "0" * 10, false, false)

        expect:
        assert widths.estimateWrappedLineCount(0, text) == expectedLines

        where:
        scenario                                    | text                          || expectedLines
        "an empty value"                            | ""                            || 1
        "a value that fits"                         | "0000 0000"                   || 1
        "words that wrap at spaces"                 | "0000 0000 0000"              || 2
        "a single word that is too long to fit"     | "0" * 25                      || 3
        "a long word that starts on a new line"     | "00 " + "0" * 15              || 3
        "line breaks"                               | "0000\n0000\n0000"            || 3
        // 19.8 wide (thinner than 2 lines), but there's no way to break it up into two lines
        "a long word whose lines can't be filled"   | "0" * 9 + "W" + "0" * 9       || 3
    }

    void "applyTo caps wide columns and isTruncated reports them"() {
        given:
        ExcelColumnWidthCalculator widths = new ExcelColumnWidthCalculator(3)
        // Header smaller than data
        widths.trackHeader(0, "Short", false, false)
        widths.trackData(0, "0" * 100)
        // Header bigger than data
        widths.trackHeader(1, "0" * 100, false, false)
        widths.trackData(1, "0" * 60)

        and:
        Workbook workbook = new HSSFWorkbook()
        Sheet sheet = workbook.createSheet()

        when:
        widths.applyTo(sheet)

        then: "long values are capped (and need wrapping)"
        assert sheet.getColumnWidth(0) / 256d == 77d  // 77 == MAX_DATA_WIDTH (75) + PADDING (2)
        assert widths.isTruncated(0)

        and: "long headers are never capped, and values that fit within the header don't need wrapping"
        assert sheet.getColumnWidth(1) / 256d == 102d  // 102 == 100 characters + PADDING (2)
        assert !widths.isTruncated(1)

        cleanup:
        workbook?.close()
    }
}
