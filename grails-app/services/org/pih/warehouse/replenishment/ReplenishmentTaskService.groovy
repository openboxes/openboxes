/**
 * Copyright (c) 2012 Partners In Health.  All rights reserved.
 * The use and distribution terms for this software are covered by the
 * Eclipse Public License 1.0 (http://opensource.org/licenses/eclipse-1.0.php)
 * which can be found in the file epl-v10.html at the root of this distribution.
 * By using this software in any fashion, you are agreeing to be bound by
 * the terms of this license.
 * You must not remove this notice, or any other, from this software.
 **/
package org.pih.warehouse.replenishment

import grails.core.GrailsApplication
import grails.gorm.transactions.Transactional
import grails.validation.ValidationException
import org.hibernate.ObjectNotFoundException
import org.hibernate.criterion.CriteriaSpecification
import org.pih.warehouse.api.AvailableItem
import org.pih.warehouse.api.PickTaskStatus
import org.pih.warehouse.api.replenishment.SearchReplenishmentTaskCommand
import org.pih.warehouse.auth.AuthService
import org.pih.warehouse.core.ActivityCode
import org.pih.warehouse.core.Constants
import org.pih.warehouse.core.Location
import org.pih.warehouse.core.Person
import org.pih.warehouse.core.RoleType
import org.pih.warehouse.core.User
import org.pih.warehouse.core.UserService
import org.pih.warehouse.inventory.InventoryItem
import org.pih.warehouse.inventory.InventoryService
import org.pih.warehouse.inventory.ProductAvailabilityService
import org.pih.warehouse.inventory.RefreshProductAvailabilityEvent
import org.pih.warehouse.inventory.Transaction
import org.pih.warehouse.inventory.TransactionAction
import org.pih.warehouse.inventory.TransactionSource
import org.pih.warehouse.inventory.TransferStockCommand
import org.pih.warehouse.order.Order
import org.pih.warehouse.order.OrderItem
import org.pih.warehouse.order.OrderItemStatusCode
import org.pih.warehouse.order.OrderStatus
import org.pih.warehouse.order.OrderTypeCode
import org.pih.warehouse.picking.StagingLocationNotFoundException
import org.pih.warehouse.picklist.Picklist
import org.pih.warehouse.picklist.PicklistItem
import org.pih.warehouse.picklist.PicklistService
import org.springframework.validation.BeanPropertyBindingResult

/**
 * Picking and staging of replenishment lists (transfer orders with destination bins) on the mobile app, modelled
 * on PickTaskService: a task is picked from its bin into a replenishment container, and a container is dropped at a
 * staging location. Staged stock is put away into the destination bins by the putaway flow (see
 * {@link #getStagedForPutaway}), which completes the order once all of it is put away ({@link #completeStagedOrders}).
 *
 * Ordinary stock transfers are transfer orders with destination bins too, and are in the replenishment_task view as
 * well. Replenishment lists (manual or automatic) are told apart by the replenishment number prefix, as
 * {@link ReplenishmentService#getLocationsWithOpenReplenishments} does: every way to find a task here (search, lists,
 * get and the container to drop) keeps only theirs. Lists numbered with a previously configured prefix are not
 * recognized.
 */
@Transactional
class ReplenishmentTaskService {

    static final List<PickTaskStatus> OPEN_STATUSES = [PickTaskStatus.PENDING, PickTaskStatus.PICKING]

    GrailsApplication grailsApplication
    InventoryService inventoryService
    PicklistService picklistService
    ProductAvailabilityService productAvailabilityService
    ReplenishmentService replenishmentService
    UserService userService

    @Transactional(readOnly = true)
    List<ReplenishmentTask> search(SearchReplenishmentTaskCommand command, Map params = [:]) {
        log.info "Searching replenishment tasks for facility=${command.facility?.name}, orderId=${command.orderId}"

        Integer max = params?.max ? params.max as Integer : 100
        Integer offset = params?.offset ? params.offset as Integer : 0

        List<PickTaskStatus> statusesToSearch = command.status
        if (!statusesToSearch && !command.replenishmentContainerId && !command.orderId) {
            statusesToSearch = OPEN_STATUSES
        }

        return ReplenishmentTask.createCriteria().list(max: max, offset: offset) {
            eq("facility", command.facility)
            like("orderNumber", replenishmentNumberPattern)

            if (command.orderId) {
                createAlias("order", "o")
                or {
                    eq("o.id", command.orderId)
                    eq("o.orderNumber", command.orderId)
                }
            }

            if (command.assigneeId) {
                eq("assignee.id", command.assigneeId)
            }

            if (statusesToSearch) {
                'in'("status", statusesToSearch)
            }

            if (command.replenishmentContainerId) {
                createAlias("replenishmentContainer", "oc")
                or {
                    eq("oc.id", command.replenishmentContainerId)
                    eq("oc.locationNumber", command.replenishmentContainerId)
                }
            }

            createAlias("location", "l", CriteriaSpecification.LEFT_JOIN)
            order("l.name", "asc")
            order("dateCreated", "asc")
            // A unique last key keeps the order stable across pages (max/offset): tasks of one bin may share a second
            order("id", "asc")
        } as List<ReplenishmentTask>
    }

