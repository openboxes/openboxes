package org.pih.warehouse.report.spec

import java.time.LocalDate

import grails.gorm.transactions.Rollback
import org.hibernate.SessionFactory
import org.springframework.beans.factory.annotation.Autowired
import spock.lang.Unroll

import org.pih.warehouse.common.base.IntegrationSpec
import org.pih.warehouse.report.ReportService
import org.pih.warehouse.reporting.DateDimension

@Rollback
class ReportServiceDateDimensionSpec extends IntegrationSpec {

    @Autowired
    ReportService reportService

    @Autowired
    SessionFactory sessionFactory

    @Unroll
    void "date dimension stores #day at midnight and reuses it for different times on the same day"() {
        given:
        LocalDate expected = LocalDate.parse(day)
        def session = sessionFactory.currentSession

        when:
        reportService.saveDateDimension(Date.parse('yyyy-MM-dd HH:mm', "${day} 00:15"))
        session.flush()
        session.clear()
        reportService.saveDateDimension(Date.parse('yyyy-MM-dd HH:mm', "${day} 23:45"))
        session.flush()
        session.clear()

        then:
        // Compare in SQL so a JDBC round trip cannot mask a time zone shift.
        session.createSQLQuery('''
            SELECT COUNT(*) FROM date_dimension
            WHERE year = :year AND month = :month AND day_of_month = :dayOfMonth
        ''').setParameter('year', expected.year)
            .setParameter('month', expected.monthValue)
            .setParameter('dayOfMonth', expected.dayOfMonth)
            .uniqueResult() == 1
        session.createSQLQuery('SELECT COUNT(*) FROM date_dimension WHERE date = :day')
            .setParameter('day', day)
            .uniqueResult() == 1
        DateDimension.findByDate(expected).date == expected

        where:
        day << ['2096-01-01', '2096-02-29', '2096-07-01']
    }
}
