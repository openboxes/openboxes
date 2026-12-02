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
import org.pih.warehouse.core.DeliveryTypeCode
import org.pih.warehouse.core.Location
import org.pih.warehouse.core.RoleType
import org.pih.warehouse.core.User
import org.pih.warehouse.order.Order
import org.pih.warehouse.order.OrderStatus
import org.pih.warehouse.picking.StagingLocationNotFoundException
import org.pih.warehouse.picklist.PicklistItem
import org.pih.warehouse.replenishment.ReplenishmentService
import org.pih.warehouse.replenishment.ReplenishmentTask

/**
 * ReplenishmentTaskService on a real database: the replenishment_task view, the lists to work on, start, pick, short
 * pick and drop to staging, and the stock moved when the facility tracks internal transactions (bin -> tote on pick,
 * tote -> staging lane on drop).
 *
 * Uses the picking site of the base spec: the replenishment picks from BIN to refill ALT (the destination bin).
 */
class ReplenishmentTaskIntegrationSpec extends ObafTaskIntegrationSpec {

    @Autowired
    ReplenishmentService replenishmentService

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

    /** The tasks of the order (view rows), the original ones first, then those reallocated. */
    List<Map> tasksOf(ReplenOrder o) {
        List<String> ids = tx {
            ReplenishmentTask.findAllByOrder(Order.get(o.orderId))*.id
        } as List<String>
        return ids.collect { replenTask(it) }.sort { o.taskIds.contains(it.id) ? o.taskIds.indexOf(it.id) : o.taskIds.size() }
    }

    List<Map> lists(PickSite s, List<String> statuses = []) {
        return tx { replenishmentTaskService.listReplenishments(Location.get(s.dc), statuses) } as List<Map>
    }

