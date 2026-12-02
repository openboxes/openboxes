package org.pih.warehouse.api.regression.obaf.replenishment

import grails.validation.ValidationException
import groovy.json.JsonOutput
import io.restassured.RestAssured
import io.restassured.http.ContentType
import io.restassured.http.Cookie
import io.restassured.response.Response
import io.restassured.specification.RequestSpecification
import org.springframework.beans.factory.annotation.Autowired

import org.pih.warehouse.api.Replenishment
import org.pih.warehouse.api.ReplenishmentStatus
import org.pih.warehouse.api.regression.obaf.support.ObafTaskIntegrationSpec
import org.pih.warehouse.api.regression.support.RegressionRoleFixtures
import org.pih.warehouse.api.replenishment.SearchReplenishmentTaskCommand
import org.pih.warehouse.core.ActivityCode
import org.pih.warehouse.core.Location
import org.pih.warehouse.core.Person
import org.pih.warehouse.core.RoleType
import org.pih.warehouse.inventory.InventoryItem
import org.pih.warehouse.order.Order
import org.pih.warehouse.order.OrderItem
import org.pih.warehouse.order.OrderItemStatusCode
import org.pih.warehouse.order.OrderStatus
import org.pih.warehouse.order.OrderType
import org.pih.warehouse.order.OrderTypeCode
import org.pih.warehouse.picking.StagingLocationNotFoundException
import org.pih.warehouse.picklist.Picklist
import org.pih.warehouse.picklist.PicklistItem
import org.pih.warehouse.product.Product
import org.pih.warehouse.replenishment.ReplenishmentService
import org.pih.warehouse.replenishment.ReplenishmentTask
import org.pih.warehouse.replenishment.ReplenishmentTaskService

/**
 * ReplenishmentTaskService on a real database: the replenishment_task view, the lists to work on, start, pick, short
 * pick and drop to staging, and the stock moved when the facility tracks internal transactions (bin -> tote on pick,
 * tote -> staging lane on drop).
 *
 * Uses the picking site of the base spec: the replenishment picks from BIN to refill ALT (the destination bin).
 */
class ReplenishmentTaskIntegrationSpec extends ObafTaskIntegrationSpec {

    @Autowired
    ReplenishmentTaskService replenishmentTaskService

    @Autowired
    ReplenishmentService replenishmentService

    static class ReplenOrder {
        String orderId, orderNumber
        List<String> taskIds = []
    }

    /**
     * An APPROVED transfer order of the site's depot: one line per quantity, each from BIN into the destination bin
     * (ALT unless given; null makes a plain stock transfer line), with one picklist item (task) per line. Numbered with
     * the configured replenishment number prefix unless another is given (an ordinary stock transfer).
     */
    ReplenOrder replenOrder(PickSite s, List<Integer> quantities, String destinationBin = s.alt, String numberPrefix = null) {
        return tx {
            String n = uid()
            String prefix = numberPrefix ?: replenishmentTaskService.replenishmentService.replenishmentNumberPrefix
            Location facility = Location.get(s.dc)
            Order order = new Order(name: "Test replenishment ${n}".toString(), orderNumber: "${prefix}${n}".toString(),
                    orderType: OrderType.findByCode(OrderTypeCode.TRANSFER_ORDER.name()), status: OrderStatus.APPROVED,
                    origin: facility, destination: facility, orderedBy: Person.get('1'), dateOrdered: new Date())
            List<OrderItem> items = quantities.collect { Integer q ->
                OrderItem item = new OrderItem(product: Product.get(s.product), inventoryItem: InventoryItem.get(s.lotId),
                        quantity: q, quantityPerUom: 1, originBinLocation: Location.get(s.bin),
                        destinationBinLocation: destinationBin ? Location.get(destinationBin) : null,
                        orderItemStatusCode: OrderItemStatusCode.PENDING)
                order.addToOrderItems(item)
                item
            }
            order.save(flush: true, failOnError: true)

            Picklist picklist = new Picklist(name: order.name, order: order)
            items.eachWithIndex { OrderItem item, int i ->
                picklist.addToPicklistItems(new PicklistItem(orderItem: item, inventoryItem: item.inventoryItem,
                        binLocation: item.originBinLocation, quantity: item.quantity, quantityPicked: 0, sortOrder: i))
            }
            picklist.save(flush: true, failOnError: true)
            return new ReplenOrder(orderId: order.id, orderNumber: order.orderNumber,
                    taskIds: picklist.picklistItems.sort { it.sortOrder }*.id)
        } as ReplenOrder
    }

