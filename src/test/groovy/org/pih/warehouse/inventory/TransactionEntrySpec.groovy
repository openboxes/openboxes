package org.pih.warehouse.inventory

import grails.testing.gorm.DomainUnitTest
import spock.lang.Specification
import spock.lang.Unroll

@Unroll
class TransactionEntrySpec extends Specification implements DomainUnitTest<TransactionEntry> {

    private static final String TOO_LONG_LOT = 'a' * 101

    void 'inventoryItem with lot of length #lotNumber.length() should be valid: #expected for #transactionCode with quantity #quantity'() {
        given:
        domain.inventoryItem = new InventoryItem(lotNumber: lotNumber)
        domain.quantity = quantity
        domain.transaction = new Transaction(transactionType: new TransactionType(transactionCode: transactionCode))

        when:
        boolean valid = domain.validate(['inventoryItem'])

        then:
        assert valid == expected
        assert domain.errors.getFieldError('inventoryItem')?.code == expectedErrorCode

        where:
        lotNumber    | transactionCode                   | quantity || expected | expectedErrorCode
        TOO_LONG_LOT | TransactionCode.CREDIT            | 5        || false    | 'inventoryItem.lotNumberTooLong.error'
        TOO_LONG_LOT | TransactionCode.INVENTORY         | 5        || false    | 'inventoryItem.lotNumberTooLong.error'
        TOO_LONG_LOT | TransactionCode.CREDIT            | -5       || true     | null
        TOO_LONG_LOT | TransactionCode.INVENTORY         | 0        || true     | null
        TOO_LONG_LOT | TransactionCode.PRODUCT_INVENTORY | 5        || true     | null
        TOO_LONG_LOT | TransactionCode.DEBIT             | 5        || true     | null
        'a' * 100    | TransactionCode.CREDIT            | 5        || true     | null
        'LOT-1'      | TransactionCode.INVENTORY         | 5        || true     | null
    }

    void 'too long lot error should resolve to the transaction entry i18n key'() {
        given:
        domain.inventoryItem = new InventoryItem(lotNumber: TOO_LONG_LOT)
        domain.quantity = 5
        domain.transaction = new Transaction(transactionType: new TransactionType(transactionCode: TransactionCode.CREDIT))

        when:
        domain.validate(['inventoryItem'])

        then:
        assert 'inventoryItem.lotNumberTooLong.error' in domain.errors.getFieldError('inventoryItem').codes
    }
}
