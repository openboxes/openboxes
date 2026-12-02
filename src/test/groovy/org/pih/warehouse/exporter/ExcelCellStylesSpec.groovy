package org.pih.warehouse.exporter

import org.apache.poi.hssf.usermodel.HSSFWorkbook
import org.apache.poi.ss.usermodel.BorderStyle
import org.apache.poi.ss.usermodel.CellStyle
import org.apache.poi.ss.usermodel.VerticalAlignment
import org.apache.poi.ss.usermodel.Workbook
import spock.lang.Specification

class ExcelCellStylesSpec extends Specification {

    Workbook workbook = new HSSFWorkbook()
    ExcelCellStyles cellStyles = new ExcelCellStyles(workbook)

    void cleanup() {
        workbook.close()
    }

    void "getDerivedStyle applies every override"() {
        when:
        CellStyle style = cellStyles.getDerivedStyle(null, new CellStyleOverrides(
                wrapText: true,
                verticalAlignment: VerticalAlignment.TOP,
                tableBorders: true,
        ))

        then:
        assert style.wrapText
        assert style.verticalAlignmentEnum == VerticalAlignment.TOP
        assert style.borderTopEnum == BorderStyle.THIN
        assert style.borderBottomEnum == BorderStyle.THIN
        assert style.borderLeftEnum == BorderStyle.THIN
        assert style.borderRightEnum == BorderStyle.THIN
    }

    void "getDerivedStyle keeps the original style's settings when not overwritten"() {
        given:
        CellStyle originalStyle = cellStyles.getStyle(ExcelCellType.TEXT)
        boolean textStyleWrapText = originalStyle.wrapText
        VerticalAlignment textStyleAlignment = originalStyle.verticalAlignmentEnum
        String textStyleDataFormat = originalStyle.dataFormatString

        when:
        CellStyle overridingStyle = cellStyles.getDerivedStyle(originalStyle, CellStyleOverrides.WRAP_TEXT)

        then: "overrides are applied"
        assert overridingStyle.wrapText

        and: "unchanged settings are taken from the original"
        assert overridingStyle.dataFormatString == textStyleDataFormat
        assert overridingStyle.verticalAlignmentEnum == textStyleAlignment

        and: "the original style is not modified"
        assert originalStyle.wrapText == textStyleWrapText
        assert originalStyle.dataFormatString == textStyleDataFormat
        assert originalStyle.verticalAlignmentEnum == VerticalAlignment.BOTTOM
    }

    void "getDerivedStyle reuses style overrides when the same overrides are specified"() {
        given:
        CellStyle originalStyle = cellStyles.getStyle(ExcelCellType.TEXT)
        CellStyle overridingStyle = cellStyles.getDerivedStyle(originalStyle, CellStyleOverrides.WRAP_TEXT)

        expect: "a separate but equal overrides instance reuses the existing derived style"
        assert cellStyles.getDerivedStyle(originalStyle, CellStyleOverrides.WRAP_TEXT).is(overridingStyle)

        and: "different overrides or base styles create a new derived style"
        assert !cellStyles.getDerivedStyle(originalStyle, CellStyleOverrides.ALIGN_TOP).is(overridingStyle)
        assert !cellStyles.getDerivedStyle(null, CellStyleOverrides.WRAP_TEXT).is(overridingStyle)
    }
}