    /**
     * The replenishment lists of the facility still to work on, oldest first: with tasks to pick (status PENDING
     * when none is started yet, otherwise PICKING), or with all tasks picked and picks in a container still to stage
     * (PICKED). A list with neither is staged and ready for putaway, and is left out. Each list counts all its tasks
     * (tasksCount) and the ones still to pick (openTasksCount).
     *
     * @param statuses the list statuses to return; all of them when empty
     */
    @Transactional(readOnly = true)
    List<Map> listReplenishments(Location facility, List<String> statuses = []) {
        List<Object[]> rows = ReplenishmentTask.executeQuery("""
            select t.order.id, t.orderNumber, t.dateRequested, t.status, oc.id, t.quantityPicked
            from ReplenishmentTask t
            left join t.replenishmentContainer oc
            where t.facility = :facility
            and t.orderNumber like :replenishmentNumberPattern
        """, [facility: facility, replenishmentNumberPattern: replenishmentNumberPattern]) as List<Object[]>

        List<Map> lists = rows.groupBy { it[0] }.collect { orderId, List<Object[]> tasks ->
            List<PickTaskStatus> taskStatuses = tasks.collect { it[3] as PickTaskStatus }
            int openTasksCount = taskStatuses.count { it in OPEN_STATUSES } as int
            boolean hasPicksToStage = tasks.any { Object[] task ->
                task[3] == PickTaskStatus.PICKED && task[4] && (task[5] ?: 0) > 0
            }
            String status = null
            if (openTasksCount > 0) {
                boolean started = taskStatuses.any { it != PickTaskStatus.PENDING }
                status = started ? PickTaskStatus.PICKING.name() : PickTaskStatus.PENDING.name()
            } else if (hasPicksToStage) {
                status = PickTaskStatus.PICKED.name()
            }
            return [id: orderId, orderNumber: tasks[0][1], status: status, dateCreated: tasks[0][2],
                    tasksCount: tasks.size(), openTasksCount: openTasksCount]
        }

        return lists.findAll { Map list -> list.status && (!statuses || list.status in statuses) }
                .sort { it.dateCreated }
    }

    /**
     * Staged replenishment stock still to put away, one entry per staging lane, lot and destination bin:
     * [stagingLocation, inventoryItem, product, destinationLocation, quantity, tasks]. The quantity is what the
     * staged tasks picked less what completed putaways already moved from that lane into that bin (see
     * {@link #getOutstandingQuantities}).
     */
    @Transactional(readOnly = true)
    List<Map> getStagedForPutaway(Location facility) {
        Map<ReplenishmentTask, BigDecimal> outstanding = getOutstandingQuantities(findStagedTasks(facility))
        return outstanding.findAll { it.value > 0 }
                .groupBy { ReplenishmentTask task, BigDecimal quantity -> stagedKey(task) }
                .collect { String key, Map<ReplenishmentTask, BigDecimal> group ->
                    ReplenishmentTask task = group.keySet().first()
                    [
                            stagingLocation    : task.stagingLocation,
                            inventoryItem      : task.inventoryItem,
                            product            : task.product,
                            destinationLocation: task.destinationLocation,
                            quantity           : group.values().sum() as BigDecimal,
                            tasks              : group.keySet() as List<ReplenishmentTask>,
                    ]
                }
    }

    /**
     * Refuses to put staged replenishment stock anywhere but the bin it was picked for: a putaway into another bin
     * would not count for its list, which would then stay open with nothing left in the lane to finish it (and keep
     * its bin out of automatic replenishment). The lost and found location stays allowed: a discrepancy reported at
     * putaway counts for the list (see {@link #getOutstandingQuantities}). Stock of the lane that no staged task
     * accounts for (the surplus offered as a candidate without a destination), or stock that is not in a
     * replenishment lane, can go anywhere, like stock of a receiving bin: a quantity up to that surplus may go into
     * another bin.
     *
     * Several open putaways of the surplus are each checked against all of it; the one completed last is refused if
     * the others took it.
     */
    @Transactional(readOnly = true)
    void validatePutawayDestination(Location facility, Location from, InventoryItem lot, Location destination,
                                    BigDecimal quantity) {
        if (!facility || !from || !lot || !destination || destination.supports(ActivityCode.LOST_AND_FOUND)) {
            return
        }
        List<Map> staged = getStagedForPutaway(facility).findAll { Map entry ->
            (entry.stagingLocation as Location)?.id == from.id && (entry.inventoryItem as InventoryItem)?.id == lot.id
        }
        List<Location> plannedBins = staged.collect { it.destinationLocation as Location }.unique { it?.id }
        if (!plannedBins || plannedBins.any { it?.id == destination.id }) {
            return
        }
        // The same quantity on hand the putaway candidates of the lane are made of
        BigDecimal onHand = (productAvailabilityService.getQuantityOnHandInBinLocation(lot, from) ?: 0) as BigDecimal
        BigDecimal surplus = [onHand - (staged.sum { it.quantity as BigDecimal } as BigDecimal), 0.0G].max()
        if (quantity != null && quantity <= surplus) {
            return
        }
        String surplusNote = surplus > 0 ? "; only ${surplus.stripTrailingZeros().toPlainString()} not staged " +
                "for a bin may go elsewhere" : ''
        throw invalidRequest("Stock staged for replenishment in ${from.name} must be put away into " +
                "${plannedBins*.name.join(' or ')} (or reported as a discrepancy), not ${destination.name}${surplusNote}")
    }

