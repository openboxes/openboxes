package org.pih.warehouse.inventory

import java.time.LocalDate

import grails.testing.gorm.DataTest
import grails.validation.ValidationException
import spock.lang.Shared
import spock.lang.Specification
import spock.lang.Unroll

import org.pih.warehouse.core.date.JavaUtilDateParser
import org.pih.warehouse.product.Product
import org.pih.warehouse.product.lot.ProductLot

@Unroll
class InventoryItemManagerSpec extends Specification implements DataTest {

    InventoryItemManager inventoryItemManager
    InventoryItemRepository inventoryItemRepository

    @Shared
    Date expirationDate = JavaUtilDateParser.asDate(LocalDate.of(2028, 3, 1))

    void setupSpec() {
        mockDomains(Product, InventoryItem)
    }

    void setup() {
        inventoryItemRepository = Stub()
        inventoryItemManager = new InventoryItemManager(inventoryItemRepository)
    }

    private InventoryItem buildInventoryItem(Date lotExpirationDate) {
        Product product = new Product(name: 'Test product').save(validate: false)
        return new InventoryItem(
                product: product,
                lotNumber: 'LOT-1',
                expirationDate: lotExpirationDate,
        ).save(validate: false, flush: true)
    }

    private InventoryItem buildLot(Product product, String lotNumber) {
        InventoryItem inventoryItem = new InventoryItem(product: product)
        // Assign the lot number directly because data binding (the map constructor) would trim it
        inventoryItem.lotNumber = lotNumber
        return inventoryItem.save(validate: false, flush: true)
    }

    void 'getInventoryItems should find the lot of every given product lot'() {
        given: 'two products, each with its own lot'
        Product product = new Product(name: 'Test product').save(validate: false)
        Product otherProduct = new Product(name: 'Other product').save(validate: false)
        InventoryItem lot = buildLot(product, 'LOT-1')
        InventoryItem otherLot = buildLot(otherProduct, 'LOT-2')

        and: 'the database returns both items, one per product lot'
        ProductLot productLot = new ProductLot(product: product, lotNumber: 'LOT-1')
        ProductLot otherProductLot = new ProductLot(product: otherProduct, lotNumber: 'LOT-2')
        inventoryItemRepository.findAllByProductLots(_) >> [(productLot): [lot], (otherProductLot): [otherLot]]

        when:
        InventoryItemByProductLot result = inventoryItemManager.getInventoryItems([productLot, otherProductLot])

        then:
        assert result == [(productLot): lot, (otherProductLot): otherLot]
    }

    void 'getInventoryItems should map every product lot that resolves to the same item'() {
        given:
        Product product = new Product(name: 'Test product').save(validate: false)
        InventoryItem lot = buildLot(product, 'LOT-1')

        and:
        List<ProductLot> productLots = ['LOT-1', ' LOT-1', 'lot-1'].collect {
            new ProductLot(product: product, lotNumber: it)
        }
        inventoryItemRepository.findAllByProductLots(_) >> productLots.collectEntries { [(it): [lot]] }

        when:
        InventoryItemByProductLot result = inventoryItemManager.getInventoryItems(productLots)

        then: 'each product lot that was asked for is kept, in the order it was asked for'
        assert result.keySet()*.lotNumber == ['LOT-1', ' LOT-1', 'lot-1']
        assert result.values().every { it == lot }
    }

    void 'getInventoryItems should leave out a product lot that is not in inventory'() {
        given:
        Product product = new Product(name: 'Test product').save(validate: false)
        InventoryItem lot = buildLot(product, 'LOT-1')

        and:
        ProductLot productLot = new ProductLot(product: product, lotNumber: 'LOT-1')
        ProductLot unknownProductLot = new ProductLot(product: product, lotNumber: 'LOT-UNKNOWN')
        inventoryItemRepository.findAllByProductLots(_) >> [(productLot): [lot], (unknownProductLot): []]

        when:
        InventoryItemByProductLot result = inventoryItemManager.getInventoryItems([productLot, unknownProductLot])

        then: 'nothing is created for the missing lot'
        assert result == [(productLot): lot]
        assert InventoryItem.count() == 1
    }

    void 'upsertInventoryItems should return an empty map when given no product lots'() {
        when:
        InventoryItemByProductLot result = inventoryItemManager.upsertInventoryItems([])

        then:
        assert result.isEmpty()
        assert InventoryItem.count() == 0
    }

