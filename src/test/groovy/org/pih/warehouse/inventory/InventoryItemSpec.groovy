package org.pih.warehouse.inventory

import grails.testing.gorm.DomainUnitTest
import spock.lang.Specification
import spock.lang.Unroll

@Unroll
class InventoryItemSpec extends Specification implements DomainUnitTest<InventoryItem> {

    void 'lotNumber of length #length should be valid: #expected'() {
        given:
        domain.lotNumber = lotNumber

        when:
        boolean valid = domain.validate(['lotNumber'])

        then:
        assert valid == expected
        assert domain.errors.getFieldError('lotNumber')?.code == expectedErrorCode

        where:
        lotNumber  || expected | expectedErrorCode
        null       || true     | null
        ''         || true     | null
        'a' * 100  || true     | null
        'a' * 101  || false    | 'maxSize.exceeded'

        length = lotNumber?.length()
    }

    void 'exceedsLotNumberMaxLength should return #expected for lot number of length #length'() {
        given:
        domain.lotNumber = lotNumber

        expect:
        assert domain.exceedsLotNumberMaxLength() == expected

        where:
        lotNumber || expected
        null      || false
        'a' * 100 || false
        'a' * 101 || true

        length = lotNumber?.length()
    }

    void 'too long lotNumber error should resolve to the lot number i18n key'() {
        given:
        domain.lotNumber = 'a' * 101

        when:
        domain.validate(['lotNumber'])

        then:
        assert 'inventoryItem.lotNumber.maxSize.exceeded' in domain.errors.getFieldError('lotNumber').codes
    }
}