    Throwable replenPatch(String taskId, Map data) {
        try {
            tx { replenishmentTaskService.patch(taskId, data) }
            return null
        } catch (Throwable t) {
            return t
        }
    }

    Throwable drop(String containerId, String stagingLocationId) {
        try {
            tx {
                replenishmentTaskService.drop(Location.get(containerId), [action: 'drop', stagingLocationId: stagingLocationId])
            }
            return null
        } catch (Throwable t) {
            return t
        }
    }

    Map replenTask(String id) {
        return tx {
            ReplenishmentTask t = ReplenishmentTask.get(id)
            if (!t) {
                return null
            }
            [id               : t.id, status: t.status?.name(), orderId: t.order?.id, facility: t.facility?.id,
             location         : prefixOf(t.location?.name), destinationLocation: prefixOf(t.destinationLocation?.name),
             replenishmentContainer: prefixOf(t.replenishmentContainer?.name), stagingLocation: prefixOf(t.stagingLocation?.name),
             quantityRequired : t.quantityRequired as Integer, quantityPicked: t.quantityPicked as Integer,
             assignee         : t.assignee?.id, pickedBy: t.pickedBy?.id, stagedBy: t.stagedBy?.id,
             reasonCode       : t.reasonCode, identifier: t.identifier]
        } as Map
    }

    List<Map> lists(PickSite s, List<String> statuses = []) {
        return tx { replenishmentTaskService.listReplenishments(Location.get(s.dc), statuses) } as List<Map>
    }

    Map listOf(PickSite s, ReplenOrder o) {
        return lists(s).find { it.id == o.orderId }?.subMap(['status', 'tasksCount']) as Map
    }

    // ------------------------------------------------------------------ view

    void 'the view has a task per picklist item of a replenishment line, with its bins; plain stock transfer lines are left out'() {
        given:
        PickSite s = pickSite('RT-VW')
        ReplenOrder replen = replenOrder(s, [3])
        ReplenOrder transfer = replenOrder(s, [4], null)

        expect:
        replenTask(replen.taskIds[0]).subMap(['status', 'location', 'destinationLocation', 'quantityRequired', 'facility']) ==
                [status: 'PENDING', location: 'BIN', destinationLocation: 'ALT', quantityRequired: 3, facility: s.dc]
        replenTask(replen.taskIds[0]).identifier.startsWith('RT-')
        replenTask(transfer.taskIds[0]) == null
    }

    void 'search: the tasks of a list in the given statuses, by order id or number'() {
        given:
        PickSite s = pickSite('RT-SR')
        ReplenOrder o = replenOrder(s, [2, 3])
        replenPatch(o.taskIds[0], [action: 'start'])
        replenPatch(o.taskIds[0], [action: 'pick', replenishmentContainerId: s.tote])

        when:
        List<String> open = tx {
            replenishmentTaskService.search(new SearchReplenishmentTaskCommand(facility: Location.get(s.dc), orderId: o.orderNumber,
                    status: [org.pih.warehouse.api.PickTaskStatus.PENDING, org.pih.warehouse.api.PickTaskStatus.PICKING]))*.id
        } as List<String>
        List<String> all = tx {
            replenishmentTaskService.search(new SearchReplenishmentTaskCommand(facility: Location.get(s.dc), orderId: o.orderId,
                    status: org.pih.warehouse.api.PickTaskStatus.values() as List))*.id
        } as List<String>

        then:
        open == [o.taskIds[1]]
        all as Set == o.taskIds as Set
    }

    // ------------------------------------------------------------------ lists