    /**
     * Completes the replenishment orders of the facility whose tasks are all staged and whose staged stock is all
     * put away. Called after a putaway out of a bin replenishment lane.
     */
    void completeStagedOrders(Location facility) {
        // The putaway that just completed may not be flushed yet (mobile saves its line without flushing), and the
        // putaway lines are read with a query
        OrderItem.withSession { it.flush() }
        // Replenishment lists only: ordinary stock transfers are in the view too (see the class documentation)
        List<ReplenishmentTask> tasks = ReplenishmentTask.findAllByFacilityAndOrderNumberLike(facility, replenishmentNumberPattern)
        Map<ReplenishmentTask, BigDecimal> outstanding = getOutstandingQuantities(
                tasks.findAll { it.status == PickTaskStatus.STAGED && it.stagingLocation && (it.quantityPicked ?: 0) > 0 })

        List<String> orderIds = tasks.groupBy { it.order.id }.findAll { String orderId, List<ReplenishmentTask> orderTasks ->
            isOrderDone(orderTasks, outstanding)
        }.keySet() as List<String>
        tasks*.discard()

        orderIds.each { String orderId -> completeOrder(orderId) }
    }

    /**
     * Completes the replenishment order when none of its tasks has anything left to do: all are staged and their staged
     * stock is put away. Called after a short pick, which may end the last task of a list with nothing to stage (a list
     * shorted to zero has no putaway that would complete it).
     */
    void completeOrderIfDone(String orderId) {
        OrderItem.withSession { it.flush() }
        List<ReplenishmentTask> tasks = ReplenishmentTask.findAllByOrder(Order.load(orderId))
        Map<ReplenishmentTask, BigDecimal> outstanding = getOutstandingQuantities(
                tasks.findAll { it.status == PickTaskStatus.STAGED && it.stagingLocation && (it.quantityPicked ?: 0) > 0 })
        boolean done = tasks && isOrderDone(tasks, outstanding)
        tasks*.discard()

        if (done) {
            completeOrder(orderId)
        }
    }

    /** Whether all the tasks of an order are staged with nothing left to put away */
    private static boolean isOrderDone(List<ReplenishmentTask> orderTasks, Map<ReplenishmentTask, BigDecimal> outstanding) {
        return orderTasks.every { it.status == PickTaskStatus.STAGED && !outstanding[it] }
    }

    private void completeOrder(String orderId) {
        Order order = Order.get(orderId)
        order.status = OrderStatus.COMPLETED
        order.dateCompleted = new Date()
        order.completedBy = AuthService.currentUser
        order.save(failOnError: true, flush: true)
        log.info "Completed replenishment order ${order.orderNumber}: none of its tasks has anything left to stage or put away"
    }

    private List<ReplenishmentTask> findStagedTasks(Location facility) {
        return ReplenishmentTask.createCriteria().list {
            eq("facility", facility)
            like("orderNumber", replenishmentNumberPattern)
            eq("status", PickTaskStatus.STAGED)
            gt("quantityPicked", BigDecimal.ZERO)
            isNotNull("stagingLocation")
            isNotNull("destinationLocation")
        } as List<ReplenishmentTask>
    }

    /**
     * What each staged task still has to put away. A task cannot record that it was put away, so completed putaway
     * lines (also those of a putaway order still in progress on mobile) from its lane into its destination bin, for its
     * lot, are taken off what was picked, oldest staged first.
     *
     * The lines are shared among every staged pick of replenishment lists for that lane, lot and bin, also those of
     * lists already completed: a completed list is out of the replenishment_task view, but the putaway that completed it
     * is still a completed line, which must stay credited to it and not to a newer list. A completed list only takes
     * lines created before it completed, as no later line can have been its putaway: a list completed without all its
     * putaway lines (on the web, or by earlier versions) must not take the putaway of newer lists.
     *
     * A line only covers picks staged before it was created: a putaway line of lane stock is created once that stock is
     * staged (as a candidate, by the putaway job, or as the split of such a line), so it put away stock staged by then,
     * even when it completes later. The creation time is the line's own and never changes, unlike the putaway order's
     * completion date (set when its last split line completes) or the line's last update.
     *
     * A line into the lost and found location (a discrepancy reported at putaway, e.g. cancel remaining) took the stock
     * out of the lane as well: once the lines into the bins are counted, it covers what is left of the lane's picks of
     * that lot, whatever their bin. Other bins are refused for staged stock (see {@link #validatePutawayDestination}).
     */
    private Map<ReplenishmentTask, BigDecimal> getOutstandingQuantities(List<ReplenishmentTask> stagedTasks) {
        Map<ReplenishmentTask, BigDecimal> outstanding = [:]
        if (!stagedTasks) {
            return outstanding
        }
        List<String> lanes = stagedTasks*.stagingLocation*.id.unique()

        // [id, lane, lot, destination, quantity picked, date staged, order status, date completed, last updated] of
        // every staged pick of replenishment lists
        List<Object[]> stagedPicks = PicklistItem.executeQuery("""
            select pli.id, pli.stagingLocation.id, pli.inventoryItem.id, oi.destinationBinLocation.id,
                   pli.quantityPicked, pli.dateStaged, o.status, o.dateCompleted, o.lastUpdated
            from PicklistItem pli join pli.orderItem oi join oi.order o
            where pli.status = :staged
              and pli.quantityPicked > 0
              and pli.stagingLocation.id in (:lanes)
              and o.orderType.code = :transferOrder
              and o.orderNumber like :replenishmentNumberPattern
              and o.status <> :canceled
        """, [staged                    : PickTaskStatus.STAGED.name(),
              lanes                     : lanes,
              transferOrder             : OrderTypeCode.TRANSFER_ORDER.name(),
              replenishmentNumberPattern: replenishmentNumberPattern,
              canceled                  : OrderStatus.CANCELED]) as List<Object[]>

        // [lane, lot, destination, quantity, date created] of the completed putaway lines out of the lanes
        List<Object[]> putawayLines = OrderItem.executeQuery("""
            select oi.originBinLocation.id, oi.inventoryItem.id, oi.destinationBinLocation.id, oi.quantity,
                   oi.dateCreated
            from OrderItem oi join oi.order o
            where o.orderType.code = :putawayOrder
              and oi.orderItemStatusCode = :itemCompleted
              and oi.originBinLocation.id in (:lanes)
        """, [putawayOrder : Constants.PUTAWAY_ORDER,
              itemCompleted: OrderItemStatusCode.COMPLETED,
              lanes        : lanes]) as List<Object[]>

        Set<String> lostAndFoundIds = Location.getAll(putawayLines.collect { it[2] as String }.unique().findAll { it })
                .findAll { it?.supports(ActivityCode.LOST_AND_FOUND) }*.id as Set<String>
        Map<String, BigDecimal> coveredByPick = coverPicks(stagedPicks, putawayLines, lostAndFoundIds)
        stagedTasks.each { ReplenishmentTask task ->
            BigDecimal picked = task.quantityPicked ?: 0
            outstanding[task] = picked - [coveredByPick[task.id] ?: 0, picked].min()
        }
        return outstanding
    }