    void 'upsertInventoryItems should create the lots that do not exist yet'() {
        given:
        Product product = new Product(name: 'Test product').save(validate: false)
        Product otherProduct = new Product(name: 'Other product').save(validate: false)

        when:
        InventoryItemByProductLot result = inventoryItemManager.upsertInventoryItems([
                new ProductLot(product: product, lotNumber: 'LOT-1', expirationDate: expirationDate),
                new ProductLot(product: otherProduct, lotNumber: 'LOT-2'),
        ])

        then: 'a lot is created for each product lot, carrying the given expiration date'
        assert InventoryItem.count() == 2

        InventoryItem lot = result.get(product, 'LOT-1')
        assert lot.id != null
        assert lot.product == product
        assert lot.lotNumber == 'LOT-1'
        assert lot.expirationDate == expirationDate

        InventoryItem otherLot = result.get(otherProduct, 'LOT-2')
        assert otherLot.id != null
        assert otherLot.product == otherProduct
        assert otherLot.lotNumber == 'LOT-2'
        assert otherLot.expirationDate == null
    }

    void 'upsertInventoryItems should sanitize the lot number of the lots it creates'() {
        given:
        Product product = new Product(name: 'Test product').save(validate: false)

        when:
        InventoryItemByProductLot result = inventoryItemManager.upsertInventoryItems([
                new ProductLot(product: product, lotNumber: ' LOT-1 '),
        ])

        then: 'the lot is stored trimmed, but is still keyed on the lot number as it was given'
        assert result.get(product, ' LOT-1 ').lotNumber == 'LOT-1'
    }

    void 'upsertInventoryItems should create new lots with disableRefresh set to #disableRefresh'() {
        given:
        Product product = new Product(name: 'Test product').save(validate: false)

        when:
        InventoryItemByProductLot result = inventoryItemManager.upsertInventoryItems(
                [new ProductLot(product: product, lotNumber: 'LOT-1')],
                disableRefresh,
        )

        then:
        assert result.get(product, 'LOT-1').disableRefresh == disableRefresh

        where:
        disableRefresh << [true, false]
    }

    void 'upsertInventoryItems should return the existing lot instead of creating a new one'() {
        given:
        InventoryItem existingLot = buildInventoryItem(expirationDate)
        inventoryItemRepository.findAllByProductLots(_) >> [
                (new ProductLot(product: existingLot.product, lotNumber: 'LOT-1')): [existingLot],
        ]

        when:
        InventoryItemByProductLot result = inventoryItemManager.upsertInventoryItems([
                new ProductLot(product: existingLot.product, lotNumber: 'LOT-1', expirationDate: expirationDate),
        ])

        then: 'nothing is created and the lot is left untouched'
        assert result.get(existingLot.product, 'LOT-1') == existingLot
        assert InventoryItem.count() == 1
        assert !existingLot.isDirty()
    }

    void 'upsertInventoryItems should update the expiration date of an existing lot when it has changed'() {
        given:
        InventoryItem existingLot = buildInventoryItem(JavaUtilDateParser.asDate(LocalDate.of(2026, 9, 9)))
        inventoryItemRepository.findAllByProductLots(_) >> [
                (new ProductLot(product: existingLot.product, lotNumber: 'LOT-1')): [existingLot],
        ]

        when:
        InventoryItemByProductLot result = inventoryItemManager.upsertInventoryItems([
                new ProductLot(product: existingLot.product, lotNumber: 'LOT-1', expirationDate: expirationDate),
        ])

        then: 'the date is updated'
        assert result.get(existingLot.product, 'LOT-1') == existingLot
        assert existingLot.expirationDate == expirationDate
        assert InventoryItem.count() == 1
    }

    void 'upsertInventoryItems should clear the expiration date of an existing lot when none is given'() {
        given:
        InventoryItem existingLot = buildInventoryItem(expirationDate)
        inventoryItemRepository.findAllByProductLots(_) >> [
                (new ProductLot(product: existingLot.product, lotNumber: 'LOT-1')): [existingLot],
        ]

        when:
        InventoryItemByProductLot result = inventoryItemManager.upsertInventoryItems([
                new ProductLot(product: existingLot.product, lotNumber: 'LOT-1', expirationDate: null),
        ])

        then: 'the date is removed'
        assert result.get(existingLot.product, 'LOT-1') == existingLot
        assert existingLot.expirationDate == null
    }

    void 'upsertInventoryItems should only process the first of a repeated product lot'() {
        given:
        Product product = new Product(name: 'Test product').save(validate: false)
        Date otherExpirationDate = JavaUtilDateParser.asDate(LocalDate.of(2029, 1, 1))

        when: 'the same new lot is given twice, with different expiration dates'
        InventoryItemByProductLot result = inventoryItemManager.upsertInventoryItems([
                new ProductLot(product: product, lotNumber: 'LOT-1', expirationDate: expirationDate),
                new ProductLot(product: product, lotNumber: 'LOT-1', expirationDate: otherExpirationDate),
        ])

        then: 'a single lot is created, and the different date in the second item is ignored'
        assert result.size() == 1
        assert InventoryItem.count() == 1
        assert result.get(product, 'LOT-1').expirationDate == expirationDate
    }

