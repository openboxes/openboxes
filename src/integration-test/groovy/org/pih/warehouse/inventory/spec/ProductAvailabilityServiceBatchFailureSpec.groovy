package org.pih.warehouse.inventory.spec

import grails.gorm.transactions.Rollback
import org.hibernate.SessionFactory
import org.springframework.beans.factory.annotation.Autowired
import org.springframework.jdbc.datasource.SingleConnectionDataSource
import grails.util.Holders
import spock.lang.Unroll

import org.pih.warehouse.common.base.IntegrationSpec
import org.pih.warehouse.common.domain.builder.core.LocationTestBuilder
import org.pih.warehouse.common.domain.builder.product.CategoryTestBuilder
import org.pih.warehouse.common.domain.builder.product.ProductTestBuilder
import org.pih.warehouse.common.util.RandomUtil
import org.pih.warehouse.core.Location
import org.pih.warehouse.inventory.InventoryItem
import org.pih.warehouse.inventory.ProductAvailabilityService
import org.pih.warehouse.product.Category
import org.pih.warehouse.product.Product

@Rollback
class ProductAvailabilityServiceBatchFailureSpec extends IntegrationSpec {

    @Autowired
    ProductAvailabilityService productAvailabilityService

    @Autowired
    SessionFactory sessionFactory

    @Unroll
    void 'invalid lot during availability refresh with forceRefresh=#forceRefresh'() {
        given:
        Location facility = new LocationTestBuilder()
                .name(new RandomUtil().randomStringFieldValue("facility"))
                .asFacility()
                .build(true)

        Category category = new CategoryTestBuilder().build(true)
        Product product = new ProductTestBuilder()
                .randomizedName()
                .category(category)
                .build(true)

        Product productB = new ProductTestBuilder()
                .randomizedName()
                .category(category)
                .build(true)

        InventoryItem validB = new InventoryItem(
                product: productB, lotNumber: 'PRODUCT-B-VALID'
        ).save(failOnError: true)

        InventoryItem validA = new InventoryItem(
                product: product, lotNumber: 'VALID-A'
        ).save(failOnError: true)

        InventoryItem invalid = new InventoryItem(
                product: product, lotNumber: 'TEMP-B'
        ).save(failOnError: true)

        InventoryItem validC = new InventoryItem(
                product: product, lotNumber: 'VALID-C'
        ).save(failOnError: true)

        sessionFactory.currentSession.flush()

        // Simulate a legacy record that bypassed current lot-number validation.
        String longLot = 'B' * 150
        sessionFactory.currentSession.createSQLQuery(
                'UPDATE inventory_item SET lot_number = :lot WHERE id = :id'
        )
                .setString('lot', longLot)
                .setString('id', invalid.id)
                .executeUpdate()

        List entries = [
                availabilityEntry(product, validA, 'VALID-A'),
                availabilityEntry(product, invalid, longLot),
                availabilityEntry(product, validC, 'VALID-C'),
                availabilityEntry(productB, validB, 'PRODUCT-B-VALID')
        ]

        // Seed existing availability before a forced refresh.
        if (forceRefresh) {
            sessionFactory.currentSession.createSQLQuery(
                    productAvailabilityService.generateInsertStatement(
                            facility,
                            availabilityEntry(product, validA, 'VALID-A') + [quantity: 9]
                    )
            ).executeUpdate()
        }

        when:
        def originalBatchSize = Holders.config.openboxes.inventorySnapshot.batchSize
        boolean success = false

        try {
            Holders.config.openboxes.inventorySnapshot.batchSize = 2
            sessionFactory.currentSession.doWork({ java.sql.Connection connection ->
            def originalDataSource = productAvailabilityService.dataSource
            try {
                productAvailabilityService.dataSource =
                        new SingleConnectionDataSource(connection, true)
                success = productAvailabilityService.saveProductAvailability(
                        facility, null, entries, forceRefresh
                )
            } finally {
                productAvailabilityService.dataSource = originalDataSource
            }
            } as org.hibernate.jdbc.Work)
        } finally {
            Holders.config.openboxes.inventorySnapshot.batchSize = originalBatchSize
        }

        List savedLots = sessionFactory.currentSession.createSQLQuery(
                'SELECT lot_number FROM product_availability ' +
                'WHERE location_id = :locationId AND product_id = :productId'
        )
                .setString('locationId', facility.id)
                .setString('productId', product.id)
                .list()

        List savedProductBLots = sessionFactory.currentSession.createSQLQuery(
                'SELECT lot_number FROM product_availability ' +
                'WHERE location_id = :locationId AND product_id = :productId'
        )
                .setString('locationId', facility.id)
                .setString('productId', productB.id)
                .list()

        Number savedQuantity = sessionFactory.currentSession.createSQLQuery(
                'SELECT quantity_on_hand FROM product_availability ' +
                'WHERE location_id = :locationId AND product_id = :productId ' +
                'AND lot_number = :lotNumber'
        )
                .setString('locationId', facility.id)
                .setString('productId', product.id)
                .setString('lotNumber', 'VALID-A')
                .uniqueResult() as Number

        println "AVAILABILITY_ROWS_AFTER_BATCH_FAILURE: ${savedLots}"
        println "PRODUCT_B_ROWS_AFTER_BATCH_FAILURE: ${savedProductBLots}"

        then:
        !success
        savedLots.contains('VALID-A')
        !savedLots.contains(longLot)
        savedQuantity.intValue() == (forceRefresh ? 9 : 5)

        if (forceRefresh) {
            assert !savedLots.contains('VALID-C')
            assert savedProductBLots.isEmpty()
        } else {
            assert savedLots.contains('VALID-C')
            assert savedProductBLots.contains('PRODUCT-B-VALID')
        }

        where:
        forceRefresh << [false, true]
    }

    private static Map availabilityEntry(
            Product product, InventoryItem item, String lotNumber) {
        [
                product: [id: product.id, productCode: product.productCode],
                inventoryItem: [id: item.id, lotNumber: lotNumber],
                binLocation: null,
                quantity: 5,
                quantityAllocated: 0,
                quantityOnHold: 0
        ]
    }
}