    /**
     * How much of each staged pick (by id) the putaway lines covered. Each line into a bin covers, oldest created first,
     * the oldest picks of its lane, lot and bin staged before it was created (and, for a completed list, completed after
     * it was created) that still have something to put away.
     * Then each line into the lost and found location covers, the same way, what is left of the picks of its lane and
     * lot, whatever their bin.
     */
    private static Map<String, BigDecimal> coverPicks(List<Object[]> stagedPicks, List<Object[]> putawayLines,
                                                      Set<String> lostAndFoundIds) {
        Map<String, BigDecimal> covered = [:]
        Comparator<Object[]> oldestStagedFirst = { Object[] a, Object[] b ->
            (a[5] as Date) <=> (b[5] as Date) ?: (a[0] as String) <=> (b[0] as String)
        } as Comparator<Object[]>
        List<Object[]> intoBins = putawayLines.findAll { !(it[2] in lostAndFoundIds) }
        List<Object[]> intoLostAndFound = putawayLines.findAll { it[2] in lostAndFoundIds }

        Map<String, List<Object[]>> binLines = intoBins.groupBy { "${it[0]}:${it[1]}:${it[2]}".toString() }
        stagedPicks.groupBy { "${it[1]}:${it[2]}:${it[3]}".toString() }.each { String key, List<Object[]> picks ->
            cover(picks.sort(false, oldestStagedFirst), binLines[key] ?: [], covered)
        }

        Map<String, List<Object[]>> lostAndFoundLines = intoLostAndFound.groupBy { "${it[0]}:${it[1]}".toString() }
        stagedPicks.groupBy { "${it[1]}:${it[2]}".toString() }.each { String laneAndLot, List<Object[]> picks ->
            cover(picks.sort(false, oldestStagedFirst), lostAndFoundLines[laneAndLot] ?: [], covered)
        }
        return covered
    }

    /**
     * Lets the lines, oldest created first, cover the picks (oldest staged first) staged before each line was created,
     * leaving out picks of lists completed before it was created.
     */
    private static void cover(List<Object[]> oldestFirst, List<Object[]> lines, Map<String, BigDecimal> covered) {
        lines.sort(false) { it[4] as Date }.each { Object[] line ->
            BigDecimal left = (line[3] ?: 0) as BigDecimal
            Date created = line[4] as Date
            for (Object[] pick : oldestFirst) {
                if (left <= 0) {
                    break
                }
                Date staged = pick[5] as Date
                if (created && staged && staged > created) {
                    break // picks are oldest first: none of the rest was staged before this line
                }
                Date completed = listCompletedAt(pick)
                if (created && completed && completed < created) {
                    continue // its list was completed before this line existed
                }
                String id = pick[0] as String
                BigDecimal need = ((pick[4] ?: 0) as BigDecimal) - (covered[id] ?: 0)
                BigDecimal take = [need, left].min()
                if (take > 0) {
                    covered[id] = (covered[id] ?: 0) + take
                    left -= take
                }
            }
        }
    }

    /** When the list of a staged pick was completed; null while it is open */
    private static Date listCompletedAt(Object[] pick) {
        return pick[6] == OrderStatus.COMPLETED ? ((pick[7] ?: pick[8]) as Date) : null
    }

    private static String stagedKey(ReplenishmentTask task) {
        return "${task.stagingLocation?.id}:${task.inventoryItem?.id}:${task.destinationLocation?.id}".toString()
    }

    /**
     * The replenishment task; null when there is none, or when the picklist item belongs to an ordinary stock transfer.
     */
    @Transactional(readOnly = true)
    ReplenishmentTask get(String id) {
        ReplenishmentTask task = id ? ReplenishmentTask.get(id) : null
        return isReplenishment(task) ? task : null
    }

    /**
     * Whether the task belongs to a replenishment list rather than to an ordinary stock transfer, by the replenishment
     * number prefix of its order.
     */
    boolean isReplenishment(ReplenishmentTask task) {
        return task?.orderNumber?.startsWith(replenishmentService.replenishmentNumberPrefix) ?: false
    }

    // The prefix is not escaped, it must not contain the LIKE wildcards % or _
    private String getReplenishmentNumberPattern() {
        return replenishmentService.replenishmentNumberPrefix + '%'
    }