    void 'updateExpirationDate should save the new date on the lot'() {
        given: 'the following db data'
        InventoryItem inventoryItem = buildInventoryItem(JavaUtilDateParser.asDate(LocalDate.of(2026, 9, 9)))

        when:
        inventoryItemManager.updateExpirationDate(inventoryItem, expirationDate)

        then: 'the lot carries the new date'
        assert InventoryItem.get(inventoryItem.id).expirationDate == expirationDate
    }

    void 'updateExpirationDate should clear the date of the lot when none is given'() {
        given: 'the following db data'
        InventoryItem inventoryItem = buildInventoryItem(expirationDate)

        when:
        inventoryItemManager.updateExpirationDate(inventoryItem, null)

        then: 'the lot is left without a date instead of keeping the old one'
        assert InventoryItem.get(inventoryItem.id).expirationDate == null
    }

    void 'updateExpirationDate should leave the lot untouched when the date has not changed'() {
        given: 'the following db data'
        InventoryItem inventoryItem = buildInventoryItem(expirationDate)

        when:
        inventoryItemManager.updateExpirationDate(inventoryItem, expirationDate)

        then: 'nothing is written'
        assert !inventoryItem.isDirty()
        assert InventoryItem.get(inventoryItem.id).expirationDate == expirationDate
    }

    void 'upsertInventoryItem should reject a new lot number longer than 100 characters'() {
        given:
        Product product = new Product(name: 'Test product').save(validate: false)

        when:
        inventoryItemManager.upsertInventoryItem(product, 'a' * 101, expirationDate)

        then:
        ValidationException e = thrown()
        assert e.errors.getFieldError('lotNumber').code == 'maxSize.exceeded'
        assert InventoryItem.count() == 0
    }

    void 'getInventoryItem should choose the lot that exactly matches lot "#requestedLotNumber" over the other matching lots'() {
        given: 'every variant of the default lot exists'
        Product product = new Product(name: 'Test product').save(validate: false)
        Map<String, InventoryItem> lotsByLotNumber = [null, '', '  ', 'DEFAULT'].collectEntries { String lotNumber ->
            [(lotNumber): buildLot(product, lotNumber)]
        }
        inventoryItemRepository.findAllByProductLots(_) >> [
                (new ProductLot(product: product, lotNumber: requestedLotNumber)): lotsByLotNumber.values() as List,
        ]

        expect: 'each of them can still be fetched by its exact lot number'
        assert inventoryItemManager.getInventoryItem(product, requestedLotNumber) == lotsByLotNumber[requestedLotNumber]

        where:
        requestedLotNumber << [null, '', '  ', 'DEFAULT']
    }

    void 'getInventoryItem should prefer lot "#preferredLotNumber" over lot "#otherLotNumber" when neither match exactly'() {
        given:
        Product product = new Product(name: 'Test product').save(validate: false)
        InventoryItem otherLot = buildLot(product, otherLotNumber)
        InventoryItem preferredLot = buildLot(product, preferredLotNumber)
        inventoryItemRepository.findAllByProductLots(_) >> [
                (new ProductLot(product: product, lotNumber: requestedLotNumber)): [otherLot, preferredLot],
        ]

        expect:
        assert inventoryItemManager.getInventoryItem(product, requestedLotNumber) == preferredLot

        where:
        preferredLotNumber | otherLotNumber | requestedLotNumber
        null               | ''             | ' '
        null               | '  '           | 'DEFAULT'
        null               | ''             | 'default'
        'LOT-1'            | ' LOT-1 '      | 'lot-1'
    }

    void 'getInventoryItem should choose the oldest matching lot when their lot numbers are in the same form'() {
        given:
        String newerLotNumber = "LOT-1"
        String olderLotNumber = "lot-1"
        String requestedLotNumber = "Lot-1"  // Does not match either lot

        Product product = new Product(name: 'Test product').save(validate: false)
        InventoryItem newerLot = buildLot(product, newerLotNumber)
        newerLot.dateCreated = new Date()

        InventoryItem olderLot = buildLot(product, olderLotNumber)
        olderLot.dateCreated = new Date() - 1

        inventoryItemRepository.findAllByProductLots(_) >> [
                (new ProductLot(product: product, lotNumber: requestedLotNumber)): [newerLot, olderLot],
        ]

        expect:
        assert inventoryItemManager.getInventoryItem(product, requestedLotNumber) == olderLot
    }

    void 'upsertInventoryItem should create a lot with a null lot number when given lot "#lotNumber"'() {
        given:
        Product product = new Product(name: 'Test product').save(validate: false)

        when:
        InventoryItem result = inventoryItemManager.upsertInventoryItem(product, lotNumber, null)

        then:
        assert result.lotNumber == null
        assert InventoryItem.count() == 1

        where:
        lotNumber << ['DEFAULT', ' default ']
    }
}
