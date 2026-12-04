package org.pih.warehouse.inventory

import grails.testing.gorm.DataTest
import grails.testing.services.ServiceUnitTest
import spock.lang.Shared
import spock.lang.Specification
import spock.lang.Unroll

import org.pih.warehouse.core.Location
import org.pih.warehouse.order.Order
import org.pih.warehouse.order.OrderItem
import org.pih.warehouse.order.OrderItemStatusCode
import org.pih.warehouse.order.OrderService
import org.pih.warehouse.picklist.PicklistItem
import org.pih.warehouse.product.Product
import org.pih.warehouse.requisition.Requisition
import org.pih.warehouse.requisition.RequisitionItem
import org.pih.warehouse.requisition.RequisitionService
import org.pih.warehouse.shipping.Shipment
import org.pih.warehouse.shipping.ShipmentItem
import org.pih.warehouse.shipping.ShipmentService
import org.springframework.context.ApplicationContext

class InventoryServiceSpec extends Specification implements ServiceUnitTest<InventoryService>, DataTest {

    @Shared
    Shipment shipment1 = shipment('s1')

    @Shared
    Shipment shipment2 = shipment('s2')

    @Shared
    Order order1 = order('o1')

    @Shared
    Order order2 = order('o2')

    @Shared
    Requisition requisition1 = requisition('r1')

    @Shared
    Requisition requisition2 = requisition('r2')

    @Shared
    Date day1 = new Date(1_000L)

    @Shared
    Date day2 = new Date(2_000L)

    ShipmentService shipmentService = Stub()
    OrderService orderService = Stub()
    RequisitionService requisitionService = Stub()

    Location location = new Location()
    Product product = new Product()

    void setupSpec() {
        mockDomains(PicklistItem)
    }

    void setup() {
        service.applicationContext = Stub(ApplicationContext) {
            getBean('shipmentService') >> shipmentService
            getBean('orderService') >> orderService
        }
        service.requisitionService = requisitionService
    }

    @Unroll
    void 'should count #expected pending inbound when #description'() {
        given:
        shipmentService.getPendingInboundShipmentItems(location, product) >> pendingShipmentItems
        orderService.getPendingInboundOrderItems(location, product) >> pendingOrderItems

        expect:
        assert service.getPendingShipmentCounts(location, product).inbound == expected

        where:
        pendingShipmentItems                                   | pendingOrderItems                                                      || expected | description
        []                                                     | []                                                                     || 0        | 'nothing is coming in'
        [shipmentItem(shipment1)]                              | []                                                                     || 1        | 'there is one shipment'
        [shipmentItem(shipment1), shipmentItem(shipment1)]     | []                                                                     || 1        | 'one shipment has several items of the product'
        [shipmentItem(shipment1), shipmentItem(shipment2)]     | []                                                                     || 2        | 'there are two shipments'
        []                                                     | [orderItem(order1, day1)]                                              || 1        | 'there is one purchase order'
        []                                                     | [orderItem(order1, day1), orderItem(order1, day1)]                     || 1        | 'one purchase order has several items ready on the same day'
        []                                                     | [orderItem(order1, day1), orderItem(order1, day2)]                     || 2        | 'one purchase order has items ready on different days'
        []                                                     | [orderItem(order1, day1), orderItem(order2, day1)]                     || 2        | 'there are two purchase orders'
        []                                                     | [orderItem(order1, day1, OrderItemStatusCode.CANCELED)]                || 0        | 'the purchase order item is canceled'
        [shipmentItem(shipment1), shipmentItem(shipment2)]     | [orderItem(order1, day1)]                                              || 3        | 'there are both shipments and purchase orders'
    }

    @Unroll
    void 'should count #expected pending outbound when #description'() {
        given:
        requisitionService.getPendingRequisitionItems(location, product) >> pendingRequisitionItems

        expect:
        assert service.getPendingShipmentCounts(location, product).outbound == expected

        where:
        pendingRequisitionItems                                          || expected | description
        []                                                               || 0        | 'nothing is going out'
        [requisitionItem(requisition1)]                                  || 1        | 'there is one requisition'
        [requisitionItem(requisition1), requisitionItem(requisition1)]   || 1        | 'one requisition has several items of the product'
        [requisitionItem(requisition1), requisitionItem(requisition2)]   || 2        | 'there are two requisitions'
    }

    private static ShipmentItem shipmentItem(Shipment shipment) {
        return new ShipmentItem(shipment: shipment, quantity: 1)
    }

    private static OrderItem orderItem(Order order, Date actualReadyDate,
                                       OrderItemStatusCode statusCode = OrderItemStatusCode.PENDING) {
        return new OrderItem(order: order, actualReadyDate: actualReadyDate, quantity: 1, orderItemStatusCode: statusCode)
    }

    private static RequisitionItem requisitionItem(Requisition requisition) {
        return new RequisitionItem(requisition: requisition, quantity: 1)
    }

    private static Shipment shipment(String id) {
        Shipment shipment = new Shipment()
        shipment.id = id
        return shipment
    }

    private static Order order(String id) {
        Order order = new Order()
        order.id = id
        return order
    }

    private static Requisition requisition(String id) {
        Requisition requisition = new Requisition()
        requisition.id = id
        return requisition
    }
}
