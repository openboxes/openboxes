package org.pih.warehouse.api.regression.obaf.picking

import grails.validation.ValidationException
import spock.lang.PendingFeature

import org.pih.warehouse.api.PickTaskStatus
import org.pih.warehouse.api.regression.obaf.support.ObafTaskIntegrationSpec
import org.pih.warehouse.api.picking.SearchPickTaskCommand
import org.pih.warehouse.core.ActivityCode
import org.pih.warehouse.core.DeliveryTypeCode
import org.pih.warehouse.core.Location
import org.pih.warehouse.inventory.InventoryItem
import org.pih.warehouse.picking.PickTask
import org.pih.warehouse.picklist.Picklist
import org.pih.warehouse.picklist.PicklistItem
import org.pih.warehouse.requisition.Requisition
import org.pih.warehouse.requisition.RequisitionItem
import org.pih.warehouse.requisition.RequisitionStatus
import org.pih.warehouse.shipping.Shipment

/**
 * PickTaskService behaviour on a real database: start, pick, short pick, reallocate, drop to
 * staging, the order status that follows, and the stock moved when the facility tracks internal
 * transactions (bin -> tote on pick, tote -> staging lane on drop).
 */
class PickTaskIntegrationSpec extends ObafTaskIntegrationSpec {

    // ------------------------------------------------------------------ start

    void 'start: PENDING -> PICKING, assignee and dates recorded; the same assignee may start again'() {
        given:
        PickSite s = pickSite('PT-ST')
        PickOrder o = pickOrder(s, [5])
        String picker = person()

        when:
        Throwable first = pickPatch(o.taskIds[0], [action: 'start', assigneeId: picker])
        Throwable again = pickPatch(o.taskIds[0], [action: 'start', assigneeId: picker])
        Map t = pickTask(o.taskIds[0])

        then:
        first == null
        again == null
        t.status == 'PICKING'
        t.assignee == picker
        t.dateStarted != null
        status(o.requisitionId) == RequisitionStatus.PICKING
    }

    void 'start: a task already assigned to someone else is refused and stays theirs'() {
        given:
        PickSite s = pickSite('PT-ST2')
        PickOrder o = pickOrder(s, [5])
        String first = person()
        String second = person()
        pickPatch(o.taskIds[0], [action: 'start', assigneeId: first])

        when:
        Throwable refused = pickPatch(o.taskIds[0], [action: 'start', assigneeId: second])

        then:
        refused instanceof ValidationException
        refused.message.contains('already assigned')
        pickTask(o.taskIds[0]).assignee == first
    }

    void 'an unknown action or an unknown task is refused'() {
        given:
        PickSite s = pickSite('PT-UA')
        PickOrder o = pickOrder(s, [5])

        expect:
        pickPatch(o.taskIds[0], [action: 'explode']) instanceof UnsupportedOperationException
        pickPatch(o.taskIds[0], [:]) instanceof UnsupportedOperationException
        rootCause(pickPatch('no-such-task', [action: 'start'])) instanceof org.hibernate.ObjectNotFoundException
    }

    // ------------------------------------------------------------------ pick

    void 'pick: moves the required quantity from the bin into the tote, PICKED; the order is PICKED once every task is'() {
        given:
        PickSite s = pickSite('PT-PK')
        PickOrder o = pickOrder(s, [3, 4])
        String picker = person()

        when: 'the first of two tasks is picked'
        Throwable e1 = pickPatch(o.taskIds[0], [action: 'pick', outboundContainerId: s.tote, pickedById: picker])

        then: 'the signed-in user is recorded as the picker, whatever pickedById says'
        e1 == null
        pickTask(o.taskIds[0]).subMap(['status', 'quantityPicked', 'outboundContainer', 'pickedBy']) ==
                [status: 'PICKED', quantityPicked: 3, outboundContainer: 'TOTE', pickedBy: adminId()]
        onHand(s.dc, s.product) == [BIN: 17, ALT: 20, TOTE: 3]
        status(o.requisitionId) == RequisitionStatus.PICKING

        when: 'the second, addressed by the tote NUMBER instead of its id'
        String toteNumber = tx { Location.get(s.tote).locationNumber }
        Throwable e2 = pickPatch(o.taskIds[1], [action: 'pick', outboundContainerId: toteNumber, pickedById: picker])

        then:
        e2 == null
        onHand(s.dc, s.product) == [BIN: 13, ALT: 20, TOTE: 7]
        status(o.requisitionId) == RequisitionStatus.PICKED
    }

