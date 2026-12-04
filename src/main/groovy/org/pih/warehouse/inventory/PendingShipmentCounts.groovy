package org.pih.warehouse.inventory

/**
 * Number of pending inbound and outbound shipments of a product at a location.
 * Shown as notification badges on the "Pending Inbound" and "Pending Outbound" tabs of the stock card,
 * so each count equals the number of rows listed on that tab.
 */
class PendingShipmentCounts {

    /**
     * Rows on the "Pending Inbound" tab: shipments not yet received, plus purchase orders not yet fulfilled
     * (one per order and ready date).
     */
    int inbound

    /**
     * Rows on the "Pending Outbound" tab: requisitions from this location not yet issued, canceled or rejected.
     */
    int outbound
}
