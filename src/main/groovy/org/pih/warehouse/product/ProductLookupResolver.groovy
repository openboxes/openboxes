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

import org.springframework.stereotype.Component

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
 * Matches are returned in that priority order, without duplicates. Product code and identifier are unique, so each
 * identifies at most one product; a UPC can be shared, and products sharing one are ordered by product code.
 * Exact equality is used on purpose so that the lookups can use the indexes on these columns.
 */
@Component
class ProductLookupResolver {

    /**
     * Identifiers are searched among the inventory levels of the current facility ({@link AuthService#getCurrentLocation()},
     * the session facility of the request); without a current facility they are skipped.
     *
     * @param term the scanned or typed term
     * @return all products identified by the term, ordered by match priority; empty when nothing matches
     */
    List<Product> lookupProductsByTerm(String term) {
        String value = term?.trim()
        if (!value) {
            return []
        }

        Location facility = AuthService.currentLocation

        // Product code and inventory level identifier are unique, so each identifies at most one product
        Product byCode = Product.findByProductCode(value)
        Product byIdentifier = facility ? Product.executeQuery("""
                select il.product from InventoryLevel il
                where il.identifier = :identifier
                and il.inventory.warehouse = :facility
            """, [identifier: value, facility: facility])[0] : null
        // A UPC can be shared by several products; list them in a stable order
        List<Product> byUpc = Product.findAllByUpc(value, [sort: "productCode", order: "asc"])

        // In priority order; a product matched more than one way is listed once, at its highest priority
        return ([byCode, byIdentifier] + byUpc).findAll().unique(false) { it.id }
    }

    /**
     * @return the highest-priority product identified by the term, or null when nothing matches
     * @see #lookupProductsByTerm(String)
     */
    Product lookupProductByTerm(String term) {
        List<Product> products = lookupProductsByTerm(term)
        return products ? products.first() : null
    }
}