    void 'pick: an unknown tote, a tote of another facility, or one that is not an outbound container, holds no stock or serves another delivery type, is refused'() {
        given:
        PickSite s = pickSite('PT-PKW')
        PickOrder o = pickOrder(s, [2])
        String wrongLane = bin(s.dc, 'TOTE-PU', [org.pih.warehouse.core.ActivityCode.OUTBOUND_CONTAINER,
                                                  org.pih.warehouse.core.ActivityCode.HOLD_STOCK,
                                                  org.pih.warehouse.core.ActivityCode.DELIVERY_TYPE_PICKUP], false)
        String noHold = bin(s.dc, 'TOTE-NH', [org.pih.warehouse.core.ActivityCode.OUTBOUND_CONTAINER,
                                               org.pih.warehouse.core.ActivityCode.DELIVERY_TYPE_LOCAL_DELIVERY], false)
        String otherTote = pickSite('PT-PKW2').tote

        expect:
        pickPatch(o.taskIds[0], [action: 'pick', outboundContainerId: 'no-such-tote']).message.contains('does not exist')
        // no container is required unless the facility allows the bypass; a tote of another facility does not exist here
        pickPatch(o.taskIds[0], [action: 'pick']).message.contains('is required')
        pickPatch(o.taskIds[0], [action: 'pick', outboundContainerId: otherTote]).message.contains('does not exist')
        pickPatch(o.taskIds[0], [action: 'pick', outboundContainerId: s.alt]).message.contains('OUTBOUND_CONTAINER')
        pickPatch(o.taskIds[0], [action: 'pick', outboundContainerId: noHold]).message.contains('HOLD_STOCK')
        pickPatch(o.taskIds[0], [action: 'pick', outboundContainerId: wrongLane]).message.contains('DELIVERY_TYPE_LOCAL_DELIVERY')
        pickTask(o.taskIds[0]).status == 'PENDING'
        onHand(s.dc, s.product) == [BIN: 20, ALT: 20]
    }

    void 'pick at a facility without TRACK_INTERNAL_TRANSACTIONS records the pick but moves no stock'() {
        given:
        PickSite s = pickSite('PT-PKN', DeliveryTypeCode.LOCAL_DELIVERY, false)
        PickOrder o = pickOrder(s, [4])

        when:
        Throwable e = pickPatch(o.taskIds[0], [action: 'pick', outboundContainerId: s.tote, pickedById: person()])

        then:
        e == null
        pickTask(o.taskIds[0]).subMap(['status', 'quantityPicked', 'outboundContainer']) ==
                [status: 'PICKED', quantityPicked: 4, outboundContainer: 'TOTE']
        onHand(s.dc, s.product) == [BIN: 20, ALT: 20]
        status(o.requisitionId) == RequisitionStatus.PICKED
    }

    void 'pick: a pick that cannot be taken from the bin (not enough on hand) is refused and nothing changes'() {
        given:
        PickSite s = pickSite('PT-PKS', DeliveryTypeCode.LOCAL_DELIVERY, true, 2)
        PickOrder o = pickOrder(s, [5])

        when:
        Throwable e = pickPatch(o.taskIds[0], [action: 'pick', outboundContainerId: s.tote, pickedById: person()])

        then:
        e != null
        pickTask(o.taskIds[0]).status == 'PENDING'
        onHand(s.dc, s.product) == [BIN: 2, ALT: 2]
    }

    @PendingFeature(reason = 'PickTaskService.groovy:244-257 pick() always transfers quantityRequired and PickTaskStatus allows PICKED -> PICKED, so repeating a pick (a mobile retry) moves the same units into the tote again')
    void 'pick is idempotent: a second pick of a PICKED task moves no more stock'() {
        given:
        PickSite s = pickSite('PT-PK2')
        PickOrder o = pickOrder(s, [5])
        String picker = person()
        pickPatch(o.taskIds[0], [action: 'pick', outboundContainerId: s.tote, pickedById: picker])
        assert onHand(s.dc, s.product) == [BIN: 15, ALT: 20, TOTE: 5]

        when:
        pickPatch(o.taskIds[0], [action: 'pick', outboundContainerId: s.tote, pickedById: picker])

        then:
        onHand(s.dc, s.product) == [BIN: 15, ALT: 20, TOTE: 5]
        pickTask(o.taskIds[0]).quantityPicked == 5
    }

    @PendingFeature(reason = 'PickTaskService.groovy:248,255 pick() after a partial short pick transfers the full quantityRequired again and overwrites quantityPicked, so the tote ends up with more than the task requires')
    void 'pick after a partial short pick moves only what is still to pick'() {
        given:
        PickSite s = pickSite('PT-PK3')
        PickOrder o = pickOrder(s, [5])
        String picker = person()
        pickPatch(o.taskIds[0], [action: 'start', assigneeId: picker])
        pickPatch(o.taskIds[0], [action: 'short-pick', outboundContainerId: s.tote, quantityPicked: 2, pickedById: picker])
        assert onHand(s.dc, s.product) == [BIN: 18, ALT: 20, TOTE: 2]

        when:
        pickPatch(o.taskIds[0], [action: 'pick', outboundContainerId: s.tote, pickedById: picker])

        then:
        onHand(s.dc, s.product) == [BIN: 15, ALT: 20, TOTE: 5]
        pickTask(o.taskIds[0]).quantityPicked == 5
    }

    // ------------------------------------------------------------------ short pick

    void 'short pick without a reason: partial quantity moved, the task stays PICKING; the rest completes it'() {
        given:
        PickSite s = pickSite('PT-SP')
        PickOrder o = pickOrder(s, [5])
        String picker = person()
        pickPatch(o.taskIds[0], [action: 'start', assigneeId: picker])

        when:
        Throwable e1 = pickPatch(o.taskIds[0], [action: 'short-pick', outboundContainerId: s.tote, quantityPicked: 2, pickedById: picker])

        then:
        e1 == null
        pickTask(o.taskIds[0]).subMap(['status', 'quantityPicked', 'reasonCode']) == [status: 'PICKING', quantityPicked: 2, reasonCode: null]
        onHand(s.dc, s.product) == [BIN: 18, ALT: 20, TOTE: 2]

        when:
        Throwable e2 = pickPatch(o.taskIds[0], [action: 'short-pick', outboundContainerId: s.tote, quantityPicked: 3, pickedById: picker])

        then:
        e2 == null
        pickTask(o.taskIds[0]).subMap(['status', 'quantityPicked']) == [status: 'PICKED', quantityPicked: 5]
        onHand(s.dc, s.product) == [BIN: 15, ALT: 20, TOTE: 5]
        status(o.requisitionId) == RequisitionStatus.PICKED
    }

