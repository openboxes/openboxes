package org.pih.warehouse.inventory

import grails.testing.gorm.DataTest
import spock.lang.Specification
import spock.lang.Unroll

import org.pih.warehouse.product.Product
import org.pih.warehouse.product.lot.ProductLot

@Unroll
class InventoryItemRepositorySpec extends Specification implements DataTest {

    InventoryItemRepository inventoryItemRepository = new InventoryItemRepository()

    void setupSpec() {
        mockDomains(Product, InventoryItem)
    }

    /**
     * The real query is HQL, which DataTest does not support. Instead of replicating it, return every lot of the
     * given products, which is a superset of the matches. This leaves the matching of lots entirely to the code that
     * runs after the query, which is what we're testing here.
     *
     * Call this after building the test data, because the spy also intercepts the InventoryItem constructor.
     */
    private void stubQuery() {
        GroovySpy(InventoryItem, global: true)
        InventoryItem.executeQuery(_ as String, _ as Map) >> { String query, Map params ->
            InventoryItem.list().findAll { InventoryItem it -> it.product.id in params.productIds }
        }
    }

    private InventoryItem buildLot(Product product, String lotNumber) {
        InventoryItem inventoryItem = new InventoryItem(product: product)
        // Assign the lot number directly because data binding (the map constructor) would trim it
        inventoryItem.lotNumber = lotNumber
        return inventoryItem.save(validate: false, flush: true)
    }

    private List<InventoryItem> findAllByProductLot(Product product, String lotNumber) {
        ProductLot productLot = new ProductLot(product: product, lotNumber: lotNumber)
        return inventoryItemRepository.findAllByProductLots([productLot])[productLot]
    }

    void 'findAllByProductLots should match lot "#storedLotNumber" when asked for lot "#requestedLotNumber"'() {
        given:
        Product product = new Product(name: 'Test product').save(validate: false)
        InventoryItem lot = buildLot(product, storedLotNumber)

        stubQuery()

        expect:
        assert findAllByProductLot(product, requestedLotNumber) == [lot]

        where:
        storedLotNumber | requestedLotNumber
        'LOT-1'         | 'LOT-1'
        'LOT-1'         | '  LOT-1 '
        ' LOT-1 '       | 'LOT-1'
        ' LOT-1'        | 'LOT-1 '
        'LOT-1'         | 'lot-1'
        'LOT%1'         | ' LOT%1 '
        'LOT_1'         | ' LOT_1 '
        null            | null
        null            | ''
        null            | '   '
        ''              | null
        '  '            | null
        null            | 'DEFAULT'
        ''              | ' default '
        'DEFAULT'       | null
        'Default'       | ''
    }

    void 'findAllByProductLots should not match lot "#storedLotNumber" when asked for lot "#requestedLotNumber"'() {
        given:
        Product product = new Product(name: 'Test product').save(validate: false)
        buildLot(product, storedLotNumber)

        stubQuery()

        expect:
        assert findAllByProductLot(product, requestedLotNumber) == []

        where:
        storedLotNumber | requestedLotNumber
        'LOT-1'         | 'LOT-10'
        'LOT-10'        | 'LOT-1'
        'LOT 1'         | 'LOT1'
        'LOT-1'         | null
        null            | 'LOT-1'
    }

    void 'findAllByProductLots should return every stored form of the default lot'() {
        given:
        Product product = new Product(name: 'Test product').save(validate: false)
        List<InventoryItem> defaultLots = [null, '', '  ', 'DEFAULT'].collect { buildLot(product, it) }

        and: 'a lot that is not the default lot'
        buildLot(product, 'LOT-1')

        stubQuery()

        expect:
        assert findAllByProductLot(product, null) as Set == defaultLots as Set
    }