    /**
     * The replenishment task, if it belongs to the facility (the facility in the request URL); null otherwise.
     */
    @Transactional(readOnly = true)
    ReplenishmentTask get(String id, Location facility) {
        ReplenishmentTask task = get(id)
        return task && facility && task.facility?.id == facility.id ? task : null
    }

    /**
     * Applies an action to a replenishment task: start, pick or short-pick. The signed-in user is recorded as the
     * picker; the assignee is the signed-in user unless assigneeId names someone else, which needs the admin role at
     * the task's facility.
     */
    ReplenishmentTask patch(String id, Map data = [:], Location facility = null) {
        ReplenishmentTask task = facility ? get(id, facility) : get(id)
        if (!task) {
            throw new ObjectNotFoundException(id, "Replenishment task ${id} was not found")
        }
        // A row of a view: detached, so its status changes are never flushed to the view (changes go to the picklist item)
        task.discard()

        String currentUserId = AuthService.currentUser?.id

        switch (data?.action) {
            case 'start':
                start(task, assigneeFor(task, data.assigneeId as String))
                break

            case 'pick':
                pick(task, data.replenishmentContainerId as String, currentUserId)
                break

            case 'short-pick':
                shortPick(task, data.replenishmentContainerId as String, data.quantityPicked as Integer,
                        currentUserId, reasonCodeOf(data.reasonCode))
                break

            default:
                throw invalidRequest("Unsupported action: ${data?.action}")
        }

        // Read before the order may complete: the replenishment_task view only has the tasks of open orders
        ReplenishmentTask updated = get(task.id)
        if (data?.action == 'short-pick') {
            // The last task of a list may have ended with nothing to stage
            completeOrderIfDone(task.order.id)
        }
        return updated
    }

    /**
     * The reason code given as a name ("DAMAGED") or as a reason code object ({"name": "DAMAGED"}).
     */
    private static String reasonCodeOf(Object reasonCode) {
        if (reasonCode instanceof Map) {
            return (reasonCode as Map).name as String ?: null
        }
        return reasonCode ? reasonCode.toString() : null
    }

    private String assigneeFor(ReplenishmentTask task, String requestedAssigneeId) {
        User currentUser = AuthService.currentUser
        if (!requestedAssigneeId || requestedAssigneeId == currentUser?.id) {
            return currentUser?.id
        }
        String message = null
        if (!userService.isUserInRoleAtLocation(currentUser, task.facility, RoleType.ROLE_ADMIN)) {
            message = "Only an administrator can assign replenishment task ${task.id} to another user"
        } else if (!User.get(requestedAssigneeId)) {
            message = "User ${requestedAssigneeId} was not found"
        }
        if (message) {
            task.errors.reject("assignee", message)
            throw new ValidationException(message, task.errors)
        }
        return requestedAssigneeId
    }

    void start(ReplenishmentTask task, String assigneeId) {
        if (task.assignee && task.assignee.id != assigneeId) {
            String message = "Replenishment task ${task.id} is already assigned to another user"
            task.errors.reject("assignee", message)
            throw new ValidationException(message, task.errors)
        }

        executeStateTransition(task, PickTaskStatus.PICKING)

        PicklistItem picklistItem = PicklistItem.get(task.id)
        picklistItem.assignee = Person.get(assigneeId)
        picklistItem.dateAssigned = new Date()
        picklistItem.dateStarted = new Date()

        save(task)
    }

    void pick(ReplenishmentTask task, String replenishmentContainerId, String pickedById) {
        validateOpen(task)
        validateAssignee(task)
        Location replenishmentContainer = findInFacility(replenishmentContainerId, task.facility)
        validateReplenishmentContainer(replenishmentContainer)

        Integer quantity = (task.quantityRequired - (task.quantityPicked ?: 0)).toInteger()
        transferToContainer(task, replenishmentContainer, quantity)
        executeStateTransition(task, PickTaskStatus.PICKED)

        PicklistItem picklistItem = PicklistItem.get(task.id)
        picklistItem.pickedBy = Person.get(pickedById)
        picklistItem.datePicked = new Date()
        picklistItem.outboundContainer = replenishmentContainer
        picklistItem.quantityPicked = task.quantityRequired.toInteger()

        save(task)
    }

    /**
     * Picks less than required. With a reason code the task ends: PICKED when anything was picked, otherwise STAGED
     * (nothing to stage). Without one, the task stays open for the rest.
     *
     * A reason code on a task still open reports a shortage (see {@link #handleShortage}). A shortage is handled once:
     * the task ends with it, so a later short pick of the same task is no new shortage.
     */
    void shortPick(ReplenishmentTask task, String replenishmentContainerId, Integer quantityPicked, String pickedById,
                   String reasonCode) {
        if (quantityPicked == null || quantityPicked < 0) {
            throw invalidRequest("Quantity picked must be zero or more")
        }

        validateAssignee(task)
        boolean newShortage = reasonCode && task.status in OPEN_STATUSES

        Location replenishmentContainer = null
        if (quantityPicked > 0) {
            // An ended task (picked, or shorted with a reason, its shortage maybe reallocated) takes no more picks. A zero
            // short with a reason is accepted on an ended task: a retry of the same shortage records it again
            validateOpen(task)
            replenishmentContainer = findInFacility(replenishmentContainerId, task.facility)
            validateReplenishmentContainer(replenishmentContainer)
        }

        PicklistItem picklistItem = PicklistItem.get(task.id)
        if (quantityPicked > 0) {
            // Records the pick first: it refuses more than the quantity remaining, before any stock moves
            picklistService.updatePicklistItem(picklistItem.id, task.product?.id, quantityPicked.toBigDecimal(),
                    pickedById, reasonCode)
            transferToContainer(task, replenishmentContainer, quantityPicked)
            picklistItem.outboundContainer = replenishmentContainer
        } else if (reasonCode) {
            picklistItem.reasonCode = reasonCode
            picklistItem.pickedBy = Person.get(pickedById)
            picklistItem.datePicked = new Date()
        }

        boolean anythingPicked = (picklistItem.quantityPicked ?: 0) > 0
        boolean isFullyPicked = picklistItem.quantityPicked == task.quantityRequired.toInteger()
        if (quantityPicked == 0 && reasonCode && !anythingPicked) {
            // STAGED is the terminal status of a task that was never picked: there is nothing to stage. Already STAGED
            // when the same shortage is sent again (STAGED -> STAGED is not a transition)
            if (task.status != PickTaskStatus.STAGED) {
                // PENDING -> STAGED is not a transition either: a task shorted without being started goes through PICKING
                if (task.status == PickTaskStatus.PENDING) {
                    executeStateTransition(task, PickTaskStatus.PICKING)
                }
                executeStateTransition(task, PickTaskStatus.STAGED)
            }
        } else if (reasonCode || isFullyPicked) {
            executeStateTransition(task, PickTaskStatus.PICKED)
        }

        save(task)

        if (newShortage) {
            handleShortage(task, picklistItem)
        }
    }

