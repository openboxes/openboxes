package org.pih.warehouse.inventory

import java.time.LocalDate

import org.pih.warehouse.DateUtil
import org.pih.warehouse.core.date.LocalDateParser
import org.pih.warehouse.product.lot.ProductLot

/**
 * A product lot with the depots holding it.
 */
class LotAvailabilityDto {

    String productId

    /**
     * The lot number as it was requested. This can differ from the value that exists in the database, since lot
     * numbers are matched leniently (see {@link InventoryItemManager#getInventoryItem}). Returning the requested lot
     * allows the caller to more easily identify it because it is the same as what they sent.
     */
    String lotNumber

    // A date-only LocalDate (not Date) so it serializes as e.g. "2028-03-01" instead of an instant that the server's
    // timezone offset can shift to the previous day (e.g. "2028-02-29T23:00:00Z"). See the LocalDate JSON marshaller.
    LocalDate expirationDate

    // The total quantity of the lot across all depots.
    Integer quantityOnHand = 0

    List<DepotAvailabilityDto> depots = []

    static LotAvailabilityDto from(ProductLot requestedLot,
                                   InventoryItem inventoryItem,
                                   List<DepotAvailabilityDto> depots) {
        return !inventoryItem ? null: new LotAvailabilityDto(
                productId: inventoryItem.product?.id,
                lotNumber: requestedLot.lotNumber,
                expirationDate: LocalDateParser.asLocalDate(inventoryItem.expirationDate, DateUtil.systemZoneId),
                quantityOnHand: depots.sum(0) { it.quantityOnHand } as Integer,
                depots: depots,
        )
    }
}