    void 'findAllByProductLots should not match a lot of a different product'() {
        given: 'two products with the same lot number'
        Product product = new Product(name: 'Test product').save(validate: false)
        Product otherProduct = new Product(name: 'Other product').save(validate: false)
        InventoryItem lot = buildLot(product, 'LOT-1')
        InventoryItem otherLot = buildLot(otherProduct, 'LOT-1')

        stubQuery()

        expect: 'only the lot of the product that was asked for is matched'
        assert findAllByProductLot(product, 'LOT-1') == [lot]
        assert findAllByProductLot(otherProduct, 'LOT-1') == [otherLot]
    }

    void 'findAllByProductLots should not match a lot number that was only asked for on a different product'() {
        given:
        Product product = new Product(name: 'Test product').save(validate: false)
        Product otherProduct = new Product(name: 'Other product').save(validate: false)
        InventoryItem lot = buildLot(product, 'LOT-1')
        InventoryItem otherLot = buildLot(otherProduct, 'LOT-2')

        and: 'the first product also has the lot number that is only asked for on the second product'
        buildLot(product, 'LOT-2')

        stubQuery()

        when:
        ProductLot productLot = new ProductLot(product: product, lotNumber: 'LOT-1')
        ProductLot otherProductLot = new ProductLot(product: otherProduct, lotNumber: 'LOT-2')
        Map<ProductLot, List<InventoryItem>> result =
                inventoryItemRepository.findAllByProductLots([productLot, otherProductLot])

        then:
        assert result == [(productLot): [lot], (otherProductLot): [otherLot]]
    }

    void 'findAllByProductLots should match the same item for every product lot that resolves to it'() {
        given:
        Product product = new Product(name: 'Test product').save(validate: false)
        InventoryItem lot = buildLot(product, 'LOT-1')

        stubQuery()

        when:
        List<ProductLot> productLots = ['LOT-1', ' LOT-1', 'lot-1'].collect {
            new ProductLot(product: product, lotNumber: it)
        }
        Map<ProductLot, List<InventoryItem>> result = inventoryItemRepository.findAllByProductLots(productLots)

        then:
        assert result == productLots.collectEntries { [(it): [lot]] }
    }

    void 'findAllByProductLots should return an empty list for a product lot that is not in inventory'() {
        given:
        Product product = new Product(name: 'Test product').save(validate: false)
        InventoryItem lot = buildLot(product, 'LOT-1')

        stubQuery()

        when:
        ProductLot productLot = new ProductLot(product: product, lotNumber: 'LOT-1')
        ProductLot unknownProductLot = new ProductLot(product: product, lotNumber: 'LOT-UNKNOWN')
        Map<ProductLot, List<InventoryItem>> result =
                inventoryItemRepository.findAllByProductLots([productLot, unknownProductLot])

        then:
        assert result == [(productLot): [lot], (unknownProductLot): []]
    }

    void 'findAllByProductLots should query the sanitized, upper-cased lot numbers, expanding the default lot'() {
        given:
        Product product = new Product(name: 'Test product').save(validate: false)
        GroovySpy(InventoryItem, global: true)

        when:
        inventoryItemRepository.findAllByProductLots([
                new ProductLot(product: product, lotNumber: ' lot-1 '),
                new ProductLot(product: product, lotNumber: 'Default'),
        ])

        then: 'the default lot is queried in each of the forms that it can be stored in'
        1 * InventoryItem.executeQuery(_ as String, { Map params ->
            params.productIds == [product.id] as Set &&
                    params.lotNumbers == ['LOT-1', '', 'DEFAULT'] as Set
        }) >> []
    }

    void 'findAllByProductLots should not query when given no product lots with a product'() {
        given:
        GroovySpy(InventoryItem, global: true)

        when:
        Map<ProductLot, List<InventoryItem>> result = inventoryItemRepository.findAllByProductLots(productLots)

        then:
        assert result == [:]
        0 * InventoryItem.executeQuery(*_)

        where:
        productLots << [null, [], [null], [new ProductLot(lotNumber: 'LOT-1')]]
    }
}