    void 'short pick with a reason code: what was picked is moved, the shorted quantity goes to lost and found, the task is PICKED with the shortage recorded'() {
        given:
        PickSite s = pickSite('PT-SPR')
        PickOrder o = pickOrder(s, [5])
        String picker = person()
        pickPatch(o.taskIds[0], [action: 'start', assigneeId: picker])

        when:
        Throwable e = pickPatch(o.taskIds[0], [action: 'short-pick', outboundContainerId: s.tote, quantityPicked: 3,
                                               pickedById: picker, reasonCode: 'STOCKOUT'])

        then:
        e == null
        pickTask(o.taskIds[0]).subMap(['status', 'quantityPicked', 'reasonCode']) == [status: 'PICKED', quantityPicked: 3, reasonCode: 'STOCKOUT']
        tx { PicklistItem.get(o.taskIds[0]).quantityCanceled } == 2
        onHand(s.dc, s.product) == [BIN: 15, ALT: 20, TOTE: 3, LNF: 2]
        status(o.requisitionId) == RequisitionStatus.PICKED
    }

    void 'short pick with a reason code at a facility without a lost and found location records the shortage without moving the shorted quantity'() {
        given:
        PickSite s = pickSite('PT-SPNL', DeliveryTypeCode.LOCAL_DELIVERY, true, 20, false)
        PickOrder o = pickOrder(s, [5])
        String picker = person()
        pickPatch(o.taskIds[0], [action: 'start', assigneeId: picker])

        when:
        Throwable e = pickPatch(o.taskIds[0], [action: 'short-pick', outboundContainerId: s.tote, quantityPicked: 3,
                                               pickedById: picker, reasonCode: 'STOCKOUT'])

        then:
        e == null
        pickTask(o.taskIds[0]).subMap(['status', 'quantityPicked', 'reasonCode']) == [status: 'PICKED', quantityPicked: 3, reasonCode: 'STOCKOUT']
        onHand(s.dc, s.product) == [BIN: 17, ALT: 20, TOTE: 3]
    }

    void 'short pick with a reason code without internal transactions: nothing goes to a tote, the shorted quantity still goes to lost and found'() {
        given:
        PickSite s = pickSite('PT-SPNI', DeliveryTypeCode.LOCAL_DELIVERY, false)
        PickOrder o = pickOrder(s, [5])
        String picker = person()
        pickPatch(o.taskIds[0], [action: 'start', assigneeId: picker])

        when:
        Throwable e = pickPatch(o.taskIds[0], [action: 'short-pick', outboundContainerId: s.tote, quantityPicked: 3,
                                               pickedById: picker, reasonCode: 'STOCKOUT'])

        then:
        e == null
        pickTask(o.taskIds[0]).subMap(['status', 'quantityPicked', 'reasonCode']) == [status: 'PICKED', quantityPicked: 3, reasonCode: 'STOCKOUT']
        onHand(s.dc, s.product) == [BIN: 18, ALT: 20, LNF: 2]
    }

    void 'short pick with a reason code moves no more to lost and found than is left in the bin'() {
        given:
        PickSite s = pickSite('PT-SPCAP', DeliveryTypeCode.LOCAL_DELIVERY, true, 3)
        PickOrder o = pickOrder(s, [5])
        String picker = person()
        pickPatch(o.taskIds[0], [action: 'start', assigneeId: picker])

        when:
        Throwable e = pickPatch(o.taskIds[0], [action: 'short-pick', outboundContainerId: s.tote, quantityPicked: 2,
                                               pickedById: picker, reasonCode: 'STOCKOUT'])

        then:
        e == null
        tx { PicklistItem.get(o.taskIds[0]).quantityCanceled } == 3
        onHand(s.dc, s.product) == [ALT: 3, TOTE: 2, LNF: 1]
    }

    void 'rolling back the pick tasks returns both the picked and the shorted quantity to the pick bin'() {
        given:
        PickSite s = pickSite('PT-SPRB')
        PickOrder o = pickOrder(s, [5])
        String picker = person()
        pickPatch(o.taskIds[0], [action: 'start', assigneeId: picker])
        pickPatch(o.taskIds[0], [action: 'short-pick', outboundContainerId: s.tote, quantityPicked: 3,
                                 pickedById: picker, reasonCode: 'STOCKOUT'])

        expect:
        onHand(s.dc, s.product) == [BIN: 15, ALT: 20, TOTE: 3, LNF: 2]

        when:
        tx { pickTaskService.rollbackPickTasks(Requisition.get(o.requisitionId)) }

        then:
        onHand(s.dc, s.product) == [BIN: 20, ALT: 20]
    }

