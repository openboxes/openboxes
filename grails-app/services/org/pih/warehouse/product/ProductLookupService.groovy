/**
 * Copyright (c) 2012 Partners In Health.  All rights reserved.
 * The use and distribution terms for this software are covered by the
 * Eclipse Public License 1.0 (http://opensource.org/licenses/eclipse-1.0.php)
 * which can be found in the file epl-v10.html at the root of this distribution.
 * By using this software in any fashion, you are agreeing to be bound by
 * the terms of this license.
 * You must not remove this notice, or any other, from this software.
 **/
package org.pih.warehouse.product

import grails.gorm.transactions.Transactional
import org.pih.warehouse.auth.AuthService
import org.pih.warehouse.core.Location

/**
 * Single source of truth for resolving a scanned (or typed) code to the product(s) it identifies.
 *
 * A code identifies a product when it exactly matches (case-insensitively, via the database collation) one of:
 *  1. product.product_code
 *  2. inventory_level.identifier of an inventory level in the current facility (e.g. a full printed part number)
 *  3. product.upc
 *
 * Matches are returned in that priority order, without duplicates. Exact equality is used on purpose so that
 * the lookups can use the indexes on these columns.
 */
@Transactional(readOnly = true)
class ProductLookupService {

    /**
     * Identifiers are searched among the inventory levels of the current facility ({@link AuthService#getCurrentLocation()},
     * the session facility of the request); without a current facility they are skipped.
     *
     * @param code the scanned or typed code
     * @return all products identified by the code, ordered by match priority; empty when nothing matches
     */
    List<Product> findProductsByCode(String code) {
        String value = code?.trim()
        if (!value) {
            return []
        }

        Location facility = AuthService.currentLocation
        List<Product> products = []
        products.addAll(Product.findAllByProductCode(value))

        if (facility) {
            products.addAll(Product.executeQuery("""
                select il.product from InventoryLevel il
                where il.identifier = :identifier
                and il.inventory.warehouse = :facility
            """, [identifier: value, facility: facility]))
        }

        products.addAll(Product.findAllByUpc(value, [sort: "productCode", order: "asc"]))

        return products.unique(false) { it.id }
    }

    /**
     * @return the highest-priority product identified by the code, or null when nothing matches
     * @see #findProductsByCode(String)
     */
    Product findProductByCode(String code) {
        List<Product> products = findProductsByCode(code)
        return products ? products.first() : null
    }
}
