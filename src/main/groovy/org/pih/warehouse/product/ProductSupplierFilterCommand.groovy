package org.pih.warehouse.product

import org.pih.warehouse.core.dtos.ListRequest

class ProductSupplierFilterCommand implements ListRequest<ProductSupplier, ProductSupplier> {

    String product

    String supplier

    List<String> defaultPreferenceTypes

    Date createdFrom

    Date createdTo

    Boolean includeInactive

    String searchTerm

    String sort

    String order

    static constraints = {
        product nullable: true
        supplier nullable: true
        defaultPreferenceTypes nullable: true
        createdFrom nullable: true
        createdTo nullable: true
        includeInactive nullable: true
        searchTerm nullable: true
        sort nullable: true
        order nullable: true
    }

    @Override
    boolean isPaginationRequired() {
        // TODO: switch ProductSupplierApiController.list to return a TabularSerializable DTO object
        //       (ProductSupplierApiController will need to extend BaseApiController) then remove this method.
        return false
    }
}