    void 'short pick: more than the task still needs is refused and nothing moves'() {
        given:
        PickSite s = pickSite('PT-SPX')
        PickOrder o = pickOrder(s, [5])
        String picker = person()
        pickPatch(o.taskIds[0], [action: 'start', assigneeId: picker])

        when:
        Throwable e = pickPatch(o.taskIds[0], [action: 'short-pick', outboundContainerId: s.tote, quantityPicked: 6, pickedById: picker])

        then:
        e instanceof ValidationException
        pickTask(o.taskIds[0]).subMap(['status', 'quantityPicked']) == [status: 'PICKING', quantityPicked: 0]
        onHand(s.dc, s.product) == [BIN: 20, ALT: 20]
    }

    void 'short pick of zero with a reason on an untouched task: STAGED (terminal, nothing to stage), and every line short cancels the order'() {
        given:
        PickSite s = pickSite('PT-SP0')
        PickOrder o = pickOrder(s, [5])
        String picker = person()
        pickPatch(o.taskIds[0], [action: 'start', assigneeId: picker])

        when:
        Throwable e = pickPatch(o.taskIds[0], [action: 'short-pick', quantityPicked: 0, pickedById: picker, reasonCode: 'STOCKOUT'])

        then:
        e == null
        tx { PicklistItem.get(o.taskIds[0]).status } == 'STAGED'
        status(o.requisitionId) == RequisitionStatus.CANCELED
        onHand(s.dc, s.product) == [BIN: 15, ALT: 20, LNF: 5]
    }

    void 'short pick of zero with a reason on a task nobody started is refused (PENDING -> STAGED is not a transition)'() {
        given:
        PickSite s = pickSite('PT-SP0N')
        PickOrder o = pickOrder(s, [5])

        when:
        Throwable e = pickPatch(o.taskIds[0], [action: 'short-pick', quantityPicked: 0, pickedById: person(), reasonCode: 'STOCKOUT'])

        then:
        e instanceof IllegalStateException
        e.message == 'Invalid transition PENDING -> STAGED'
        pickTask(o.taskIds[0]).status == 'PENDING'
        status(o.requisitionId) == RequisitionStatus.PICKING
    }

    void 'short pick of zero with a reason after a partial pick: PICKED, the order goes on'() {
        given:
        PickSite s = pickSite('PT-SP02')
        PickOrder o = pickOrder(s, [5])
        String picker = person()
        pickPatch(o.taskIds[0], [action: 'start', assigneeId: picker])
        pickPatch(o.taskIds[0], [action: 'short-pick', outboundContainerId: s.tote, quantityPicked: 2, pickedById: picker])

        when:
        Throwable e = pickPatch(o.taskIds[0], [action: 'short-pick', quantityPicked: 0, pickedById: picker, reasonCode: 'STOCKOUT'])

        then:
        e == null
        pickTask(o.taskIds[0]).subMap(['status', 'quantityPicked', 'reasonCode']) == [status: 'PICKED', quantityPicked: 2, reasonCode: 'STOCKOUT']
        status(o.requisitionId) == RequisitionStatus.PICKED
        onHand(s.dc, s.product) == [BIN: 15, ALT: 20, TOTE: 2, LNF: 3]
    }

    void 'after a rollback the order is picked again on new picklist items, and a new shortage goes to lost and found again'() {
        given:
        PickSite s = pickSite('PT-SPRR')
        PickOrder o = pickOrder(s, [5])
        String picker = person()
        pickPatch(o.taskIds[0], [action: 'start', assigneeId: picker])
        pickPatch(o.taskIds[0], [action: 'short-pick', outboundContainerId: s.tote, quantityPicked: 3,
                                 pickedById: picker, reasonCode: 'STOCKOUT'])
        tx { pickTaskService.rollbackPickTasks(Requisition.get(o.requisitionId)) }

        when: 'the order is allocated again: a new picklist item (a new pick task) without a reason code'
        String taskId = tx {
            Requisition r = Requisition.get(o.requisitionId)
            PicklistItem item = new PicklistItem(requisitionItem: r.requisitionItems.first(),
                    inventoryItem: InventoryItem.get(s.lotId), binLocation: Location.get(s.bin),
                    quantity: 5, quantityPicked: 0, sortOrder: 0)
            r.picklist.addToPicklistItems(item)
            r.picklist.save(flush: true, failOnError: true)
            r.status = RequisitionStatus.PICKING
            r.save(flush: true, failOnError: true)
            return item.id
        } as String
        pickPatch(taskId, [action: 'start', assigneeId: picker])
        Throwable e = pickPatch(taskId, [action: 'short-pick', outboundContainerId: s.tote, quantityPicked: 3,
                                         pickedById: picker, reasonCode: 'STOCKOUT'])

        then:
        taskId != o.taskIds[0]
        e == null
        pickTask(taskId).subMap(['status', 'quantityPicked', 'reasonCode']) == [status: 'PICKED', quantityPicked: 3, reasonCode: 'STOCKOUT']
        onHand(s.dc, s.product) == [BIN: 15, ALT: 20, TOTE: 3, LNF: 2]
    }