    /**
     * Handles the quantity a picker could not find in the bin (required - picked):
     * <ul>
     *     <li>holds it: the quantity still recorded in the bin moves to the facility's lost and found location, out of
     *     allocation until someone moves it out after investigating (when the facility has no lost and found location,
     *     nothing moves);</li>
     *     <li>reallocates it: new tasks pick it from other bins with stock available to allocate, when there are
     *     any;</li>
     *     <li>publishes a {@link ReplenishmentShortageEvent}, sent as a pick.shortage webhook once committed.</li>
     * </ul>
     */
    private void handleShortage(ReplenishmentTask task, PicklistItem picklistItem) {
        Integer quantityShorted = (picklistItem.quantity ?: 0) - (picklistItem.quantityPicked ?: 0)
        if (quantityShorted <= 0) {
            return
        }

        Location lostAndFound = findLostAndFoundLocation(task)
        Integer quantityHeld = lostAndFound ? holdShortage(task, picklistItem, lostAndFound, quantityShorted) : 0
        List<String> reallocatedIds = reallocateShortage(task, picklistItem, quantityShorted)

        grailsApplication.mainContext.publishEvent(new ReplenishmentShortageEvent(
                picklistItem.id, quantityHeld, lostAndFound?.id, reallocatedIds))
    }

    private Location findLostAndFoundLocation(ReplenishmentTask task) {
        Location lostAndFound = task.facility?.internalLocations?.find { it.supports(ActivityCode.LOST_AND_FOUND) }
        if (!lostAndFound) {
            log.warn("Not holding the shortage of replenishment task ${task.identifier}: facility " +
                    "${task.facility?.name} has no lost and found location")
        }
        return lostAndFound
    }

    /**
     * Moves the shorted quantity from the bin to the lost and found location, capped at what is still recorded in
     * the bin. When internal transactions are not tracked, the picked quantity is still recorded in the bin, so it is
     * not available to move.
     *
     * @return the quantity moved
     */
    private Integer holdShortage(ReplenishmentTask task, PicklistItem picklistItem, Location lostAndFound,
                                 Integer quantityShorted) {
        Integer quantityInBin = inventoryService.getBinLocationsByInventoryItem(task.facility, task.inventoryItem).find {
            it.binLocation == task.location
        }?.quantity ?: 0
        if (!task.facility.supports(ActivityCode.TRACK_INTERNAL_TRANSACTIONS)) {
            quantityInBin -= (picklistItem.quantityPicked ?: 0)
        }

        Integer quantity = Math.min(quantityShorted, quantityInBin)
        if (quantity <= 0) {
            log.warn("Not holding the shortage of replenishment task ${task.identifier}: no stock left in ${task.location?.name}")
            return 0
        }
        if (quantity < quantityShorted) {
            log.warn("Only ${quantity} of ${quantityShorted} shorted units are left in ${task.location?.name} " +
                    "for replenishment task ${task.identifier}")
        }

        moveStock(task, task.location, lostAndFound, quantity)
        return quantity
    }