    void 'lists: PENDING until a task is started, PICKING while tasks are open, PICKED while picks wait for staging, then gone'() {
        given:
        PickSite s = pickSite('RT-LS')
        ReplenOrder o = replenOrder(s, [2, 3])

        expect:
        listOf(s, o) == [status: 'PENDING', tasksCount: 2]

        when:
        replenPatch(o.taskIds[0], [action: 'start'])
        replenPatch(o.taskIds[0], [action: 'pick', replenishmentContainerId: s.tote])

        then:
        listOf(s, o) == [status: 'PICKING', tasksCount: 1]
        lists(s, ['PENDING']).every { it.id != o.orderId }

        when:
        replenPatch(o.taskIds[1], [action: 'start'])
        replenPatch(o.taskIds[1], [action: 'pick', replenishmentContainerId: s.tote])

        then:
        listOf(s, o) == [status: 'PICKED', tasksCount: 0]

        when:
        Throwable e = drop(s.tote, s.staging)

        then:
        e == null
        listOf(s, o) == null
    }

    // ------------------------------------------------------------------ start

    void 'start: PENDING -> PICKING for the signed-in user, who may start it again; a task assigned to someone else is refused'() {
        given:
        PickSite s = pickSite('RT-ST')
        ReplenOrder o = replenOrder(s, [5])
        ReplenOrder other = replenOrder(s, [5])
        String picker = person()

        when:
        Throwable first = replenPatch(o.taskIds[0], [action: 'start'])
        Throwable again = replenPatch(o.taskIds[0], [action: 'start'])

        then:
        first == null
        again == null
        replenTask(o.taskIds[0]).subMap(['status', 'assignee']) == [status: 'PICKING', assignee: adminId()]

        when: 'admin assigns a task to a picker, then tries to start it for themselves'
        Throwable assigned = replenPatch(other.taskIds[0], [action: 'start', assigneeId: picker])
        Throwable refused = replenPatch(other.taskIds[0], [action: 'start'])

        then:
        assigned == null
        refused instanceof ValidationException
        refused.message.contains('already assigned')
        replenTask(other.taskIds[0]).assignee == picker
    }

    // ------------------------------------------------------------------ pick

    void 'pick: moves the required quantity from the bin into the tote, PICKED, by the signed-in user'() {
        given:
        PickSite s = pickSite('RT-PK')
        ReplenOrder o = replenOrder(s, [3])
        replenPatch(o.taskIds[0], [action: 'start'])

        when:
        String toteNumber = tx { Location.get(s.tote).locationNumber }
        Throwable e = replenPatch(o.taskIds[0], [action: 'pick', replenishmentContainerId: toteNumber])

        then:
        e == null
        replenTask(o.taskIds[0]).subMap(['status', 'quantityPicked', 'replenishmentContainer', 'pickedBy']) ==
                [status: 'PICKED', quantityPicked: 3, replenishmentContainer: 'TOTE', pickedBy: adminId()]
        onHand(s.dc, s.product) == [BIN: 17, ALT: 20, TOTE: 3]
    }

    void 'pick: an unknown tote, one of another facility or a bin that is not a replenishment container is refused'() {
        given:
        PickSite s = pickSite('RT-PKW')
        ReplenOrder o = replenOrder(s, [2])
        String otherTote = pickSite('RT-PKW2').tote

        expect:
        replenPatch(o.taskIds[0], [action: 'pick', replenishmentContainerId: 'no-such-tote']).message.contains('does not exist')
        replenPatch(o.taskIds[0], [action: 'pick', replenishmentContainerId: otherTote]).message.contains('does not exist')
        replenPatch(o.taskIds[0], [action: 'pick', replenishmentContainerId: s.alt]).message.contains('OUTBOUND_CONTAINER')
        replenTask(o.taskIds[0]).status == 'PENDING'
        onHand(s.dc, s.product) == [BIN: 20, ALT: 20]
    }

    // ------------------------------------------------------------------ short pick

    void 'short pick with a reason: records the quantity and the reason, PICKED; the reason may be given as an object'() {
        given:
        PickSite s = pickSite('RT-SP')
        ReplenOrder o = replenOrder(s, [5])
        replenPatch(o.taskIds[0], [action: 'start'])

        when:
        Throwable e = replenPatch(o.taskIds[0], [action: 'short-pick', replenishmentContainerId: s.tote, quantityPicked: 2,
                                                 reasonCode: [name: 'DAMAGED']])

        then:
        e == null
        replenTask(o.taskIds[0]).subMap(['status', 'quantityPicked', 'reasonCode', 'replenishmentContainer', 'pickedBy']) ==
                [status: 'PICKED', quantityPicked: 2, reasonCode: 'DAMAGED', replenishmentContainer: 'TOTE', pickedBy: adminId()]
        onHand(s.dc, s.product) == [BIN: 18, ALT: 20, TOTE: 2]
    }

