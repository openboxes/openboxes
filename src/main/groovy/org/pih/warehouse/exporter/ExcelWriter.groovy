package org.pih.warehouse.exporter

import java.time.Instant
import java.time.LocalDate
import java.time.ZoneId
import java.time.ZoneOffset
import java.time.ZonedDateTime
import org.apache.commons.lang.StringUtils
import org.apache.poi.hssf.usermodel.HSSFWorkbook
import org.apache.poi.ss.usermodel.Cell
import org.apache.poi.ss.usermodel.Row
import org.apache.poi.ss.usermodel.Sheet
import org.apache.poi.ss.usermodel.Workbook
import org.apache.poi.xssf.usermodel.XSSFWorkbook
import org.springframework.context.ApplicationContext
import org.springframework.context.annotation.Lazy
import org.springframework.stereotype.Component

import org.pih.warehouse.core.ConfigService
import org.pih.warehouse.core.date.ZonedDateTimeParser
import org.pih.warehouse.core.formatter.DefaultTypeFormatter
import org.pih.warehouse.core.formatter.Formatter
import org.pih.warehouse.core.http.ContentType
import org.pih.warehouse.core.localization.MessageLocalizer
import org.pih.warehouse.core.parser.DoubleParser
import org.pih.warehouse.core.session.SessionManager

/**
 * For converting objects into an Excel file.
 */
@Component
class ExcelWriter extends BulkDataWriter<Workbook, ExcelWriterConfig> {

    final DoubleParser doubleParser
    final SessionManager sessionManager
    final ConfigService configService
    final ExcelStyleConfigResolver styleConfigResolver

    // The component resolver is annotated with @Lazy because it wires in the writers, creating a circular dependency.
    // Fortunately the writer doesn't immediately use the component resolver so we can simply delay fetching it.
    ExcelWriter(final ApplicationContext context,
                @Lazy final BulkDataExportComponentResolver componentResolver,
                final DefaultTypeFormatter defaultTypeFormatter,
                final DoubleParser doubleParser,
                final MessageLocalizer messageLocalizer,
                final SessionManager sessionManager,
                final ConfigService configService,
                final ExcelStyleConfigResolver styleConfigResolver) {
        super(context, componentResolver, defaultTypeFormatter, messageLocalizer)
        this.doubleParser = doubleParser
        this.sessionManager = sessionManager
        this.configService = configService
        this.styleConfigResolver = styleConfigResolver
    }

    @Override
    List<ContentType> getSupportedContentTypes() {
        // TODO: Add ContentType.XLSX back in here once we remove the Grails plugin and can resolve the dependency
        //       hell around POI. We need to either upgrade to the latest POI or bring in the poi-ooxml dependency.
        return [ContentType.XLS]
    }

    @Override
    def getEmptyCellValue() {
        // Excel will ignore nulls so we need to set a non-null cell value to create a blank field.
        return ''
    }

    @Override
    BulkDataWriterResult<Workbook> doWrite(List<Map<String, Object>> rowsToWrite,
                                           ContentType contentType,
                                           ExcelWriterConfig config) {
        Workbook workbook = null
        try {
            workbook = getWorkbook(contentType)
            String sheetName = getSheetName(config.sheetName)
            Sheet sheet = workbook.createSheet(sheetName)

            List<BulkDataWriterFieldConfig> fieldConfigsOrdered = getOrderedFieldConfigs(rowsToWrite, config)

            ExcelStyleConfig styleConfig = styleConfigResolver.getConfig(config.excelStyle)
            ExcelSheetStyler styler = new ExcelSheetStyler(sheet, fieldConfigsOrdered.size(), styleConfig)

            // Datetimes are written in the timezone of the requesting user. This mirrors how dates are bound on import.
            ZoneId timezone = sessionManager.timezone.toZoneId()

            initColumns(rowsToWrite, fieldConfigsOrdered, styler, timezone)
            writeHeaderRow(rowsToWrite, config, sheet, styler)
            writeDataRows(rowsToWrite, fieldConfigsOrdered, config, sheet, styler, timezone)
            styler.finish(config.addHeaderRow)

            return new ExcelWriterResult(result: workbook)

        } catch (Exception e) {
            // If we fail to create the workbook, close it to preserve memory. We don't close it if no exception
            // is thrown because the caller still needs to use the workbook. We expect them to close it themselves.
            workbook?.close()
            throw e
        }
    }

    private String getSheetName(String sheetNameOverride) {
        return StringUtils.isBlank(sheetNameOverride) ?
                configService.getProperty("openboxes.export.defaultSheetName") :
                sheetNameOverride
    }

    private Workbook getWorkbook(ContentType contentType) {
        return contentType == ContentType.XLSX ? new XSSFWorkbook() : new HSSFWorkbook()
    }

    /**
     * Gives the styler a sample value from each column so that it can style the column as a whole.
     */
    private void initColumns(List<Map<String, Object>> rowsToWrite,
                             List<BulkDataWriterFieldConfig> fieldConfigsOrdered,
                             ExcelSheetStyler styler,
                             ZoneId timezone) {
        for (int i = 0; i < fieldConfigsOrdered.size(); i++) {
            BulkDataWriterFieldConfig fieldConfig = fieldConfigsOrdered.get(i)

            // Find the first non-blank value for each field.
            Object firstValue = rowsToWrite?.findResult { it.get(fieldConfig.fieldName) }

            // Then convert the value to an Excel cell value so that we can determine the style to use
            // for all cells in that column (we assume all cells of a column are styled the same).
            ExcelCellValue sampleValue = toExcelCellValue(firstValue, fieldConfig, timezone)

            styler.initColumn(i, fieldConfig, sampleValue)
        }
    }