    /**
     * Creates tasks of the same replenishment line to pick the shorted quantity from other bins: those with stock
     * available to allocate (not on hold, not lost and found), but not the bin that came up short, nor the bin being
     * replenished, nor any other bin that replenishment refills (supporting the configured
     * openboxes.jobs.automaticReplenishmentJob.targetActivityCodes, the rule automatic replenishment allocates by).
     * Takes what there is, in the order availability sorts the bins (FEFO).
     *
     * @return the ids of the picklist items (tasks) created
     */
    private List<String> reallocateShortage(ReplenishmentTask task, PicklistItem picklistItem, Integer quantityShorted) {
        OrderItem orderItem = picklistItem.orderItem
        Picklist picklist = picklistItem.picklist
        ActivityCode[] targetActivityCodes = replenishmentService.targetActivityCodes as ActivityCode[]
        // The shorted bin may still show stock until availability is refreshed, so it is left out by name
        List<AvailableItem> candidates = productAvailabilityService.getAvailableBinLocations(task.facility, task.product?.id).findAll {
            AvailableItem item -> item.binLocation && item.pickable && (item.quantityAvailable ?: 0) > 0 &&
                    item.binLocation.id != task.location?.id && item.binLocation.id != orderItem?.destinationBinLocation?.id &&
                    !ReplenishmentService.isTargetLocation(item.binLocation, targetActivityCodes)
        }

        List<PicklistItem> created = []
        Integer quantityRemaining = quantityShorted
        candidates.each { AvailableItem item ->
            if (quantityRemaining <= 0) {
                return
            }
            Integer quantity = Math.min(quantityRemaining, item.quantityAvailable as Integer)
            PicklistItem reallocated = new PicklistItem(orderItem: orderItem, inventoryItem: item.inventoryItem,
                    binLocation: item.binLocation, quantity: quantity, quantityPicked: 0,
                    sortOrder: picklistItem.sortOrder, disableRefresh: Boolean.TRUE)
            picklist.addToPicklistItems(reallocated)
            orderItem.addToPicklistItems(reallocated)
            created << reallocated
            quantityRemaining -= quantity
        }
        if (!created) {
            log.info("No other bin has ${task.product?.productCode} to replace the shortage of replenishment task ${task.identifier}")
            return []
        }
        picklist.save(flush: true, failOnError: true)
        productAvailabilityService.refreshProductsAvailability(task.facility?.id, [task.product?.id],
                created*.binLocation*.id, false)
        if (quantityRemaining > 0) {
            log.info("Only ${quantityShorted - quantityRemaining} of ${quantityShorted} shorted units of " +
                    "${task.product?.productCode} could be reallocated for replenishment task ${task.identifier}")
        }
        return created*.id
    }

    /**
     * Applies an action to a replenishment container of the facility. The signed-in user is recorded as the user who
     * staged it. Returns the tasks staged.
     */
    List<ReplenishmentTask> drop(Location replenishmentContainer, Map data = [:]) {
        switch (data?.action) {
            case 'drop':
                return dropToStaging(replenishmentContainer, data.stagingLocationId as String, AuthService.currentUser?.id)

            default:
                throw invalidRequest("Unsupported action: ${data?.action}")
        }
    }

    /**
     * Moves the picks in the container to the staging location and marks their tasks STAGED. Everything is checked
     * before any stock moves, so a refused drop changes nothing.
     */
    List<ReplenishmentTask> dropToStaging(Location replenishmentContainer, String stagingLocationId, String stagedById) {
        if (!stagingLocationId?.trim()) {
            throw invalidRequest("Staging location is required")
        }
        Location stagingLocation = findInFacility(stagingLocationId, replenishmentContainer.parentLocation)
        if (!stagingLocation) {
            throw new StagingLocationNotFoundException(stagingLocationId)
        }
        validateStagingLocation(stagingLocation)

        List<ReplenishmentTask> tasks = ReplenishmentTask.findAllByReplenishmentContainerAndStatus(
                replenishmentContainer, PickTaskStatus.PICKED).findAll { isReplenishment(it) && (it.quantityPicked ?: 0) > 0 }
        if (!tasks) {
            throw new IllegalStateException("Replenishment container with number ${replenishmentContainer.locationNumber} is empty")
        }

        Person stagedBy = Person.get(stagedById)
        List<String> taskIds = tasks*.id
        tasks*.discard()
        tasks.each { ReplenishmentTask task ->
            // Each task moves its own picked quantity, so tasks sharing a lot in one container move it once overall
            transferToStaging(task, replenishmentContainer, stagingLocation)
            executeStateTransition(task, PickTaskStatus.STAGED)

            PicklistItem picklistItem = PicklistItem.get(task.id)
            picklistItem.stagingLocation = stagingLocation
            picklistItem.dateStaged = new Date()
            picklistItem.stagedBy = stagedBy

            save(task)
        }
        return taskIds.collect { get(it) }
    }

    void save(ReplenishmentTask task) {
        PicklistItem picklistItem = PicklistItem.get(task.id)
        picklistItem.status = task.status.toString()
        picklistItem.save(failOnError: true, flush: true)
        task.discard()
    }

    void executeStateTransition(ReplenishmentTask task, PickTaskStatus to) {
        PickTaskStatus from = task.status ?: PickTaskStatus.PENDING
        if (!PickTaskStatus.validateTransition(from, to)) {
            throw new IllegalStateException("Invalid transition ${from} -> ${to}")
        }
        task.status = to
    }

    void transferToContainer(ReplenishmentTask task, Location container, Integer quantity) {
        // A task records one replenishment container: picks of one task split over two would be staged from the wrong one
        if ((task.quantityPicked ?: 0) > 0 && task.replenishmentContainer?.id != container.id) {
            String message = "Replenishment task ${task.identifier ?: task.id} already has picks in replenishment container " +
                    "${task.replenishmentContainer?.locationNumber}: pick the rest into it"
            task.errors.reject("replenishmentContainer", message)
            throw new ValidationException(message, task.errors)
        }
        transfer(task, task.location, container, quantity)
    }

    void transferToStaging(ReplenishmentTask task, Location container, Location stagingLocation) {
        transfer(task, container, stagingLocation, task.quantityPicked.toInteger())
    }

    /**
     * Moves the task's lot between two bins of its facility, when the facility tracks internal transactions.
     */
    private void transfer(ReplenishmentTask task, Location fromBin, Location toBin, Integer quantity) {
        if (!task.facility.supports(ActivityCode.TRACK_INTERNAL_TRANSACTIONS)) {
            log.warn("Skipping transfer of replenishment task ${task.identifier}: facility does not support " +
                    "${ActivityCode.TRACK_INTERNAL_TRANSACTIONS} activity")
            return
        }
        moveStock(task, fromBin, toBin, quantity)
    }