    void 'short pick of zero with a reason: nothing moves, STAGED (nothing to stage)'() {
        given:
        PickSite s = pickSite('RT-SZ')
        ReplenOrder o = replenOrder(s, [5])
        replenPatch(o.taskIds[0], [action: 'start'])

        when:
        Throwable e = replenPatch(o.taskIds[0], [action: 'short-pick', replenishmentContainerId: null, quantityPicked: 0,
                                                 reasonCode: 'INSUFFICIENT_QUANTITY_AVAILABLE'])

        then:
        e == null
        replenTask(o.taskIds[0]).subMap(['status', 'quantityPicked', 'reasonCode']) ==
                [status: 'STAGED', quantityPicked: 0, reasonCode: 'INSUFFICIENT_QUANTITY_AVAILABLE']
        onHand(s.dc, s.product) == [BIN: 20, ALT: 20]
    }

    void 'the rest of a task must go into the container its first picks went into'() {
        given: '2 of 5 picked into the tote, the task still open; a second tote at the depot'
        PickSite s = pickSite('RT-OC')
        String otherTote = bin(s.dc, 'TOTB', [ActivityCode.OUTBOUND_CONTAINER, ActivityCode.HOLD_STOCK], false)
        ReplenOrder o = replenOrder(s, [5])
        String taskId = o.taskIds[0]
        replenPatch(taskId, [action: 'start'])
        replenPatch(taskId, [action: 'short-pick', replenishmentContainerId: s.tote, quantityPicked: 2])

        when:
        Throwable pickElsewhere = replenPatch(taskId, [action: 'pick', replenishmentContainerId: otherTote])
        Throwable shortElsewhere = replenPatch(taskId, [action: 'short-pick', replenishmentContainerId: otherTote, quantityPicked: 1])

        then: 'refused, and the picks stay where they are'
        [pickElsewhere, shortElsewhere].every { it instanceof ValidationException && it.message.contains('pick the rest into it') }
        replenTask(taskId).subMap(['status', 'quantityPicked', 'replenishmentContainer']) ==
                [status: 'PICKING', quantityPicked: 2, replenishmentContainer: 'TOTE']
        onHand(s.dc, s.product) == [BIN: 18, ALT: 20, TOTE: 2]

        when: 'the rest goes into the same tote, which is then dropped'
        Throwable pickHere = replenPatch(taskId, [action: 'pick', replenishmentContainerId: s.tote])
        Throwable dropped = drop(s.tote, s.staging)

        then:
        pickHere == null
        dropped == null
        replenTask(taskId).subMap(['status', 'quantityPicked']) == [status: 'STAGED', quantityPicked: 5]
        onHand(s.dc, s.product) == [BIN: 15, ALT: 20, STAGE: 5]
    }

    void 'pick and short pick are refused once a task has left PENDING/PICKING, and nothing moves'() {
        given: 'a task shorted with a reason and a task picked in full'
        PickSite s = pickSite('RT-ND')
        ReplenOrder o = replenOrder(s, [5, 3])
        String shorted = o.taskIds[0], picked = o.taskIds[1]
        o.taskIds.each { replenPatch(it, [action: 'start']) }
        replenPatch(shorted, [action: 'short-pick', replenishmentContainerId: s.tote, quantityPicked: 2, reasonCode: 'DAMAGED'])
        replenPatch(picked, [action: 'pick', replenishmentContainerId: s.tote])
        Map before = onHand(s.dc, s.product)

        when:
        Throwable pickShorted = replenPatch(shorted, [action: 'pick', replenishmentContainerId: s.tote])
        Throwable shortShorted = replenPatch(shorted, [action: 'short-pick', replenishmentContainerId: s.tote, quantityPicked: 1,
                                                      reasonCode: 'DAMAGED'])
        Throwable pickAgain = replenPatch(picked, [action: 'pick', replenishmentContainerId: s.tote])

        then: 'the shortage stays recorded, the full pick is not repeated'
        [pickShorted, shortShorted, pickAgain].every { it instanceof ValidationException && it.message.contains('in status PICKED') }
        replenTask(shorted).subMap(['status', 'quantityPicked', 'reasonCode']) == [status: 'PICKED', quantityPicked: 2, reasonCode: 'DAMAGED']
        replenTask(picked).subMap(['status', 'quantityPicked']) == [status: 'PICKED', quantityPicked: 3]
        onHand(s.dc, s.product) == before
    }

