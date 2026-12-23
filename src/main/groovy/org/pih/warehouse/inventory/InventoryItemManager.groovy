package org.pih.warehouse.inventory

import grails.validation.ValidationException
import org.springframework.stereotype.Component

import org.pih.warehouse.product.Product
import org.pih.warehouse.product.lot.LotNumberSanitizer
import org.pih.warehouse.product.lot.ProductLot

@Component
class InventoryItemManager {

    private final InventoryItemRepository inventoryItemRepository
    private final LotNumberSanitizer lotNumberSanitizer

    InventoryItemManager(InventoryItemRepository inventoryItemRepository) {
        this.inventoryItemRepository = inventoryItemRepository
        this.lotNumberSanitizer = new LotNumberSanitizer()
    }

    /**
     * Finds the inventory item for the given product lot, creating it if it doesn't exist, and otherwise updating its
     * expiration date if it has changed.
     *
     * @param product The product associated with the lot.
     * @param lotNumber The lot number of the item.
     * @param expirationDate The expiration date of the lot. If the lot exists, it's expiration date will be updated
     *                       to this one if they differ.
     * @param disableRefresh True if the creation of a new InventoryItem should NOT trigger an asynchronous
     *                       product availability refresh. Typically this is only true when callers want to
     *                       trigger the refresh themselves, manually.
     */
    InventoryItem upsertInventoryItem(Product product,
                                      String lotNumber,
                                      Date expirationDate,
                                      boolean disableRefresh = false) {
        InventoryItem inventoryItem = getInventoryItem(product, lotNumber)
        if (!inventoryItem) {
            inventoryItem = createInventoryItem(product, lotNumber, expirationDate, disableRefresh)
        }
        if (expirationDate != inventoryItem.expirationDate) {
            inventoryItem = updateExpirationDate(inventoryItem, expirationDate)
        }
        return inventoryItem
    }

    /**
     * Finds the inventory item for the given product lot, creating it if it doesn't exist, and otherwise updating its
     * expiration date if it has changed.
     *
     * @param productLot The product + lot of the item to upsert.
     * @param disableRefresh True if the creation of a new InventoryItem should NOT trigger an asynchronous
     *                       product availability refresh. Typically this is only true when callers want to
     *                       trigger the refresh themselves, manually.
     */
    InventoryItem upsertInventoryItem(ProductLot productLot, boolean disableRefresh = false) {
        return upsertInventoryItem(productLot.product, productLot.lotNumber, productLot.expirationDate, disableRefresh)
    }

    /**
     * Finds the inventory items for the given product lots, creating them if they don't exist, and otherwise
     * updating their expiration dates if they have changed.
     *
     * @param productLot The product + lot of the items to upsert.
     * @param disableRefresh True if the creation of a new InventoryItem should NOT trigger an asynchronous
     *                       product availability refresh. Typically this is only true when callers want to
     *                       trigger the refresh themselves, manually.
     */
    InventoryItemByProductLot upsertInventoryItems(Collection<ProductLot> productLots, boolean disableRefresh = false) {
        InventoryItemByProductLot inventoryItemMap = new InventoryItemByProductLot()
        for (ProductLot productLot in productLots) {
            // We might have been given the same lot multiple times, so ignore any repeats that we've already processed
            if (inventoryItemMap.containsKey(productLot)) {
                // We could consider adding some validation here, such as checking that the expiration dates match
                // across repeat lots.
                continue
            }

            InventoryItem inventoryItem = upsertInventoryItem(productLot, disableRefresh)
            inventoryItemMap.put(productLot, inventoryItem)
        }
        return inventoryItemMap
    }

    /**
     * Finds the inventory item for the given product and lot number.
     *
     * Lot numbers are matched leniently:
     * - leading and trailing whitespace is ignored
     * - case is ignored
     * - null, "DEFAULT", and blank lot numbers are treated as equivalent
     *
     * Because of this, multiple inventory items can match a single lot. When that happens,
     * one is chosen using the priority order defined in {@link #chooseInventoryItem}.
     */
    InventoryItem getInventoryItem(Product product, String lotNumber) {
        if (!product) {
            return null
        }
        return getInventoryItems([new ProductLot(product: product, lotNumber: lotNumber)]).get(product, lotNumber)
    }