    void 'a second short pick of a task already short-picked moves nothing more to lost and found'() {
        given:
        PickSite s = pickSite('PT-SPTW')
        PickOrder o = pickOrder(s, [5])
        String picker = person()
        pickPatch(o.taskIds[0], [action: 'start', assigneeId: picker])
        pickPatch(o.taskIds[0], [action: 'short-pick', outboundContainerId: s.tote, quantityPicked: 3,
                                 pickedById: picker, reasonCode: 'STOCKOUT'])

        when:
        Throwable e = pickPatch(o.taskIds[0], [action: 'short-pick', quantityPicked: 0, pickedById: picker, reasonCode: 'STOCKOUT'])

        then:
        e == null
        pickTask(o.taskIds[0]).subMap(['status', 'quantityPicked']) == [status: 'PICKED', quantityPicked: 3]
        onHand(s.dc, s.product) == [BIN: 15, ALT: 20, TOTE: 3, LNF: 2]
    }

    void 'a reason code stored by the web pick page (an allocation change) does not hide a short pick: the shortage goes to lost and found'() {
        given:
        PickSite s = pickSite('PT-SPWEB')
        PickOrder o = pickOrder(s, [5])
        String picker = person()
        tx {
            PicklistItem item = PicklistItem.get(o.taskIds[0])
            item.reasonCode = 'SUBSTITUTION'
            item.save(flush: true, failOnError: true)
        }
        pickPatch(o.taskIds[0], [action: 'start', assigneeId: picker])

        when:
        Throwable e = pickPatch(o.taskIds[0], [action: 'short-pick', quantityPicked: 0, pickedById: picker, reasonCode: 'STOCKOUT'])

        then:
        e == null
        tx { PicklistItem.get(o.taskIds[0]).reasonCode } == 'STOCKOUT'
        onHand(s.dc, s.product) == [BIN: 15, ALT: 20, LNF: 5]
    }

    void 'short pick of zero with no reason changes nothing'() {
        given:
        PickSite s = pickSite('PT-SP00')
        PickOrder o = pickOrder(s, [5])
        String picker = person()
        pickPatch(o.taskIds[0], [action: 'start', assigneeId: picker])

        when:
        Throwable e = pickPatch(o.taskIds[0], [action: 'short-pick', quantityPicked: 0, pickedById: picker])

        then:
        e == null
        pickTask(o.taskIds[0]).subMap(['status', 'quantityPicked']) == [status: 'PICKING', quantityPicked: 0]
    }

    // ------------------------------------------------------------------ reallocate

    void 'reallocate: the task is replaced by new pending tasks in the chosen bins'() {
        given:
        PickSite s = pickSite('PT-RA')
        PickOrder o = pickOrder(s, [5])

        when:
        List<String> newIds = tx {
            pickTaskService.reallocate(PickTask.get(o.taskIds[0]), [
                    [inventoryItem: [id: s.lotId], binLocation: [id: s.alt], quantity: 3],
                    [inventoryItem: [id: s.lotId], binLocation: [id: s.bin], quantity: 2],
            ])*.id
        } as List<String>

        then:
        tx { PicklistItem.get(o.taskIds[0]) } == null
        newIds.size() == 2
        newIds.collect { pickTask(it) }.collect { [it.location, it.quantityRequired, it.status] }.sort { it[0] } ==
                [['ALT', 3, 'PENDING'], ['BIN', 2, 'PENDING']]
    }

    void 'reallocate needs picklist items'() {
        given:
        PickSite s = pickSite('PT-RA0')
        PickOrder o = pickOrder(s, [5])

        when:
        tx { pickTaskService.reallocate(PickTask.get(o.taskIds[0]), []) }

        then:
        thrown(IllegalArgumentException)
        pickTask(o.taskIds[0]) != null
    }

    void 'reallocate refuses a picklist item without an inventory item and keeps the task'() {
        given:
        PickSite s = pickSite('PT-RAI')
        PickOrder o = pickOrder(s, [5])

        when: 'one of the new picks names no inventory item, another one that does not exist'
        Throwable missing = reallocateError(o.taskIds[0], [[binLocation: [id: s.alt], quantity: 5]])
        Throwable unknown = reallocateError(o.taskIds[0], [
                [inventoryItem: [id: s.lotId], binLocation: [id: s.alt], quantity: 2],
                [inventoryItem: [id: 'no-such-lot'], binLocation: [id: s.bin], quantity: 3],
        ])

        then: 'both are refused before anything is deleted or created'
        missing instanceof IllegalArgumentException
        missing.message.contains('inventory item')
        unknown instanceof IllegalArgumentException
        unknown.message.contains('no-such-lot')
        tx { PickTask.findAllByRequisitionItem(RequisitionItem.get(o.requisitionItemId))*.id } == o.taskIds
        pickTask(o.taskIds[0]).subMap(['status', 'location', 'quantityRequired']) == [status: 'PENDING', location: 'BIN', quantityRequired: 5]
    }