    void 'a staged task takes no more picks'() {
        given:
        PickSite s = pickSite('RT-NS')
        ReplenOrder o = replenOrder(s, [3])
        replenPatch(o.taskIds[0], [action: 'start'])
        replenPatch(o.taskIds[0], [action: 'pick', replenishmentContainerId: s.tote])
        String stagingNumber = tx { Location.get(s.staging).locationNumber }
        assert drop(s.tote, stagingNumber) == null
        Map before = onHand(s.dc, s.product)

        when:
        Throwable e = replenPatch(o.taskIds[0], [action: 'pick', replenishmentContainerId: s.tote])

        then:
        e instanceof ValidationException
        e.message.contains('in status STAGED')
        replenTask(o.taskIds[0]).status == 'STAGED'
        onHand(s.dc, s.product) == before
    }

    void 'a task never started can be shorted to zero: STAGED with the reason, nothing moves'() {
        given:
        PickSite s = pickSite('RT-SZP')
        ReplenOrder o = replenOrder(s, [5])

        when: 'no start first, as pick and a short pick of some allow too'
        Throwable e = replenPatch(o.taskIds[0], [action: 'short-pick', replenishmentContainerId: null, quantityPicked: 0,
                                                 reasonCode: 'INSUFFICIENT_QUANTITY_AVAILABLE'])

        then:
        e == null
        replenTask(o.taskIds[0]).subMap(['status', 'quantityPicked', 'reasonCode']) ==
                [status: 'STAGED', quantityPicked: 0, reasonCode: 'INSUFFICIENT_QUANTITY_AVAILABLE']
        onHand(s.dc, s.product) == [BIN: 20, ALT: 20]
    }

    void 'a zero short sent again for a task already shorted to zero changes nothing'() {
        given:
        PickSite s = pickSite('RT-SZR')
        ReplenOrder o = replenOrder(s, [5])
        Map shortage = [action: 'short-pick', replenishmentContainerId: null, quantityPicked: 0, reasonCode: 'DAMAGED']
        assert replenPatch(o.taskIds[0], shortage) == null

        when:
        Throwable again = replenPatch(o.taskIds[0], shortage)

        then:
        again == null
        replenTask(o.taskIds[0]).subMap(['status', 'quantityPicked', 'reasonCode']) ==
                [status: 'STAGED', quantityPicked: 0, reasonCode: 'DAMAGED']
        onHand(s.dc, s.product) == [BIN: 20, ALT: 20]
    }

    void 'short pick of more than required is refused and moves nothing'() {
        given:
        PickSite s = pickSite('RT-SO')
        ReplenOrder o = replenOrder(s, [3])
        replenPatch(o.taskIds[0], [action: 'start'])

        when:
        Throwable e = replenPatch(o.taskIds[0], [action: 'short-pick', replenishmentContainerId: s.tote, quantityPicked: 4,
                                                 reasonCode: 'DAMAGED'])

        then:
        e instanceof ValidationException
        replenTask(o.taskIds[0]).subMap(['status', 'quantityPicked']) == [status: 'PICKING', quantityPicked: 0]
        onHand(s.dc, s.product) == [BIN: 20, ALT: 20]
    }

    // ------------------------------------------------------------------ drop

    void 'drop: the picks of the tote move to the staging lane once each, even two tasks of one lot, STAGED by the signed-in user'() {
        given:
        PickSite s = pickSite('RT-DR')
        ReplenOrder o = replenOrder(s, [3, 4])
        o.taskIds.each {
            replenPatch(it, [action: 'start'])
            replenPatch(it, [action: 'pick', replenishmentContainerId: s.tote])
        }

        when:
        String stagingNumber = tx { Location.get(s.staging).locationNumber }
        List<String> staged = tx {
            replenishmentTaskService.drop(Location.get(s.tote), [action: 'drop', stagingLocationId: stagingNumber])*.id
        } as List<String>

        then:
        staged as Set == o.taskIds as Set
        o.taskIds.every {
            replenTask(it).subMap(['status', 'stagingLocation', 'stagedBy']) ==
                    [status: 'STAGED', stagingLocation: 'STAGE', stagedBy: adminId()]
        }
        onHand(s.dc, s.product) == [BIN: 13, ALT: 20, STAGE: 7]
    }

