package org.pih.warehouse.product

import org.pih.warehouse.core.dtos.ListRequest

class ProductSupplierFilterCommand implements ListRequest {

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
}