    void 'refreshing availability tolerates an allocated picklist item without an inventory item'() {
        given: 'a pending pick of the line from the alternative bin that names no lot'
        PickSite s = pickSite('PT-RANL')
        PickOrder o = pickOrder(s, [5])
        String lotless = tx {
            Picklist picklist = Picklist.get(o.picklistId)
            PicklistItem item = new PicklistItem(requisitionItem: RequisitionItem.get(o.requisitionItemId),
                    inventoryItem: null, binLocation: Location.get(s.alt), quantity: 2, quantityPicked: 0, sortOrder: 1)
            picklist.addToPicklistItems(item)
            picklist.save(flush: true, failOnError: true)
            return item.id
        } as String

        expect: 'its refresh event is scoped to the line\'s product, not the whole facility'
        tx { PicklistItem.get(lotless).associatedProducts } == [s.product]

        and: 'the refresh completes; only the pick with a lot is allocated against that lot (record stock also leaves a zero row with no bin and no lot)'
        onHand(s.dc, s.product) == [BIN: 20, ALT: 20]
        availability(s.dc, s.product).findAll { it.value[0] } == [(['BIN', s.lot]): [20, 15], (['ALT', s.lot]): [20, 20]]
    }

    Throwable reallocateError(String taskId, List picklistItems) {
        try {
            tx { pickTaskService.reallocate(PickTask.get(taskId), picklistItems) }
            return null
        } catch (Throwable t) {
            return t
        }
    }

    void 'reallocate does not check the new quantities against the line (characterised)'() {
        given:
        PickSite s = pickSite('PT-RAQ')
        PickOrder o = pickOrder(s, [5])

        when:
        List<Integer> quantities = tx {
            pickTaskService.reallocate(PickTask.get(o.taskIds[0]), [
                    [inventoryItem: [id: s.lotId], binLocation: [id: s.alt], quantity: 9],
            ])*.quantityRequired
        } as List<Integer>

        then:
        quantities == [9]
    }

    @PendingFeature(reason = 'PickTaskService.groovy:299-321 reallocate() deletes the picklist item whatever its status: a PICKED task (its stock already moved to the tote) is deleted and replaced by new pending picks, so the order is picked twice')
    void 'reallocate refuses a task that has already been picked'() {
        given:
        PickSite s = pickSite('PT-RAP')
        PickOrder o = pickOrder(s, [5])
        pickPatch(o.taskIds[0], [action: 'pick', outboundContainerId: s.tote, pickedById: person()])

        when:
        Throwable e = null
        try {
            tx {
                pickTaskService.reallocate(PickTask.get(o.taskIds[0]),
                        [[inventoryItem: [id: s.lotId], binLocation: [id: s.alt], quantity: 5]])
            }
        } catch (Throwable t) {
            e = t
        }

        then:
        e != null
        pickTask(o.taskIds[0]).status == 'PICKED'
    }

    // ------------------------------------------------------------------ drop to staging

    void 'drop: PICKED tasks in the tote move to the staging lane, STAGED; the order is STAGED once every task is'() {
        given:
        PickSite s = pickSite('PT-DR')
        PickOrder o = pickOrder(s, [3, 4])
        String picker = person()
        o.taskIds.each { pickPatch(it, [action: 'pick', outboundContainerId: s.tote, pickedById: picker]) }
        assert status(o.requisitionId) == RequisitionStatus.PICKED

        when:
        tx { pickTaskService.drop(s.tote, [action: 'drop', stagingLocationId: s.staging, stagedById: picker]) }

        then: 'the signed-in user is recorded as the user who staged them, whatever stagedById says'
        o.taskIds.collect { pickTask(it).subMap(['status', 'stagedBy']) } ==
                [[status: 'STAGED', stagedBy: adminId()], [status: 'STAGED', stagedBy: adminId()]]
        tx { PicklistItem.get(o.taskIds[0]).stagingLocation?.id } == s.staging
        onHand(s.dc, s.product) == [BIN: 13, ALT: 20, STAGE: 7]
        status(o.requisitionId) == RequisitionStatus.STAGED
    }

    void 'drop: an order with no shipment gets one when it is staged'() {
        given:
        PickSite s = pickSite('PT-DRS')
        PickOrder o = pickOrder(s, [3], [:], false)
        String picker = person()
        pickPatch(o.taskIds[0], [action: 'pick', outboundContainerId: s.tote, pickedById: picker])

        when:
        tx { pickTaskService.drop(s.tote, [action: 'drop', stagingLocationId: s.staging, stagedById: picker]) }

        then:
        status(o.requisitionId) == RequisitionStatus.STAGED
        tx { Shipment.findAllByRequisition(Requisition.get(o.requisitionId)).collect { it.shipmentItems*.quantity.sum() } } == [3]
    }

    void 'drop: an empty tote, a location that is not a staging lane, or an unknown action is refused'() {
        given:
        PickSite s = pickSite('PT-DRX')
        PickOrder o = pickOrder(s, [3])

        expect: 'nothing has been picked into the tote yet'
        dropError(s.tote, [action: 'drop', stagingLocationId: s.staging]).message.contains('No picked items')

        when:
        pickPatch(o.taskIds[0], [action: 'pick', outboundContainerId: s.tote, pickedById: person()])

        then:
        dropError(s.tote, [action: 'drop', stagingLocationId: s.alt]).message.contains('STAGING_LOCATION')
        dropError(s.tote, [action: 'drop', stagingLocationId: 'no-such-lane']).message == 'Staging location no-such-lane not found'
        dropError(s.tote, [action: 'drop', stagingLocationId: '']).message == 'Staging location is required'
        dropError(s.tote, [action: 'stack']) instanceof UnsupportedOperationException
        dropError('no-such-tote', [action: 'drop']) instanceof IllegalArgumentException
        pickTask(o.taskIds[0]).status == 'PICKED'
        onHand(s.dc, s.product) == [BIN: 17, ALT: 20, TOTE: 3]
    }