    void 'drop: a staging location of another facility, a bin that is not a staging location, or an empty tote is refused'() {
        given:
        PickSite s = pickSite('RT-DW')
        ReplenOrder o = replenOrder(s, [3])
        String otherStaging = pickSite('RT-DW2').staging

        when:
        Throwable empty = drop(s.tote, s.staging)
        replenPatch(o.taskIds[0], [action: 'start'])
        replenPatch(o.taskIds[0], [action: 'pick', replenishmentContainerId: s.tote])
        Throwable other = drop(s.tote, otherStaging)
        Throwable notStaging = drop(s.tote, s.alt)

        then:
        empty instanceof IllegalStateException
        empty.message.contains('is empty')
        other instanceof StagingLocationNotFoundException
        notStaging.message.contains('STAGING_LOCATION')
        replenTask(o.taskIds[0]).status == 'PICKED'
        onHand(s.dc, s.product) == [BIN: 17, ALT: 20, TOTE: 3]
    }

    // ------------------------------------------------------------------ facility

    void 'a task of another facility is not found'() {
        given:
        PickSite s = pickSite('RT-FC')
        PickSite other = pickSite('RT-FC2')
        ReplenOrder o = replenOrder(s, [3])

        expect:
        tx { replenishmentTaskService.get(o.taskIds[0], Location.get(other.dc)) } == null
        rootCause(tx {
            try {
                replenishmentTaskService.patch(o.taskIds[0], [action: 'start'], Location.get(other.dc))
                null
            } catch (Throwable t) {
                t
            }
        } as Throwable) instanceof org.hibernate.ObjectNotFoundException
    }

    // ------------------------------------------------------------------ web completion

    void 'completing on the web moves what mobile picked from where it is now, and only the rest from the bins'() {
        given: 'staged in full, shorted to 2 with a reason (in the tote), shorted to zero, and not started'
        PickSite s = pickSite('RT-WC')
        ReplenOrder o = replenOrder(s, [3, 5, 4, 2])
        String staged = o.taskIds[0], shorted = o.taskIds[1], zero = o.taskIds[2]
        [staged, zero].each { replenPatch(it, [action: 'start']) }
        replenPatch(staged, [action: 'pick', replenishmentContainerId: s.tote])
        replenPatch(zero, [action: 'short-pick', replenishmentContainerId: null, quantityPicked: 0, reasonCode: 'DAMAGED'])
        assert drop(s.tote, s.staging) == null
        replenPatch(shorted, [action: 'start'])
        replenPatch(shorted, [action: 'short-pick', replenishmentContainerId: s.tote, quantityPicked: 2, reasonCode: 'DAMAGED'])

        expect:
        onHand(s.dc, s.product) == [BIN: 15, ALT: 20, TOTE: 2, STAGE: 3]

        when:
        Throwable e = complete(o)

        then: 'the destination gets 3 + 2 + 0 + 2; the bin gives only the 2 of the task not started'
        e == null
        onHand(s.dc, s.product) == [BIN: 13, ALT: 27]
        orderStatus(o) == OrderStatus.COMPLETED
    }

    void 'completing on the web is refused while a pick is in progress on mobile, and nothing moves'() {
        given:
        PickSite s = pickSite('RT-WP')
        ReplenOrder o = replenOrder(s, [3])
        replenPatch(o.taskIds[0], [action: 'start'])

        when:
        Throwable e = complete(o)

        then:
        e instanceof IllegalStateException
        e.message.contains('being picked on the mobile app')
        onHand(s.dc, s.product) == [BIN: 20, ALT: 20]
        orderStatus(o) == OrderStatus.APPROVED
    }

    /** Completes the replenishment as the web wizard does (status COMPLETED) */
    Throwable complete(ReplenOrder o) {
        try {
            tx {
                Replenishment replenishment = Replenishment.createFromOrder(Order.get(o.orderId))
                replenishment.status = ReplenishmentStatus.COMPLETED
                replenishmentService.completeReplenishment(replenishment)
            }
            return null
        } catch (Throwable t) {
            return t
        }
    }

