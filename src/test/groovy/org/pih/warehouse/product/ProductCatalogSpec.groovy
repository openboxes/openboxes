package org.pih.warehouse.product

import grails.testing.gorm.DomainUnitTest
import spock.lang.Specification

class ProductCatalogSpec extends Specification implements DomainUnitTest<ProductCatalog> {

    void setupSpec() {
        mockDomains(ProductCatalogItem, Product)
    }

    void "removeProduct should only remove the items of the given product"() {
        given:
        Product removed = new Product(name: 'Removed')
        Product kept = new Product(name: 'Kept')
        ProductCatalog catalog = new ProductCatalog(code: 'CODE', name: 'Catalog')
        catalog.addToProductCatalogItems(new ProductCatalogItem(product: removed))
        catalog.addToProductCatalogItems(new ProductCatalogItem(product: kept))

        when:
        catalog.removeProduct(removed)

        then:
        catalog.productCatalogItems*.product == [kept]
    }
}