    Map listOf(PickSite s, ReplenOrder o) {
        return lists(s).find { it.id == o.orderId }?.subMap(['status', 'tasksCount', 'openTasksCount']) as Map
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
        listOf(s, o) == [status: 'PENDING', tasksCount: 2, openTasksCount: 2]

        when:
        replenPatch(o.taskIds[0], [action: 'start'])
        replenPatch(o.taskIds[0], [action: 'pick', replenishmentContainerId: s.tote])

        then:
        listOf(s, o) == [status: 'PICKING', tasksCount: 2, openTasksCount: 1]
        lists(s, ['PENDING']).every { it.id != o.orderId }

        when:
        replenPatch(o.taskIds[1], [action: 'start'])
        replenPatch(o.taskIds[1], [action: 'pick', replenishmentContainerId: s.tote])

        then:
        listOf(s, o) == [status: 'PICKED', tasksCount: 2, openTasksCount: 0]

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

    void 'short pick with a reason: records the quantity and the reason, PICKED, the shortage goes to lost and found; the reason may be given as an object'() {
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
        // the 3 not found are held in lost and found; ALT is the destination, so nothing is reallocated
        onHand(s.dc, s.product) == [BIN: 15, ALT: 20, TOTE: 2, LNF: 3]
        tasksOf(o).size() == 1
    }

    void 'short pick of zero with a reason: nothing is picked, the 5 go to lost and found, STAGED (nothing to stage)'() {
        given:
        PickSite s = pickSite('RT-SZ')
        ReplenOrder o = replenOrder(s, [5])
        replenPatch(o.taskIds[0], [action: 'start'])

        when:
        Throwable e = replenPatch(o.taskIds[0], [action: 'short-pick', replenishmentContainerId: null, quantityPicked: 0,
                                                 reasonCode: 'INSUFFICIENT_QUANTITY_AVAILABLE'])

        then: 'the list has nothing left to do, so it is completed and its task leaves the view'
        e == null
        pick(o.taskIds[0]) == [status: 'STAGED', quantityPicked: 0, reasonCode: 'INSUFFICIENT_QUANTITY_AVAILABLE']
        orderStatus(o) == OrderStatus.COMPLETED
        replenTask(o.taskIds[0]) == null
        onHand(s.dc, s.product) == [BIN: 15, ALT: 20, LNF: 5]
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

    void 'a task never started can be shorted to zero: STAGED with the reason, the shortage held in lost and found'() {
        given:
        PickSite s = pickSite('RT-SZP')
        ReplenOrder o = replenOrder(s, [5])

        when: 'no start first, as pick and a short pick of some allow too'
        Throwable e = replenPatch(o.taskIds[0], [action: 'short-pick', replenishmentContainerId: null, quantityPicked: 0,
                                                 reasonCode: 'INSUFFICIENT_QUANTITY_AVAILABLE'])

        then: 'nothing is left to do, so the list completes (and leaves the replenishment_task view)'
        e == null
        pick(o.taskIds[0]) == [status: 'STAGED', quantityPicked: 0, reasonCode: 'INSUFFICIENT_QUANTITY_AVAILABLE']
        orderStatus(o) == OrderStatus.COMPLETED
        onHand(s.dc, s.product) == [BIN: 15, ALT: 20, LNF: 5]
    }

    void 'a zero short sent again for a task already shorted to zero changes nothing'() {
        given: 'a list with another task to pick, so it stays open'
        PickSite s = pickSite('RT-SZR')
        ReplenOrder o = replenOrder(s, [5, 3])
        Map shortage = [action: 'short-pick', replenishmentContainerId: null, quantityPicked: 0, reasonCode: 'DAMAGED']
        assert replenPatch(o.taskIds[0], shortage) == null

        when:
        Throwable again = replenPatch(o.taskIds[0], shortage)

        then: 'the shortage is held in lost and found once'
        again == null
        replenTask(o.taskIds[0]).subMap(['status', 'quantityPicked', 'reasonCode']) ==
                [status: 'STAGED', quantityPicked: 0, reasonCode: 'DAMAGED']
        orderStatus(o) == OrderStatus.APPROVED
        onHand(s.dc, s.product) == [BIN: 15, ALT: 20, LNF: 5]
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

    // ------------------------------------------------------------------ shortage: hold and reallocate

    void 'shortage: the quantity not found is held in lost and found, and a new task picks it from another bin'() {
        given: 'a replenishment of DISP, with stock in BIN and ALT'
        PickSite s = pickSite('RT-SH')
        String disp = bin(s.dc, 'DISP')
        ReplenOrder o = replenOrder(s, [5], disp)
        replenPatch(o.taskIds[0], [action: 'start'])

        when:
        Throwable e = replenPatch(o.taskIds[0], [action: 'short-pick', replenishmentContainerId: s.tote, quantityPicked: 2,
                                                 reasonCode: 'DIFFERENT_LOCATION'])

        then:
        e == null
        onHand(s.dc, s.product) == [BIN: 15, ALT: 20, TOTE: 2, LNF: 3]

        and: 'a PENDING task of the same order picks the 3 from ALT, and the list has it to pick'
        List<Map> reallocated = tasksOf(o).findAll { it.id != o.taskIds[0] }
        reallocated*.subMap(['status', 'location', 'destinationLocation', 'quantityRequired']) ==
                [[status: 'PENDING', location: 'ALT', destinationLocation: 'DISP', quantityRequired: 3]]
        listOf(s, o) == [status: 'PICKING', tasksCount: 2, openTasksCount: 1]
    }

    void 'shortage: neither the bin that came up short nor the bin being replenished is reallocated from'() {
        given: 'a replenishment of ALT, whose only other stock is in BIN'
        PickSite s = pickSite('RT-SX')
        ReplenOrder o = replenOrder(s, [5])
        replenPatch(o.taskIds[0], [action: 'start'])

        when:
        Throwable e = replenPatch(o.taskIds[0], [action: 'short-pick', replenishmentContainerId: null, quantityPicked: 0,
                                                 reasonCode: 'INSUFFICIENT_QUANTITY_AVAILABLE'])

        then: 'no task is created; with nothing left to do the list is completed'
        e == null
        tx { PicklistItem.findAllByOrderItem(PicklistItem.get(o.taskIds[0]).orderItem)*.id } == o.taskIds
        orderStatus(o) == OrderStatus.COMPLETED
        listOf(s, o) == null
    }

    void 'shortage: only what is left in the bin is held, and only what is available elsewhere is reallocated'() {
        given: '4 in BIN and 4 in ALT, 6 to replenish'
        PickSite s = pickSite('RT-SC', DeliveryTypeCode.LOCAL_DELIVERY, true, 4)
        String disp = bin(s.dc, 'DISP')
        ReplenOrder o = replenOrder(s, [6], disp)
        replenPatch(o.taskIds[0], [action: 'start'])

        when:
        Throwable e = replenPatch(o.taskIds[0], [action: 'short-pick', replenishmentContainerId: null, quantityPicked: 0,
                                                 reasonCode: 'INSUFFICIENT_QUANTITY_AVAILABLE'])

        then:
        e == null
        onHand(s.dc, s.product) == [ALT: 4, LNF: 4]
        tasksOf(o).findAll { it.id != o.taskIds[0] }*.subMap(['location', 'quantityRequired']) ==
                [[location: 'ALT', quantityRequired: 4]]
    }

    void 'shortage at a facility without lost and found: nothing is held, the shortage is still reallocated'() {
        given:
        PickSite s = pickSite('RT-SN', DeliveryTypeCode.LOCAL_DELIVERY, true, 20, false)
        String disp = bin(s.dc, 'DISP')
        ReplenOrder o = replenOrder(s, [5], disp)
        replenPatch(o.taskIds[0], [action: 'start'])

        when:
        Throwable e = replenPatch(o.taskIds[0], [action: 'short-pick', replenishmentContainerId: s.tote, quantityPicked: 2,
                                                 reasonCode: 'DAMAGED'])

        then:
        e == null
        onHand(s.dc, s.product) == [BIN: 18, ALT: 20, TOTE: 2]
        tasksOf(o).findAll { it.id != o.taskIds[0] }*.subMap(['location', 'quantityRequired']) ==
                [[location: 'ALT', quantityRequired: 3]]
    }

    void 'a short pick without a reason is no shortage, and a shortage is handled once'() {
        given:
        PickSite s = pickSite('RT-S1')
        String disp = bin(s.dc, 'DISP')
        ReplenOrder o = replenOrder(s, [5], disp)
        replenPatch(o.taskIds[0], [action: 'start'])

        when: 'part is picked without a reason: the task stays open'
        Throwable partial = replenPatch(o.taskIds[0], [action: 'short-pick', replenishmentContainerId: s.tote, quantityPicked: 1])

        then:
        partial == null
        replenTask(o.taskIds[0]).status == 'PICKING'
        onHand(s.dc, s.product) == [BIN: 19, ALT: 20, TOTE: 1]
        tasksOf(o).size() == 1

        when: 'the rest is reported short, then reported short again'
        Throwable first = replenPatch(o.taskIds[0], [action: 'short-pick', replenishmentContainerId: null, quantityPicked: 0,
                                                     reasonCode: 'DAMAGED'])
        Throwable again = replenPatch(o.taskIds[0], [action: 'short-pick', replenishmentContainerId: null, quantityPicked: 0,
                                                     reasonCode: 'DAMAGED'])

        then: 'the 4 are held and reallocated once'
        first == null
        again == null
        replenTask(o.taskIds[0]).status == 'PICKED'
        onHand(s.dc, s.product) == [BIN: 15, ALT: 20, TOTE: 1, LNF: 4]
        tasksOf(o).findAll { it.id != o.taskIds[0] }*.quantityRequired == [4]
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

    void 'drop: a staging lane not set aside for bin replenishment (an outbound lane) is refused'() {
        given:
        PickSite s = pickSite('RT-DB')
        ReplenOrder o = replenOrder(s, [3])
        String outboundLane = bin(s.dc, 'OUTSTAGE', [ActivityCode.STAGING_LOCATION, ActivityCode.HOLD_STOCK], false)
        replenPatch(o.taskIds[0], [action: 'start'])
        replenPatch(o.taskIds[0], [action: 'pick', replenishmentContainerId: s.tote])

        when:
        Throwable e = drop(s.tote, outboundLane)

        then:
        e instanceof ValidationException
        e.message.contains('BIN_REPLENISHMENT')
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

    void 'completing on the web is refused while a list is worked on mobile: a pick in progress, in a container or staged'() {
        given: 'three lists: one started, one picked into the tote, one picked and staged'
        PickSite s = pickSite('RT-WR')
        ReplenOrder started = replenOrder(s, [2])
        ReplenOrder picked = replenOrder(s, [3])
        ReplenOrder staged = replenOrder(s, [4])
        [started, picked, staged].each { replenPatch(it.taskIds[0], [action: 'start']) }
        replenPatch(staged.taskIds[0], [action: 'pick', replenishmentContainerId: s.tote])
        assert drop(s.tote, s.staging) == null
        replenPatch(picked.taskIds[0], [action: 'pick', replenishmentContainerId: s.tote])
        Map before = onHand(s.dc, s.product)

        when:
        List<Throwable> refusals = [started, picked, staged].collect { complete(it) }

        then: 'their picks reach the bins through putaway, so nothing moves here'
        refusals.every { it instanceof IllegalStateException && it.message.contains('through putaway') }
        onHand(s.dc, s.product) == before
        [started, picked, staged].every { orderStatus(it) == OrderStatus.APPROVED }
    }

    void 'completing on the web moves a list not worked on mobile from its bins, and nothing for a pick shorted to zero'() {
        given: 'one task untouched, one shorted to zero (its 4 held in lost and found)'
        PickSite s = pickSite('RT-WC')
        ReplenOrder o = replenOrder(s, [3, 4])
        replenPatch(o.taskIds[1], [action: 'short-pick', replenishmentContainerId: null, quantityPicked: 0, reasonCode: 'DAMAGED'])

        expect:
        onHand(s.dc, s.product) == [BIN: 16, ALT: 20, LNF: 4]

        when:
        Throwable e = complete(o)

        then:
        e == null
        onHand(s.dc, s.product) == [BIN: 13, ALT: 23, LNF: 4]
        orderStatus(o) == OrderStatus.COMPLETED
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

    // ------------------------------------------------------------------ list completion

    OrderStatus orderStatus(ReplenOrder o) {
        return tx { Order.get(o.orderId).status } as OrderStatus
    }

    /** The picklist item of a task, readable after its order completed and its task left the replenishment_task view */
    Map pick(String id) {
        return tx {
            PicklistItem item = PicklistItem.get(id)
            [status: item.status, quantityPicked: item.quantityPicked as Integer, reasonCode: item.reasonCode]
        } as Map
    }

    void 'a list shorted to zero is completed: nothing is left to stage or put away'() {
        given: 'a replenishment of ALT, whose only other stock is in BIN, so nothing can be reallocated'
        PickSite s = pickSite('RT-CZ')
        ReplenOrder o = replenOrder(s, [5])
        replenPatch(o.taskIds[0], [action: 'start'])

        when:
        Throwable e = replenPatch(o.taskIds[0], [action: 'short-pick', replenishmentContainerId: null, quantityPicked: 0,
                                                 reasonCode: 'INSUFFICIENT_QUANTITY_AVAILABLE'])

        then:
        e == null
        orderStatus(o) == OrderStatus.COMPLETED
        tx { Order.get(o.orderId).dateCompleted } != null
    }

    void 'a list stays open while a task is left: a reallocated shortage, or another task to pick'() {
        given:
        PickSite s = pickSite('RT-CO')
        String disp = bin(s.dc, 'DISP')
        ReplenOrder reallocated = replenOrder(s, [5], disp)
        ReplenOrder twoTasks = replenOrder(s, [2, 3])
        replenPatch(reallocated.taskIds[0], [action: 'start'])
        replenPatch(twoTasks.taskIds[0], [action: 'start'])

        when: 'the shortage is reallocated to ALT; one of two tasks is shorted to zero'
        replenPatch(reallocated.taskIds[0], [action: 'short-pick', replenishmentContainerId: null, quantityPicked: 0,
                                             reasonCode: 'INSUFFICIENT_QUANTITY_AVAILABLE'])
        replenPatch(twoTasks.taskIds[0], [action: 'short-pick', replenishmentContainerId: null, quantityPicked: 0,
                                          reasonCode: 'INSUFFICIENT_QUANTITY_AVAILABLE'])

        then:
        tasksOf(reallocated).size() == 2
        orderStatus(reallocated) == OrderStatus.APPROVED
        orderStatus(twoTasks) == OrderStatus.APPROVED

        when: 'the other task is shorted to zero too'
        replenPatch(twoTasks.taskIds[1], [action: 'short-pick', replenishmentContainerId: null, quantityPicked: 0,
                                          reasonCode: 'INSUFFICIENT_QUANTITY_AVAILABLE'])

        then:
        orderStatus(twoTasks) == OrderStatus.COMPLETED
    }

    void 'shortage: bins that replenishment refills (target activity codes) are not reallocated from'() {
        given: 'ALT is a display bin (a target of replenishment), RESERVE is not; DISP is replenished'
        config.set('openboxes.jobs.automaticReplenishmentJob.targetActivityCodes', ['DISPLAY_STOCK'])
        PickSite s = pickSite('RT-ST2')
        String disp = bin(s.dc, 'DISP', [ActivityCode.DISPLAY_STOCK])
        String reserve = bin(s.dc, 'RESERVE')
        tx {
            Location alt = Location.get(s.alt)
            alt.supportedActivities = ((alt.supportedActivities ?: []) as Set<String>) + ActivityCode.DISPLAY_STOCK.id
            alt.save(flush: true, failOnError: true)
        }
        // record stock refuses a count in a second that already has a transaction of the product: the site's count, and
        // its adjustment dated a second after it
        Thread.sleep(2100)
        stock(s.dc, s.product, [[s.bin, 20, s.lot, SOON], [s.alt, 20, s.lot, SOON], [reserve, 10, s.lot, SOON]])
        ReplenOrder o = replenOrder(s, [5], disp)
        replenPatch(o.taskIds[0], [action: 'start'])

        when:
        Throwable e = replenPatch(o.taskIds[0], [action: 'short-pick', replenishmentContainerId: s.tote, quantityPicked: 2,
                                                 reasonCode: 'DIFFERENT_LOCATION'])

        then: 'the 3 not found are picked from RESERVE, not from the display bin ALT'
        e == null
        tasksOf(o).findAll { it.id != o.taskIds[0] }*.subMap(['location', 'quantityRequired']) ==
                [[location: 'RESERVE', quantityRequired: 3]]
    }

    // ------------------------------------------------------------------ ended tasks and containers

    void 'pick: a task assigned to someone else is refused, unless by an administrator; a task not started is open to anyone'() {
        given: 'one task assigned to picker A, one never started'
        PickSite s = pickSite('RT-AS')
        ReplenOrder assigned = replenOrder(s, [2])
        ReplenOrder adminPicks = replenOrder(s, [2])
        ReplenOrder notStarted = replenOrder(s, [2])
        String pickerA = person('PickerA')
        String pickerB = person('PickerB')
        String usernameB = tx { User.get(pickerB).username } as String
        replenPatch(assigned.taskIds[0], [action: 'start', assigneeId: pickerA])
        replenPatch(adminPicks.taskIds[0], [action: 'start', assigneeId: pickerA])

        when: 'picker B picks the task of A, and the task nobody started'
        actAs(usernameB)
        Throwable refused = replenPatch(assigned.taskIds[0], [action: 'pick', replenishmentContainerId: s.tote])
        Throwable refusedShort = replenPatch(assigned.taskIds[0], [action: 'short-pick', replenishmentContainerId: null,
                                                                   quantityPicked: 0, reasonCode: 'DAMAGED'])
        Throwable open = replenPatch(notStarted.taskIds[0], [action: 'pick', replenishmentContainerId: s.tote])

        then:
        refused instanceof ValidationException
        refused.message.contains('assigned to another user')
        refusedShort instanceof ValidationException
        replenTask(assigned.taskIds[0]).subMap(['status', 'quantityPicked']) == [status: 'PICKING', quantityPicked: 0]
        open == null
        replenTask(notStarted.taskIds[0]).status == 'PICKED'

        when: 'an administrator picks the task of A'
        actAs('admin')
        Throwable byAdmin = replenPatch(adminPicks.taskIds[0], [action: 'pick', replenishmentContainerId: s.tote])

        then:
        byAdmin == null
        replenTask(adminPicks.taskIds[0]).status == 'PICKED'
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

    void 'putaway reads staged picks of replenishment lists only, not of a stock transfer into a bin'() {
        given: 'a stock transfer whose pick looks staged in the lane'
        PickSite s = pickSite('RT-STP')
        ReplenOrder transfer = replenOrder(s, [4], s.alt, 'ST-')
        tx {
            PicklistItem item = PicklistItem.get(transfer.taskIds[0])
            item.status = 'STAGED'
            item.stagingLocation = Location.get(s.staging)
            item.quantityPicked = 4
            item.dateStaged = new Date()
            item.save(flush: true, failOnError: true)
        }

        expect:
        tx { replenishmentTaskService.getStagedForPutaway(Location.get(s.dc)) } == []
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
        given: 'a task nobody started (so the worker is not refused as another picker) and a worker at the facility'
        PickSite s = pickSite('RT-400')
        ReplenOrder o = replenOrder(s, [3])
        String taskId = o.taskIds[0]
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
        replenTask(taskId).subMap(['status', 'quantityPicked']) == [status: 'PENDING', quantityPicked: 0]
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