    OrderStatus orderStatus(ReplenOrder o) {
        return tx { Order.get(o.orderId).status } as OrderStatus
    }

    // ------------------------------------------------------------------ stock transfers

    void 'a stock transfer into a bin is not a replenishment: not listed, searched, read, started or dropped'() {
        given: 'a replenishment and an ordinary stock transfer into the same bin, its pick already in the tote'
        PickSite s = pickSite('RT-ST')
        ReplenOrder replen = replenOrder(s, [3])
        ReplenOrder transfer = replenOrder(s, [4], s.alt, 'ST-')
        String transferTaskId = transfer.taskIds[0]
        tx {
            PicklistItem item = PicklistItem.get(transferTaskId)
            item.status = 'PICKED'
            item.outboundContainer = Location.get(s.tote)
            item.quantityPicked = 4
            item.save(flush: true, failOnError: true)
        }
        String username = "test-rt-st-${uid().toLowerCase()}"
        RegressionRoleFixtures.ensureUser(username, [], [(s.dc): [RoleType.ROLE_ASSISTANT]])
        Cookie session = login(username, s.dc)
        String tasks = "/api/facilities/${s.dc}/replenishment-tasks"

        expect: 'the view holds both: telling them apart is left to the service'
        replenTask(transferTaskId) != null

        and: 'discovery: lists and search know only the replenishment'
        lists(s)*.id.contains(replen.orderId)
        !lists(s)*.id.contains(transfer.orderId)
        tx {
            replenishmentTaskService.search(new SearchReplenishmentTaskCommand(facility: Location.get(s.dc),
                    status: [org.pih.warehouse.api.PickTaskStatus.PENDING, org.pih.warehouse.api.PickTaskStatus.PICKED]))*.id
        } as List == replen.taskIds
        tx {
            replenishmentTaskService.search(new SearchReplenishmentTaskCommand(facility: Location.get(s.dc), orderId: transfer.orderNumber))
        } == []

        and: 'direct lookups: not found'
        tx { replenishmentTaskService.get(transferTaskId, Location.get(s.dc)) } == null
        rootCause(replenPatch(transferTaskId, [action: 'start'])) instanceof org.hibernate.ObjectNotFoundException
        send(session, 'GET', "${tasks}/${transferTaskId}").statusCode == 404
        send(session, 'PATCH', "${tasks}/${transferTaskId}", [action: 'start']).statusCode == 404
        !send(session, 'GET', "/api/facilities/${s.dc}/replenishments").body().asString().contains(transfer.orderNumber)

        and: 'its pick is not in the tote as far as a drop goes: the tote is empty, nothing moves'
        drop(s.tote, s.staging).message.contains('is empty')
        tx { PicklistItem.get(transferTaskId).status } == 'PICKED'
        tx { PicklistItem.get(transferTaskId).quantityPicked } == 4
    }

    void 'the configured replenishment number prefix decides which lists are replenishments'() {
        given:
        config.set('openboxes.stockTransfer.binReplenishment.prefix', 'RPL-')
        PickSite s = pickSite('RT-PFX')
        ReplenOrder configured = replenOrder(s, [2])
        ReplenOrder formerPrefix = replenOrder(s, [2], s.alt, 'R-')

        expect:
        configured.orderNumber.startsWith('RPL-')
        tx { replenishmentTaskService.get(configured.taskIds[0]) } != null
        tx { replenishmentTaskService.get(formerPrefix.taskIds[0]) } == null
        lists(s)*.id == [configured.orderId]
    }