    /**
     * Moves the task's lot between two bins of its facility, whether or not the facility tracks internal transactions.
     * The transfer is linked to the picklist, like the other transfers of the task.
     */
    private void moveStock(ReplenishmentTask task, Location fromBin, Location toBin, Integer quantity) {
        TransferStockCommand command = new TransferStockCommand()
        command.location = task.facility
        command.binLocation = fromBin
        command.inventoryItem = task.inventoryItem
        command.quantity = quantity
        command.otherLocation = task.facility
        command.otherBinLocation = toBin
        command.transferOut = Boolean.TRUE
        command.disableRefresh = Boolean.TRUE

        Transaction transaction = inventoryService.transferStock(command)
        if (transaction.hasErrors()) {
            String errorMessage = transaction.errors.allErrors.collect { it.defaultMessage ?: it.code }.join('; ')
            throw new ValidationException("Unable to transfer stock for replenishment task ${task.identifier} " +
                    "(order ${task.orderNumber}): ${errorMessage}", transaction.errors)
        }
        transaction.transactionSource = createTransactionSource(task)

        grailsApplication.mainContext.publishEvent(new RefreshProductAvailabilityEvent(
                task.facility, [task.product?.id], false))
    }

    private TransactionSource createTransactionSource(ReplenishmentTask task) {
        PicklistItem picklistItem = PicklistItem.get(task.id)
        TransactionSource transactionSource = new TransactionSource(
                transactionAction: TransactionAction.PICK_TASK,
                picklist: picklistItem.picklist,
                origin: task.facility
        )
        if (!transactionSource.validate()) {
            throw new ValidationException("Invalid transaction source", transactionSource.errors)
        }
        return transactionSource.save()
    }

    Location findReplenishmentContainer(String replenishmentContainerId, Location facility) {
        return findInFacility(replenishmentContainerId, facility)
    }

    /**
     * The internal location of the facility with this id or location number, or null.
     */
    private Location findInFacility(String idOrNumber, Location facility) {
        if (!idOrNumber || !facility) {
            return null
        }
        Location location = Location.get(idOrNumber)
        if (location?.parentLocation?.id == facility.id) {
            return location
        }
        return Location.findByLocationNumberAndParentLocation(idOrNumber, facility)
    }

    /**
     * Refuses a pick on a task that is no longer PENDING or PICKING. PICKED -> PICKED is a valid transition (for short
     * picks), so without it a pick after a shortage with a reason would pick the rest and undo the shortage, and a
     * retried full pick would move nothing. Checked before any stock moves.
     */
    private void validateOpen(ReplenishmentTask task) {
        if (!(task.status in OPEN_STATUSES)) {
            String message = "Cannot pick replenishment task ${task.identifier ?: task.id} in status ${task.status}"
            task.errors.reject("status", message)
            throw new ValidationException(message, task.errors)
        }
    }

    /**
     * Refuses a pick of a task assigned to someone else, unless the signed-in user is an administrator at the task's
     * facility. A task nobody started yet can be picked by anyone.
     */
    private void validateAssignee(ReplenishmentTask task) {
        User currentUser = AuthService.currentUser
        if (!task.assignee || task.assignee.id == currentUser?.id) {
            return
        }
        if (userService.isUserInRoleAtLocation(currentUser, task.facility, RoleType.ROLE_ADMIN)) {
            return
        }
        String message = "Replenishment task ${task.identifier} is assigned to another user"
        task.errors.reject("assignee", message)
        throw new ValidationException(message, task.errors)
    }

    /**
     * A request the client has to correct (bad input, unknown action or container, a location without the activity
     * needed): answered 400, as UrlMappings routes ValidationException to ErrorsController.handleValidationErrors.
     */
    private static ValidationException invalidRequest(String message) {
        // handleValidationErrors reads a BeanPropertyBindingResult
        BeanPropertyBindingResult errors = new BeanPropertyBindingResult([:], 'replenishmentTask')
        errors.reject('replenishmentTask.invalidRequest', [message] as Object[], message)
        return new ValidationException(message, errors)
    }

    private void validateReplenishmentContainer(Location replenishmentContainer) {
        if (!replenishmentContainer) {
            throw invalidRequest("Replenishment container does not exist")
        }
        if (!replenishmentContainer.supports(ActivityCode.OUTBOUND_CONTAINER)) {
            throw invalidRequest("Replenishment container ${replenishmentContainer.name} does not support ${ActivityCode.OUTBOUND_CONTAINER} activity")
        }
        if (!replenishmentContainer.supports(ActivityCode.HOLD_STOCK)) {
            throw invalidRequest("Replenishment container ${replenishmentContainer.name} does not support ${ActivityCode.HOLD_STOCK} activity")
        }
    }

    private void validateStagingLocation(Location stagingLocation) {
        if (!stagingLocation.supports(ActivityCode.STAGING_LOCATION)) {
            throw invalidRequest("Staging location ${stagingLocation.name} does not support ${ActivityCode.STAGING_LOCATION} activity")
        }
        if (!stagingLocation.supports(ActivityCode.HOLD_STOCK)) {
            throw invalidRequest("Staging location ${stagingLocation.name} does not support ${ActivityCode.HOLD_STOCK} activity")
        }
        // Only lanes set aside for bin replenishment, not every outbound staging lane
        if (!stagingLocation.supports(ActivityCode.BIN_REPLENISHMENT)) {
            throw invalidRequest("Staging location ${stagingLocation.name} does not support ${ActivityCode.BIN_REPLENISHMENT} activity")
        }
    }
}
