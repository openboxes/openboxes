package org.pih.warehouse.inventory

import grails.gorm.transactions.Transactional
import org.pih.warehouse.core.Location
import org.pih.warehouse.order.OrderItem
import org.pih.warehouse.order.OrderItemStatusCode
import org.pih.warehouse.order.OrderService
import org.pih.warehouse.product.Product
import org.pih.warehouse.requisition.Requisition
import org.pih.warehouse.requisition.RequisitionItem
import org.pih.warehouse.requisition.RequisitionService
import org.pih.warehouse.shipping.ShipmentItem
import org.pih.warehouse.shipping.ShipmentService

@Transactional(readOnly = true)
class StockCardService {

    ShipmentService shipmentService
    OrderService orderService
    RequisitionService requisitionService

    PendingShipmentCounts getPendingShipmentCounts(Location location, Product product) {
        return new PendingShipmentCounts(
                inbound: getPendingInboundItems(location, product).size(),
                outbound: getPendingOutboundItems(location, product).size(),
        )
    }

    // Pending inbound = items from shipments not yet received + items from purchase orders not yet fulfilled
    Map<Object, Map<String, Object>> getPendingInboundItems(Location location, Product product) {
        Map<Object, Map<String, Object>> itemsMap = [:]

        List<ShipmentItem> shipmentItems = shipmentService.getPendingInboundShipmentItems(location, product)
        shipmentItems.sort { it.shipment.currentStatus }.groupBy { it.shipment }.each { shipment, items ->
            itemsMap.put(shipment, [
                    quantityRemaining: items.sum { ShipmentItem item -> item.getQuantityRemaining() },
                    quantityPurchased: 0,
                    shipDate         : shipment.expectedShippingDate,
                    type             : 'Stock Movement',
            ])
        }

        List<OrderItem> orderItems = orderService.getPendingInboundOrderItems(location, product)
        orderItems.findAll { it.orderItemStatusCode != OrderItemStatusCode.CANCELED }.each { OrderItem orderItem ->
            Integer quantityPurchased = (orderItem.quantityRemaining * orderItem.quantityPerUom).toInteger()
            Map.Entry existingItem = itemsMap.find { k, v ->
                k instanceof OrderItem && k.actualReadyDate == orderItem.actualReadyDate && k.order == orderItem.order
            }
            if (existingItem) {
                itemsMap[existingItem.key].quantityPurchased += quantityPurchased
                return
            }
            itemsMap.put(orderItem, [
                    quantityRemaining: 0,
                    quantityPurchased: quantityPurchased,
                    shipDate         : orderItem.actualReadyDate,
                    type             : 'Purchase Order',
            ])
        }

        return itemsMap
    }

    // Pending outbound = items from requisitions from this location not yet issued, canceled or rejected
    Map<Requisition, Map<String, Object>> getPendingOutboundItems(Location location, Product product) {
        List<RequisitionItem> requisitionItems = requisitionService.getPendingRequisitionItems(location, product)
        return requisitionItems.groupBy { it.requisition }.collectEntries { Requisition requisition, List<RequisitionItem> items ->
            [(requisition): [
                    picklistItemsByLot: requisition?.picklist?.getPicklistItemsByLot(product),
                    quantityRequested : items.sum { RequisitionItem item -> item.getQuantity() },
                    quantityRequired  : items.sum { RequisitionItem item -> item.calculateQuantityRequired() },
                    quantityPicked    : items.sum { RequisitionItem item -> item.calculateQuantityPicked() },
            ]]
        } as Map<Requisition, Map<String, Object>>
    }
}