    void 'invalid requests answer 400 with the reason; an unknown staging location still answers 404'() {
        given: 'a started task and a worker at the facility'
        PickSite s = pickSite('RT-400')
        ReplenOrder o = replenOrder(s, [3])
        String taskId = o.taskIds[0]
        replenPatch(taskId, [action: 'start'])
        String username = "test-rt-400-${uid().toLowerCase()}"
        RegressionRoleFixtures.ensureUser(username, [], [(s.dc): [RoleType.ROLE_ASSISTANT]])
        Cookie session = login(username, s.dc)
        String task = "/api/facilities/${s.dc}/replenishment-tasks/${taskId}"
        String container = "/api/facilities/${s.dc}/replenishment-tasks/containers/${s.tote}"
        Closure<Boolean> answers400 = { Response r, String reason ->
            r.statusCode == 400 && r.jsonPath().getInt('errorCode') == 400 && r.jsonPath().getString('errorMessage').contains(reason)
        }

        expect: 'a task request (errorMessage carries the reason, as the mobile app shows it)'
        answers400(send(session, 'PATCH', task, [action: 'bogus']), 'Unsupported action: bogus')
        answers400(send(session, 'PATCH', task, [action: 'short-pick', replenishmentContainerId: s.tote, quantityPicked: -1]),
                'zero or more')
        answers400(send(session, 'PATCH', task, [action: 'pick', replenishmentContainerId: 'no-such-tote']), 'does not exist')
        answers400(send(session, 'PATCH', task, [action: 'pick', replenishmentContainerId: s.alt]), 'OUTBOUND_CONTAINER')

        and: 'a container request'
        answers400(send(session, 'PATCH', container, [action: 'bogus']), 'Unsupported action: bogus')
        answers400(send(session, 'PATCH', container, [action: 'drop', stagingLocationId: s.alt]), 'STAGING_LOCATION')
        send(session, 'PATCH', container, [action: 'drop', stagingLocationId: 'no-such-lane']).statusCode == 404

        and: 'nothing changed'
        replenTask(taskId).subMap(['status', 'quantityPicked']) == [status: 'PICKING', quantityPicked: 0]
        onHand(s.dc, s.product) == [BIN: 20, ALT: 20]
    }

    void 'a user without a role at the facility gets none of its tasks through the generic REST routes'() {
        given: 'a Browser at another facility only, signed in there'
        PickSite s = pickSite('RT-REST')
        String elsewhere = depot('RT-REST2')
        ReplenOrder o = replenOrder(s, [3])
        String taskId = o.taskIds[0]
        String username = "test-rt-rest-${uid().toLowerCase()}"
        RegressionRoleFixtures.ensureUser(username, [], [(elsewhere): [RoleType.ROLE_BROWSER]])
        Cookie session = login(username, elsewhere)
        String tasks = "/api/facilities/${s.dc}/replenishment-tasks"

        when: 'the routes that reached the actions inherited from RestfulController (index, show, update, delete)'
        List<Response> responses = [
                send(session, 'GET', '/replenishmentTaskApi/index'),
                send(session, 'GET', "/replenishmentTaskApi/show/${taskId}"),
                // methods missing from the replenishment mappings fall through to the default action
                send(session, 'POST', tasks, [:]),
                send(session, 'GET', "${tasks}/containers/${s.tote}"),
                send(session, 'GET', '/api/replenishmentTasks'), // the list action, without a facility
                send(session, 'PUT', "/api/replenishmentTasks/${taskId}", [:]),
                send(session, 'DELETE', "/api/replenishmentTasks/${taskId}")
        ]

        then: 'none answers with the tasks (their JSON holds the list number), and the task is untouched'
        responses.every { Response r -> r.statusCode >= 300 && !r.body().asString().contains(o.orderNumber) }
        replenTask(taskId).status == 'PENDING'

        and: 'the facility-checked routes refuse the user'
        send(session, 'GET', tasks).statusCode == 403
        send(session, 'GET', "${tasks}/${taskId}").statusCode == 403
    }

    /** Signs in through POST /api/login at the location, and returns the session cookie. */
    private Cookie login(String username, String locationId) {
        Map body = [username: username, password: RegressionRoleFixtures.PASSWORD, location: locationId]
        Response r = request(null).body(JsonOutput.toJson(body)).post('/api/login')
        assert r.statusCode == 200: "login as ${username} failed: ${r.statusCode}"
        return r.getDetailedCookie('JSESSIONID')
    }

    private Response send(Cookie session, String method, String path, Map body = null) {
        RequestSpecification spec = request(session)
        if (body != null) {
            spec.body(JsonOutput.toJson(body))
        }
        return spec.request(method, path)
    }

    private RequestSpecification request(Cookie session) {
        RequestSpecification spec = RestAssured.given()
                .port(serverPort)
                .basePath('/openboxes')
                .redirects().follow(false)
                .accept(ContentType.JSON)
                .contentType(ContentType.JSON)
                .header('X-Requested-With', 'XMLHttpRequest')
        if (session) {
            spec.cookie(session)
        }
        return spec
    }
}
