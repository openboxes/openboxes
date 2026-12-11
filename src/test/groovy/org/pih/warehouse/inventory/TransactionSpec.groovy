package org.pih.warehouse.inventory

import grails.testing.gorm.DomainUnitTest
import spock.lang.Specification
import spock.lang.Unroll

@Unroll
class TransactionSpec extends Specification implements DomainUnitTest<Transaction> {

    private static final String TOO_LONG_LOT = 'a' * 101

    void 'transactionEntries with lot #lotNumber.length() chars and quantity #quantity should be valid: #expected for #transactionCode'() {
        given:
        domain.transactionType = new TransactionType(transactionCode: transactionCode)
        domain.addToTransactionEntries(new TransactionEntry(quantity: 5, inventoryItem: new InventoryItem(lotNumber: 'LOT-1')))
        domain.addToTransactionEntries(new TransactionEntry(quantity: quantity, inventoryItem: new InventoryItem(lotNumber: lotNumber)))

        when:
        boolean valid = domain.validate(['transactionEntries'])

        then:
        assert valid == expected
        assert domain.errors.getFieldError('transactionEntries')?.code == expectedErrorCode

        where:
        lotNumber    | transactionCode                   | quantity || expected | expectedErrorCode
        TOO_LONG_LOT | TransactionCode.CREDIT            | 5        || false    | 'inventoryItem.lotNumberTooLong.error'
        TOO_LONG_LOT | TransactionCode.INVENTORY         | 5        || false    | 'inventoryItem.lotNumberTooLong.error'
        TOO_LONG_LOT | TransactionCode.CREDIT            | -5       || true     | null
        TOO_LONG_LOT | TransactionCode.PRODUCT_INVENTORY | 5        || true     | null
        TOO_LONG_LOT | TransactionCode.DEBIT             | 5        || true     | null
        'a' * 100    | TransactionCode.CREDIT            | 5        || true     | null
    }

    void 'too long lot error should resolve to the transaction i18n key with the lot number as argument'() {
        given:
        domain.transactionType = new TransactionType(transactionCode: TransactionCode.CREDIT)
        domain.addToTransactionEntries(new TransactionEntry(quantity: 5, inventoryItem: new InventoryItem(lotNumber: TOO_LONG_LOT)))

        when:
        domain.validate(['transactionEntries'])

        then:
        assert 'inventoryItem.lotNumberTooLong.error' in domain.errors.getFieldError('transactionEntries').codes
        assert TOO_LONG_LOT in domain.errors.getFieldError('transactionEntries').arguments
    }
}