    void 'drop at a facility without TRACK_INTERNAL_TRANSACTIONS stages the picked tasks'() {
        given:
        PickSite s = pickSite('PT-DRN', DeliveryTypeCode.LOCAL_DELIVERY, false)
        PickOrder o = pickOrder(s, [3])
        String picker = person()
        pickPatch(o.taskIds[0], [action: 'pick', outboundContainerId: s.tote, pickedById: picker])

        when:
        Throwable e = dropError(s.tote, [action: 'drop', stagingLocationId: s.staging, stagedById: picker])

        then:
        e == null
        pickTask(o.taskIds[0]).status == 'STAGED'
        status(o.requisitionId) == RequisitionStatus.STAGED
    }

    Throwable dropError(String tote, Map data) {
        try {
            tx { pickTaskService.drop(tote, data) }
            return null
        } catch (Throwable t) {
            return t
        }
    }

    // ------------------------------------------------------------------ staged locations of an order

    void 'populateOrderStagedLocations: each order on the page gets the lanes its lines are staged in, most tasks first'() {
        given: 'two orders staged in the same two lanes, with the task counts the other way round'
        PickSite s = pickSite('PT-SL')
        String lane2 = bin(s.dc, 'LANE2', [ActivityCode.STAGING_LOCATION, ActivityCode.HOLD_STOCK, s.deliveryType.activityCode], false)
        PickOrder a = pickOrder(s, [1, 1, 1])
        PickOrder b = pickOrder(s, [1, 1, 1])
        pickAndDrop(s, a.taskIds[0..0], s.staging)
        pickAndDrop(s, a.taskIds[1..2], lane2)
        pickAndDrop(s, b.taskIds[0..1], s.staging)
        pickAndDrop(s, b.taskIds[2..2], lane2)

        expect:
        orderStagedLocations(s.dc) == [
                (a.requisitionId): [[lane: 'LANE2', taskCount: 2], [lane: 'STAGE', taskCount: 1]],
                (b.requisitionId): [[lane: 'STAGE', taskCount: 2], [lane: 'LANE2', taskCount: 1]],
        ]
    }

    void 'populateOrderStagedLocations: a zero-quantity short pick, STAGED with no staging location, is left out'() {
        given:
        PickSite s = pickSite('PT-SLZ')
        PickOrder o = pickOrder(s, [2, 3])
        String picker = person()
        pickAndDrop(s, o.taskIds[0..0], s.staging)
        pickPatch(o.taskIds[1], [action: 'start', assigneeId: picker])

        when:
        Throwable e = pickPatch(o.taskIds[1], [action: 'short-pick', quantityPicked: 0, pickedById: picker, reasonCode: 'STOCKOUT'])

        then:
        e == null
        tx { PicklistItem p = PicklistItem.get(o.taskIds[1]); [p.status, p.stagingLocation?.id] } == ['STAGED', null]
        orderStagedLocations(s.dc) == [(o.requisitionId): [[lane: 'STAGE', taskCount: 1]]]
    }

    void pickAndDrop(PickSite s, List<String> taskIds, String lane) {
        String picker = person()
        taskIds.each { assert pickPatch(it, [action: 'pick', outboundContainerId: s.tote, pickedById: picker]) == null }
        tx { pickTaskService.drop(s.tote, [action: 'drop', stagingLocationId: lane, stagedById: picker]) }
    }

    /** orderStagedLocations per order for all STAGED tasks of the depot, loaded like one page of the search endpoint. */
    Map<String, List<Map>> orderStagedLocations(String dc) {
        return tx {
            List<PickTask> tasks = pickTaskService.search(cmd(dc, [status: [PickTaskStatus.STAGED]]), new grails.web.servlet.mvc.GrailsParameterMap([:], null))
            pickTaskService.populateOrderStagedLocations(tasks)
            tasks.collectEntries { PickTask t ->
                [(t.requisition.id): t.orderStagedLocations.collect { [lane: prefixOf(it.location.name as String), taskCount: it.taskCount] }]
            }
        } as Map<String, List<Map>>
    }

    // ------------------------------------------------------------------ rollback

    void 'rollbackPickTasks: the picks are undone (stock back in the bin), the picklist cleared, the order back to VERIFYING'() {
        given:
        PickSite s = pickSite('PT-RB')
        PickOrder o = pickOrder(s, [3, 4])
        String picker = person()
        pickPatch(o.taskIds[0], [action: 'pick', outboundContainerId: s.tote, pickedById: picker])
        assert onHand(s.dc, s.product) == [BIN: 17, ALT: 20, TOTE: 3]

        when:
        boolean done = tx { pickTaskService.rollbackPickTasks(Requisition.get(o.requisitionId)) }

        then:
        done
        status(o.requisitionId) == RequisitionStatus.VERIFYING
        tx { PicklistItem.findAllByIdInList(o.taskIds) }.isEmpty()
        onHand(s.dc, s.product) == [BIN: 20, ALT: 20]
    }