    /**
     * Finds the inventory items for the given product lots.
     *
     * Lot numbers are matched in the same way as {@link #getInventoryItem}.
     *
     * @return The found items, keyed on the product lot that was asked for, in the order they were asked for.
     *         Since lot numbers are matched leniently, multiple product lots (ex: "LOT-1" and " lot-1") can map to the
     *         same item. Product lots that are not in inventory are left out.
     */
    InventoryItemByProductLot getInventoryItems(Collection<ProductLot> productLots) {
        InventoryItemByProductLot inventoryItems = new InventoryItemByProductLot()
        List<ProductLot> productLotsToFind = productLots?.findAll { it?.product }?.unique() ?: []
        if (!productLotsToFind) {
            return inventoryItems
        }

        // A product lot can (after sanitization) map to multiple inventory items (ex: 'x' and ' x ' are treated
        // as equivalent but can be two distinct items in the system). So we first fetch all matching items...
        Map<ProductLot, List<InventoryItem>> itemsByProductLot =
                inventoryItemRepository.findAllByProductLots(productLotsToFind)

        // ... then choose the correct one to use for each requested lot
        for (ProductLot productLot in productLotsToFind) {
            InventoryItem inventoryItem = chooseInventoryItem(productLot, itemsByProductLot[productLot])
            if (inventoryItem) {
                inventoryItems.put(productLot, inventoryItem)
            }
        }
        return inventoryItems
    }

    /**
     * For a given product lot and all the inventory items that match it, choose an item based on the following
     * prioritization rules:
     *
     *   1) the one whose lot number exactly matches the one that was requested.
     *   2) the one whose lot number is already sanitized, ie choose null over '' or 'DEFAULT', and 'x' over ' x '
     *   3) the oldest dateCreated
     *   4) the lowest id (a last resort tie breaker to ensure consistency)
     *
     * We intentionally don't factor stock into our calculation. Largest QoH and newest transaction both change over
     * time, so ranking on them causes inconsistent behaviour. They also both require extra database queries, which
     * impacts performance. The "proper" fix is to deduplicate lots via migration.
     */
    private InventoryItem chooseInventoryItem(ProductLot productLot, List<InventoryItem> inventoryItems) {
        if (!inventoryItems) {
            return null
        }
        if (inventoryItems.size() == 1) {
            return inventoryItems.first()
        }

        // We invert the boolean comparisons because this is a "min" and so false would sort before true.
        return inventoryItems.min(
                // Prioritizing exact matches first ensures that all lots remain accessible, even when we have
                // duplicates that have not been migrated yet. For example, if you have the null, "", and "DEFAULT"
                // lots all in stock, a cycle count need to be able to count the stock of all of them.
                Comparator.comparing { InventoryItem it -> it.lotNumber != productLot.lotNumber }
                // Otherwise we need to choose. Worth noting that we only reach this level of ambiguity when:
                // - we have duplicate lots (both 'x' and ' x' or both null and '')
                // - and the frontend is missing a lot picker dropdown select (so the user must manually enter lots)
                // - and the user mistypes a lot (wrong case, extra white space)
                // So a well implemented frontend prevents us from ever needing to perform this prioritization.
                .thenComparing(Comparator.comparing { InventoryItem it -> isLotSanitized(it.lotNumber) }.reversed())
                .thenComparing(Comparator.comparing { InventoryItem it -> it.dateCreated })
                .thenComparing(Comparator.comparing { InventoryItem it -> it.id }))
    }

    /**
     * Returns true if the lot is already sanitized.
     *
     * The drawback of using this to determine what lot to use, is that we might return a lot that has
     * no active stock. However, the benefit is that we guide the user towards using the "correct" lot,
     * ie the one that will be remaining after migrating duplicate lots.
     */
    private boolean isLotSanitized(String lotNumber) {
        return lotNumber == lotNumberSanitizer.sanitize(lotNumber)
    }

    /**
     * Updates the expiration date of an existing inventory item, clearing it when none is given. An inventory item
     * is a product lot shared by every depot, so the change reaches all of them.
     */
    InventoryItem updateExpirationDate(InventoryItem inventoryItem, Date expirationDate) {
        if (inventoryItem.expirationDate == expirationDate) {
            return inventoryItem
        }

        inventoryItem.expirationDate = expirationDate

        if (!inventoryItem.validate()) {
            throw new ValidationException("Error saving inventory item", inventoryItem.errors)
        }
        return inventoryItem
    }

    private InventoryItem createInventoryItem(Product product,
                                              String lotNumber,
                                              Date expirationDate,
                                              boolean disableRefresh = false) {
        InventoryItem inventoryItem = new InventoryItem(
                product: product,
                lotNumber: lotNumberSanitizer.sanitize(lotNumber),
                expirationDate: expirationDate,
        )
        inventoryItem.disableRefresh = disableRefresh  // Transient fields can't be set via map constructor

        if (!inventoryItem.save()) {
            throw new ValidationException("Error saving inventory item", inventoryItem.errors)
        }
        return inventoryItem
    }
}
