package org.pih.warehouse.report

import java.time.LocalDate

import org.springframework.transaction.PlatformTransactionManager
import org.springframework.transaction.support.SimpleTransactionStatus
import spock.lang.Specification
import spock.lang.Unroll

class StockoutRebuildSpec extends Specification {

    private static class RecordingReportService extends ReportService {
        List<String> days = []

        @Override
        void buildStockoutFact(Date date) {
            days << date.format('yyyy-MM-dd')
        }
    }

    @Unroll
    void "rebuild visits the 30 days before #today #time with #delay ms between clock reads"() {
        given:
        def service = new RecordingReportService()
        service.transactionManager = Stub(PlatformTransactionManager) {
            getTransaction(_) >> new SimpleTransactionStatus()
        }
        Date first = Date.parse('yyyy-MM-dd HH:mm:ss.SSS', today + ' ' + time)
        Date second = new Date(first.time + delay)
        GroovySpy(Date, global: true)
        new Date() >>> [first, second]

        when:
        service.buildStockoutFact()

        then:
        LocalDate start = LocalDate.parse(today).minusDays(30)
        service.days == (0..<30).collect { start.plusDays(it).toString() }

        where:
        today        | delay | time
        '2026-12-21' | 0     | '12:00:00.000'
        '2026-12-21' | 1     | '12:00:00.000'
        '2026-12-21' | 10    | '12:00:00.000'
        '2026-01-01' | 1     | '12:00:00.000'
        '2024-03-15' | 1     | '12:00:00.000'
        '2026-11-15' | 1     | '12:00:00.000'
        '2026-01-01' | 1     | '23:59:59.999'
    }
}
