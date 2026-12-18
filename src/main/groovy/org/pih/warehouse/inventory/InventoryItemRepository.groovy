package org.pih.warehouse.inventory

import org.springframework.stereotype.Component

import org.pih.warehouse.core.Constants
import org.pih.warehouse.product.lot.LotNumberSanitizer
import org.pih.warehouse.product.lot.ProductLot

/**
 * For running database queries on {@InventoryItem}.
 */
@Component
class InventoryItemRepository {

    private final LotNumberSanitizer lotNumberSanitizer

    InventoryItemRepository() {
        this.lotNumberSanitizer = new LotNumberSanitizer()
    }

    /**
     * Fetches the inventory items matching each of the given product lots.
     *
     * Lot numbers are matched leniently:
     * - leading and trailing whitespace is ignored
     * - case is ignored
     * - null, blank and "DEFAULT" lot numbers are all treated as no lot
     *
     * As such, a single product lot can match multiple inventory items (ex: if both a null and a "DEFAULT" lot exist),
     * and multiple product lots can match the same inventory item (ex: "LOT-1" and " lot-1 "). All matching items are
     * returned. It is up to the caller to decide which one(s) to use.
     *
     * @return The matching items, keyed on the product lot that they match.
     */
    Map<ProductLot, List<InventoryItem>> findAllByProductLots(Collection<ProductLot> productLots) {
        List<ProductLot> productLotsToFind = productLots?.findAll { it?.product } ?: []
        if (!productLotsToFind) {
            return [:]
        }

        List<InventoryItem> candidates = findCandidates(productLotsToFind)

        Map<List<String>, List<InventoryItem>> candidatesByLotKey = candidates.groupBy { InventoryItem it ->
            toLotKey(it.product?.id, it.lotNumber)
        }

        // For performance reasons, the query filters on products and lot numbers independently. This means it can
        // return an item whose lot number was asked for, but only with another product. Those get filtered out here.
        return productLotsToFind.collectEntries { ProductLot it ->
            [(it): candidatesByLotKey[toLotKey(it.product.id, it.lotNumber)] ?: []]
        }
    }

    /**
     * @return every item of the given products that has one of the given lot numbers, regardless of which product
     *         that lot number was asked for on.
     */
    private List<InventoryItem> findCandidates(List<ProductLot> productLots) {
        Set<String> productIds = new HashSet<>()
        Set<String> lotNumbers = new HashSet<>()
        for (ProductLot productLot in productLots) {
            productIds.add(productLot.product.id)

            String lotNumber = lotNumberSanitizer.toComparableLotNumber(productLot.lotNumber)
            if (lotNumber == null) {
                // IN clauses never match nulls, so the query COALESCEs null lot numbers to '', which is safe because
                // we also treat blank lot numbers as no lot. We also treat "DEFAULT" as no lot because that's how
                // product availability stores it.
                lotNumbers.addAll('', Constants.DEFAULT_LOT_NUMBER.toUpperCase())
            } else {
                lotNumbers.add(lotNumber)
            }
        }

        return InventoryItem.executeQuery("""
                SELECT ii
                FROM InventoryItem ii
                WHERE ii.product.id IN (:productIds)
                AND COALESCE(UPPER(TRIM(ii.lotNumber)), '') IN (:lotNumbers)
                """, [productIds: productIds, lotNumbers: lotNumbers]) as List<InventoryItem>
    }

    /**
     * @return a key that is equal for all lots that we treat as the same lot. InventoryItems for two different
     *         products can coincidentally have the same lot number, so the product must be part of the key.
     */
    private List<String> toLotKey(String productId, String lotNumber) {
        return [productId, lotNumberSanitizer.toComparableLotNumber(lotNumber)]
    }
}