    private void writeHeaderRow(List<Map<String, Object>> rowsToWrite,
                                ExcelWriterConfig config,
                                Sheet sheet,
                                ExcelSheetStyler styler) {
        if (!config.addHeaderRow) {
            return
        }

        List<String> headerRow = buildHeaderRow(rowsToWrite, config)
        Row excelRow = sheet.createRow(0)
        for (int i = 0; i < headerRow.size(); i++) {
            String headerValue = formatCellValue(headerRow.get(i), null) as String
            Cell cell = excelRow.createCell(i)
            cell.setCellValue(headerValue)

            styler.styleHeaderCell(cell, headerValue)
        }
    }

    private void writeDataRows(List<Map<String, Object>> rowsToWrite,
                               List<BulkDataWriterFieldConfig> fieldConfigsOrdered,
                               ExcelWriterConfig config,
                               Sheet sheet,
                               ExcelSheetStyler styler,
                               ZoneId timezone) {
        if (!rowsToWrite) {
            return
        }

        int rowOffset = config.addHeaderRow ? 1 : 0
        for (int i = 0; i < rowsToWrite.size(); i++) {
            writeRow(i + rowOffset, rowsToWrite.get(i), sheet, fieldConfigsOrdered, styler, timezone)
        }
    }

    private Row writeRow(int rowIndex,
                         Map<String, Object> rowToWrite,
                         Sheet sheet,
                         List<BulkDataWriterFieldConfig> fieldConfigsOrdered,
                         ExcelSheetStyler styler,
                         ZoneId timezone) {

        Row excelRow = sheet.createRow(rowIndex)
        for (int i = 0; i < fieldConfigsOrdered.size(); i++) {
            BulkDataWriterFieldConfig fieldConfig = fieldConfigsOrdered.get(i)
            Object cellValue = rowToWrite.get(fieldConfig.fieldName)

            ExcelCellValue excelCellValue = toExcelCellValue(cellValue, fieldConfig, timezone)

            Cell cell = excelRow.createCell(i)
            cell.setCellValue(excelCellValue.value)

            styler.styleDataCell(cell, excelCellValue)
        }
        return excelRow
    }

    /**
     * Converts a value into a form that POI can write to a cell, and determines the type of the resulting cell
     * (which determines how the cell is styled).
     */
    private ExcelCellValue toExcelCellValue(Object cellValue, BulkDataWriterFieldConfig config, ZoneId timezone) {
        if (cellValue == null) {
            return new ExcelCellValue(emptyCellValue, ExcelCellType.BLANK)
        }

        // If the config contains a specific Formatter to use for the field, use it.
        if (config?.formatter != null) {
            Formatter formatter = context.getBean(config.formatter)
            return new ExcelCellValue(formatter.format(cellValue, config.formatterContext), ExcelCellType.TEXT)
        }

        // Convert ambiguous types to an unambiguous type so that we know how to write and style them. For example,
        // we convert a java.util.Date to either a LocalDate or Instant depending on whether it is a date-only or a
        // datetime, since we style them differently in Excel.
        Object value = normalizeValue(cellValue, config)

        switch (value) {
            // POI has some accepted types that it can automatically map to their associated types in Excel.
            case Number:
                return new ExcelCellValue(doubleParser.parse(value), ExcelCellType.NUMBER)
            case Boolean:
                return new ExcelCellValue(value, ExcelCellType.BOOLEAN)

            // POI only supports java.time in version 5.0+. Our version of POI can handle java.util.Date, but it
            // converts the resulting string to the server's timezone. We want the cell to display in the user's local
            // timezone (which is what import does). We can't just format to a string because the field needs to be
            // formatted as an Excel date. If we instead give POI a Calendar, it pulls the date + time straight out of
            // the object without converting timezone. Once we upgrade to POI 5.0, this logic can be simplified.
            case LocalDate:
                // GregorianCalendar needs a ZonedDateTime. Since LocalDate has no time component, calling atStartOfDay
                // will always result in midnight in the given timezone. POI ignores the timezone, and the time will get
                // stripped off when we format the field to a string, so we can pick any non-changing timezone here.
                return new ExcelCellValue(
                        GregorianCalendar.from(value.atStartOfDay(ZoneOffset.UTC)),
                        ExcelCellType.DATE)
            case Instant:
                return new ExcelCellValue(
                        GregorianCalendar.from(ZonedDateTimeParser.asZonedDateTime(value, timezone)),
                        ExcelCellType.DATE_TIME)
            case ZonedDateTime:
                return new ExcelCellValue(
                        GregorianCalendar.from(value.withZoneSameInstant(timezone)),
                        ExcelCellType.DATE_TIME)

            // For all other types, simply use the default formatting behaviour (which always produces a String).
            // java.util.Date never reaches here. It is converted to a LocalDate or Instant by normalizeValue.
            default:
                return new ExcelCellValue(formatCellValue(value, config), ExcelCellType.TEXT)
        }
    }
}