    void 'rollbackPickTasks refuses an issued order'() {
        given:
        PickSite s = pickSite('PT-RBI')
        PickOrder o = pickOrder(s, [3])
        tx { Requisition r = Requisition.get(o.requisitionId); r.status = RequisitionStatus.ISSUED; r.save(flush: true, failOnError: true) }

        when:
        tx { pickTaskService.rollbackPickTasks(Requisition.get(o.requisitionId)) }

        then:
        thrown(IllegalStateException)
        tx { PicklistItem.get(o.taskIds[0]) } != null
    }

    // ------------------------------------------------------------------ search and counts

    SearchPickTaskCommand cmd(String dc, Map props = [:]) {
        return new SearchPickTaskCommand([facility: Location.get(dc)] + props)
    }

    List<String> search(String dc, Map props = [:], Map params = [:]) {
        return tx { pickTaskService.search(cmd(dc, props), new grails.web.servlet.mvc.GrailsParameterMap(params, null))*.id } as List<String>
    }

    void 'search: by default only PENDING and PICKING tasks of the facility, by priority then age'() {
        given:
        PickSite s = pickSite('PT-SE')
        PickOrder local = pickOrder(s, [2])
        PickOrder done = pickOrder(s, [2])
        pickPatch(done.taskIds[0], [action: 'pick', outboundContainerId: s.tote, pickedById: person()])
        PickOrder started = pickOrder(s, [2])
        pickPatch(started.taskIds[0], [action: 'start', assigneeId: person()])

        expect:
        search(s.dc) == [local.taskIds[0], started.taskIds[0]]
        search(s.dc, [status: [PickTaskStatus.PICKED]]) == [done.taskIds[0]]
        search(s.dc, [requisitionId: done.requestNumber]) == [done.taskIds[0]]
        search(s.dc, [requisitionId: done.requisitionId]) == [done.taskIds[0]]
        search(s.dc, [outboundContainerId: tx { Location.get(s.tote).locationNumber }]) == [done.taskIds[0]]
    }

    void 'search: ordersCount batches whole orders, skipping orders someone has started; assigneeId and excludeAssignedRequisitions'() {
        given:
        PickSite s = pickSite('PT-SB')
        PickOrder a = pickOrder(s, [1, 1])
        PickOrder b = pickOrder(s, [1])
        PickOrder c = pickOrder(s, [1])
        String picker = person()
        pickPatch(b.taskIds[0], [action: 'start', assigneeId: picker])

        expect:
        search(s.dc, [ordersCount: 1]) == a.taskIds
        search(s.dc, [ordersCount: 2]) as Set == (a.taskIds + c.taskIds) as Set
        search(s.dc, [assigneeId: picker]) == b.taskIds
        search(s.dc, [excludeAssignedRequisitions: true]) as Set == (a.taskIds + c.taskIds) as Set
    }

    void 'search: a PICKED-only search flags tasks whose picked stock is no longer in the tote'() {
        given:
        PickSite s = pickSite('PT-SI')
        PickOrder o = pickOrder(s, [3])
        pickPatch(o.taskIds[0], [action: 'pick', outboundContainerId: s.tote, pickedById: person()])

        when:
        Map before = tx { pickTaskService.search(cmd(s.dc, [status: [PickTaskStatus.PICKED]]), new grails.web.servlet.mvc.GrailsParameterMap([:], null)).collectEntries { [it.id, it.hasStockIssue] } } as Map
        tx {
            // the tote is emptied through a side channel (a stock transfer back to the bin)
            org.pih.warehouse.inventory.TransferStockCommand t = new org.pih.warehouse.inventory.TransferStockCommand(
                    location: Location.get(s.dc), binLocation: Location.get(s.tote), inventoryItem: InventoryItem.get(s.lotId),
                    quantity: 3, otherLocation: Location.get(s.dc), otherBinLocation: Location.get(s.bin), transferOut: true)
            inventoryService.transferStock(t)
        }
        onHand(s.dc, s.product)
        Map after = tx { pickTaskService.search(cmd(s.dc, [status: [PickTaskStatus.PICKED]]), new grails.web.servlet.mvc.GrailsParameterMap([:], null)).collectEntries { [it.id, it.hasStockIssue] } } as Map
        Map other = tx { pickTaskService.search(cmd(s.dc, [status: [PickTaskStatus.PICKED, PickTaskStatus.PENDING]]), new grails.web.servlet.mvc.GrailsParameterMap([:], null)).collectEntries { [it.id, it.hasStockIssue] } } as Map

        then:
        before == [(o.taskIds[0]): false]
        after == [(o.taskIds[0]): true]
        other == [(o.taskIds[0]): null]
    }

    void 'counts: distinct orders per delivery type with open tasks, every delivery type listed'() {
        given:
        PickSite s = pickSite('PT-CN')
        pickOrder(s, [1, 1])
        pickOrder(s, [1])
        PickOrder picked = pickOrder(s, [1])
        pickPatch(picked.taskIds[0], [action: 'pick', outboundContainerId: s.tote, pickedById: person()])

        when:
        List<Map> counts = tx { pickTaskService.countOrdersByDeliveryType(cmd(s.dc)) } as List<Map>

        then:
        counts*.deliveryTypeCode == DeliveryTypeCode.values()*.name()
        counts.find { it.deliveryTypeCode == 'LOCAL_DELIVERY' }.availableCount == 2
        counts.findAll { it.deliveryTypeCode != 'LOCAL_DELIVERY' }*.availableCount.every { it == 0 }
    }
}
