/**
 * Copyright (c) 2012 Partners In Health.  All rights reserved.
 * The use and distribution terms for this software are covered by the
 * Eclipse Public License 1.0 (http://opensource.org/licenses/eclipse-1.0.php)
 * which can be found in the file epl-v10.html at the root of this distribution.
 * By using this software in any fashion, you are agreeing to be bound by
 * the terms of this license.
 * You must not remove this notice, or any other, from this software.
 **/
package org.pih.warehouse.picking

import grails.core.GrailsApplication
import grails.gorm.transactions.Transactional
import grails.validation.ValidationException
import org.hibernate.ObjectNotFoundException
import org.pih.warehouse.api.PickTaskStatus
import org.pih.warehouse.api.picking.DropPickTaskCommand
import org.pih.warehouse.api.picking.SearchPickTaskCommand
import org.pih.warehouse.auth.AuthService
import org.pih.warehouse.core.ActivityCode
import org.pih.warehouse.core.RequisitionItemEvent
import org.pih.warehouse.core.history.EventLogCode
import org.pih.warehouse.core.DeliveryTypeCode
import org.pih.warehouse.core.Location
import org.pih.warehouse.core.LocationService
import org.pih.warehouse.core.RequisitionEvent
import org.pih.warehouse.core.RoleType
import org.pih.warehouse.core.User
import org.pih.warehouse.core.UserService
import org.pih.warehouse.core.WebhookEventType
import org.pih.warehouse.core.Person
import org.pih.warehouse.core.WebhookPublisherService
import org.pih.warehouse.inventory.InventoryItem
import org.pih.warehouse.inventory.InventoryService
import org.pih.warehouse.inventory.ProductAvailabilityService
import org.pih.warehouse.inventory.StockMovementService
import org.pih.warehouse.inventory.Transaction
import org.pih.warehouse.inventory.TransactionAction
import org.pih.warehouse.inventory.TransactionSource
import org.pih.warehouse.inventory.TransferStockCommand
import org.pih.warehouse.picklist.Picklist
import org.pih.warehouse.picklist.PicklistItem
import org.pih.warehouse.picklist.PicklistService
import org.pih.warehouse.requisition.Requisition
import org.pih.warehouse.requisition.RequisitionItem
import org.pih.warehouse.requisition.RequisitionService
import org.pih.warehouse.requisition.RequisitionStatus
import org.pih.warehouse.shipping.Shipment

@Transactional
class PickTaskService {

    GrailsApplication grailsApplication
    InventoryService inventoryService
    ProductAvailabilityService productAvailabilityService
    PicklistService picklistService
    StockMovementService stockMovementService
    WebhookPublisherService webhookPublisherService
    RequisitionService requisitionService
    UserService userService
    LocationService locationService

    @Transactional(readOnly = true)
    List<PickTask> search(SearchPickTaskCommand command, Map params = [:]) {
        log.info "Searching pick tasks for facility=${command.facility?.name}, deliveryTypeCode=${command.deliveryTypeCode}, ordersCount=${command.ordersCount}"

        Integer max = params.int('max') ?: 100
        Integer offset = params.int('offset') ?: 0
        boolean excludeAssignedRequisitions = command.excludeAssignedRequisitions ?: false

        List<String> requisitionIds = findRequisitionIdsForPicking(command)

        List<PickTaskStatus> statusesToSearch = command.status
        if (!statusesToSearch  && !command.outboundContainerId && !command.outboundContainerIds && !command.requisitionId) {
            statusesToSearch = [PickTaskStatus.PENDING, PickTaskStatus.PICKING]
        }

        List<String> assignedRequisitions
        if (excludeAssignedRequisitions) {
            assignedRequisitions = findRequisitionIdsWithPickTaskAssigned(command.facility, statusesToSearch)
        }

        List<PickTask> tasks = PickTask.createCriteria().list(max: max, offset: offset) {
            if (command.facility) {
                eq("facility", command.facility)
            }

            if (command.ordersCount) {
                // an empty candidate list must yield no results rather than an unfiltered search
                'in'("requisition.id", requisitionIds ?: [""])
            }

            if (command.deliveryTypeCode) {
                eq("deliveryTypeCode", command.deliveryTypeCode)
            }

            if (command.assigneeId) {
                eq("assignee.id", command.assigneeId)
            }

            if (statusesToSearch) {
                'in'("status", statusesToSearch)
            }

            if (command.priority) {
                eq("priority", command.priority)
            }

            if (command.outboundContainerId || command.outboundContainerIds) {
                createAlias("outboundContainer", "oc")
            }

            if (command.outboundContainerId) {
                or {
                    eq("oc.id", command.outboundContainerId)
                    eq("oc.locationNumber", command.outboundContainerId)
                }
            }

            if (command.outboundContainerIds) {
                'in'("oc.id", command.outboundContainerIds)
            }

            if (command.requisitionId) {
                createAlias("requisition", "r")

                or {
                    eq("r.id", command.requisitionId)
                    eq("r.requestNumber", command.requisitionId)
                }
            } else if (assignedRequisitions) {
                // apply assignedRequisitions only when command.requisitionId is not given
                not {
                    'in'("requisition.id", assignedRequisitions)
                }
            }

            // Priority first, except in a batch whose orders were already chosen by priority
            if (!command.ordersCount) {
                order("priority", "asc")
            }
            // Then the walk path: zone, then bin location, with unsequenced ones last
            Location.orderByWalkPath(delegate, "location")
            order("dateCreated", "asc")
            order("id", "asc")
        }

        // PickTask is a denormalized snapshot (see the pick_task DB view), not live-linked to the stock
        // ledger, so a PICKED task's stock can be moved or removed later through a side channel (stock
        // transfer, manual removal) that never updates it. Flag those rather than hide them, so users
        // can still recover the work but see it needs a closer look. Only meaningful for a PICKED-only
        // search - other statuses are left untouched (hasStockIssue stays null).
        if (statusesToSearch == [PickTaskStatus.PICKED]) {
            annotateStockIssues(tasks)
        }

        return tasks
    }

    /**
     * Where the staged lines of each task's order sit, with one query for all the orders of the tasks.
     */
    @Transactional(readOnly = true)
    void populateOrderStagedLocations(Collection<PickTask> tasks) {
        List<String> requisitionIds = tasks.collect { it.requisition?.id }.findAll().unique()
        if (!requisitionIds) {
            return
        }

        List<Object[]> rows = PicklistItem.executeQuery("""
            select pl.requisition.id, pli.stagingLocation.id, count(pli.id)
            from PicklistItem pli join pli.picklist pl
            where pl.requisition.id in (:requisitionIds)
              and pli.status = :status
              and pli.dateStaged is not null
              and pli.stagingLocation is not null
            group by pl.requisition.id, pli.stagingLocation.id
        """, [requisitionIds: requisitionIds, status: PickTaskStatus.STAGED.name()])

        Map<String, List<Map>> locationsByRequisition = [:].withDefault { [] }
        if (rows) {
            Map<String, Location> locations = Location.getAll(rows.collect { it[1] }.unique()).collectEntries { [(it.id): it] }
            rows.each { Object[] row ->
                locationsByRequisition[row[0]] << [location: locations[row[1]].toBaseJson(), taskCount: row[2] as Integer]
            }
            locationsByRequisition.values().each { List<Map> stagedLocations ->
                stagedLocations.sort { Map a, Map b -> b.taskCount <=> a.taskCount ?: a.location.name <=> b.location.name }
            }
        }

        tasks.each { PickTask task ->
            task.orderStagedLocations = locationsByRequisition[task.requisition?.id]
        }
    }

    private void annotateStockIssues(List<PickTask> tasks) {
        tasks.each { PickTask task ->
            task.hasStockIssue = !hasPickedStockStillAvailable(task)
        }
    }

    private boolean hasPickedStockStillAvailable(PickTask task) {
        Location binLocation = task.outboundContainer ?: task.location
        if (!binLocation) {
            return false
        }
        BigDecimal quantityOnHand = productAvailabilityService.getQuantityOnHandInBinLocation(task.inventoryItem, binLocation)
        return quantityOnHand != null && quantityOnHand >= (task.quantityPicked ?: 0)
    }

    @Transactional(readOnly = true)
    List<Map> countOrdersByDeliveryType(SearchPickTaskCommand command) {
        Map<DeliveryTypeCode, Integer> available = countDistinctRequisitionsByDeliveryType(command)

        return DeliveryTypeCode.values().collect { DeliveryTypeCode code ->
            [
                    deliveryTypeCode: code.name(),
                    availableCount  : available[code] ?: 0,
            ]
        }
    }

    private Map<DeliveryTypeCode, Integer> countDistinctRequisitionsByDeliveryType(SearchPickTaskCommand command) {
        List<PickTaskStatus> statuses = command.status ?: [PickTaskStatus.PENDING, PickTaskStatus.PICKING]

        List<String> assignedRequisitions
        if (command.excludeAssignedRequisitions) {
            assignedRequisitions = findRequisitionIdsWithPickTaskAssigned(command.facility, statuses)
        }
        List results = PickTask.createCriteria().list {
            projections {
                groupProperty("deliveryTypeCode")
                countDistinct("requisition")
            }
            eq("facility", command.facility)
            'in'("requisitionStatus", RequisitionStatus.listNotYetPicked())
            'in'("status", statuses)

            if (assignedRequisitions) {
                not {
                    'in'("requisition.id", assignedRequisitions)
                }
            }
        }
        return results.collectEntries { row -> [(row[0]): (row[1] as Integer)] }
    }

    @Transactional(readOnly = true)
    PickTask get(String id) {
        if (!id) {
            return null
        }

        return PickTask.get(id)
    }

    /**
     * The pick task, if it belongs to the facility (the facility in the request URL); null otherwise.
     */
    @Transactional(readOnly = true)
    PickTask get(String id, Location facility) {
        PickTask task = get(id)
        return task && facility && task.facility?.id == facility.id ? task : null
    }

    /**
     * Applies an action to a pick task. When a facility is given (the facility in the request URL), a task of
     * another facility is not found. The signed-in user is recorded as the picker; the assignee is the signed-in
     * user unless assigneeId names someone else, which needs the admin role at the task's facility.
     */
    PickTask patch(String id, Map data = [:], Location facility = null) {
        PickTask task = facility ? get(id, facility) : get(id)

        if (!task) {
            throw new ObjectNotFoundException(id, "Pick task ${id} was not found")
        }

        String currentUserId = AuthService.currentUser?.id

        switch (data?.action) {

            case 'start':
                start(task, assigneeFor(task, data.assigneeId as String))
                break

            case 'pick':
                pick(task, data.outboundContainerId as String, currentUserId)
                break

            case 'short-pick':
                shortPick(task, data.outboundContainerId as String, data.quantityPicked as Integer,
                        currentUserId, data.reasonCode as String)
                break

            default:
                throw new UnsupportedOperationException("Unsupported action: ${data?.action}")
        }

        if (task) {
            task.discard()
        }

        return task
    }

    /**
     * The user to assign the task to: the signed-in user, unless the request names another user, which needs the
     * admin role at the task's facility (the same role that reassigns the picker of an order).
     */
    private String assigneeFor(PickTask task, String requestedAssigneeId) {
        User currentUser = AuthService.currentUser
        if (!requestedAssigneeId || requestedAssigneeId == currentUser?.id) {
            return currentUser?.id
        }
        String message = null
        if (!userService.isUserInRoleAtLocation(currentUser, task.facility, RoleType.ROLE_ADMIN)) {
            message = "Only an administrator can assign pick task ${task.id} to another user"
        } else if (!User.get(requestedAssigneeId)) {
            message = "User ${requestedAssigneeId} was not found"
        }
        if (message) {
            task.errors.reject("assignee", message)
            throw new ValidationException(message, task.errors)
        }
        return requestedAssigneeId
    }

    void start(PickTask task, String assigneeId) {
        if (task.assignee && task.assignee.id != assigneeId) {
            task.errors.reject("assignee", "Pick task ${task.id} is already assigned to another user")
            throw new ValidationException("Pick task ${task.id} is already assigned to another user", task.errors)
        }

        executeStateTransition(task, PickTaskStatus.PICKING)
        webhookPublisherService.publishRequisitionEvent(task.requisition, WebhookEventType.PICK_STARTED)

        PicklistItem existingPickItem = PicklistItem.get(task.id)
        existingPickItem.assignee = Person.get(assigneeId)
        existingPickItem.dateAssigned = new Date()
        existingPickItem.dateStarted = new Date()

        save(task)
    }

    /**
     * The container the picked stock goes into. When the picker skipped the container scan and the
     * facility allows that, their own standing container is used, so the stock always lands somewhere
     * that does not support PICK_STOCK and cannot be re-allocated out from under them.
     */
    private Location resolveOutboundContainer(PickTask task, String outboundContainerId, Person pickedBy) {
        if (outboundContainerId) {
            Location outboundContainer = findInFacility(outboundContainerId, task.facility)
            validateOutboundContainer(outboundContainer, task)
            return outboundContainer
        }

        if (!task.facility?.supports(ActivityCode.ALLOW_OUTBOUND_CONTAINER_BYPASS)) {
            throw new IllegalArgumentException("Outbound container is required at ${task.facility?.name}")
        }

        return locationService.findOrCreateEmployeeLocation(task.facility, pickedBy)
    }

    // A task records a single outbound container, so the rest of a partly picked task has to follow its first part
    private static void validateSameContainerAsInitialPick(PicklistItem picklistItem, Location outboundContainer) {
        Location initialContainer = picklistItem?.outboundContainer
        if (!picklistItem?.quantityPicked || !initialContainer || initialContainer.id == outboundContainer?.id) {
            return
        }
        String initialContainerLabel = initialContainer.supports(ActivityCode.EMPLOYEE_LOCATION) ?
                initialContainer.name : (initialContainer.locationNumber ?: initialContainer.name)
        throw new IllegalArgumentException("This item was already partly picked into ${initialContainerLabel}. " +
                "Pick the rest into the same container.")
    }

    void pick(PickTask task, String outboundContainerId, String pickedById) {
        Person pickedBy = Person.get(pickedById)
        Location outboundContainer = resolveOutboundContainer(task, outboundContainerId, pickedBy)
        PicklistItem existingPickItem = PicklistItem.get(task.id)
        validateSameContainerAsInitialPick(existingPickItem, outboundContainer)

        transferToContainer(task, outboundContainer, task.quantityRequired.toInteger())
        executeStateTransition(task, PickTaskStatus.PICKED)

        existingPickItem.pickedBy = pickedBy
        existingPickItem.datePicked = new Date()
        existingPickItem.outboundContainer = outboundContainer
        existingPickItem.quantityPicked = task.quantityRequired.toInteger()

        save(task)
    }

    void shortPick(PickTask task, String outboundContainerId, Integer quantityPicked, String pickedById, String reasonCode) {
        PicklistItem existingPickItem = PicklistItem.get(task.id)

        if (quantityPicked == null || quantityPicked < 0) {
            throw new IllegalArgumentException("Quantity picked must be a non-negative integer")
        }

        // A shortage is handled once: a short pick with a reason code ends the task (PICKED or STAGED), so a new
        // shortage is one recorded on a task that is still open. The stored reason code is not a reliable signal,
        // because the web pick page also stores the reason for an allocation change on the picklist item.
        // The stock that should have been in the bin is held in the facility's lost and found location, so it is
        // not allocated again and Inventory can investigate it. When the facility has no lost and found location,
        // the shortage is still recorded, but nothing is moved.
        boolean newShortage = reasonCode && task.status in [PickTaskStatus.PENDING, PickTaskStatus.PICKING]

        if (quantityPicked > 0) {
            Location outboundContainer = resolveOutboundContainer(task, outboundContainerId, Person.get(pickedById))
            validateSameContainerAsInitialPick(existingPickItem, outboundContainer)
            picklistService.updatePicklistItem(existingPickItem.id, task.product?.id, quantityPicked.toBigDecimal(), pickedById, reasonCode)
            transferToContainer(task, outboundContainer, quantityPicked)
            existingPickItem.outboundContainer = outboundContainer
        }

        def isFullyPicked = task.quantityRequired.toInteger() == existingPickItem.quantityPicked

        if (quantityPicked == 0 && reasonCode) { // 0-quantity short pick, we skip transfer to container
            existingPickItem.reasonCode = reasonCode
            // Only use STAGED if nothing was ever picked (pure cancellation)
            if (!existingPickItem.quantityPicked || existingPickItem.quantityPicked == 0) {
                // STAGED is used as a terminal status for items that were never picked - there's nothing to physically stage
                executeStateTransition(task, PickTaskStatus.STAGED)
            } else {
                executeStateTransition(task, PickTaskStatus.PICKED)
            }
        } else if (reasonCode || isFullyPicked) {
            executeStateTransition(task, PickTaskStatus.PICKED)
        }

        save(task)

        if (newShortage) {
            Location lostAndFound = findLostAndFoundLocation(task)
            Integer quantityMovedToLostAndFound = lostAndFound ? transferShortageToLostAndFound(task, existingPickItem, lostAndFound) : 0
            sendShortageNotification(existingPickItem, quantityMovedToLostAndFound, lostAndFound)
        }

        // has to be done after save() because we need new requisition status for isCanceledDuringPick() check
        if (!existingPickItem.quantityPicked || existingPickItem.quantityPicked == 0) {
            Set<PicklistItem> list = existingPickItem.picklist.picklistItems
            if (list.every { it.requisitionItem.isCanceled() || it.requisitionItem.isCanceledDuringPick() }) {
                requisitionService.cancelRequisition(existingPickItem.requisitionItem?.requisition)
            }
        }
    }

    List<PickTask> reallocate(PickTask task, List picklistItems) {
        if (!picklistItems) {
            throw new IllegalArgumentException("Must specify picklistItems")
        }

        RequisitionItem requisitionItem = task.requisitionItem
        if (!requisitionItem) {
            throw new IllegalStateException("Pick task ${task.id} has no associated requisition item")
        }

        // Every new pick must name an existing inventory item (a picklist item without one breaks the product
        // availability refresh) and its bin must exist at the task's facility; check them all before anything is deleted
        picklistItems.each { item ->
            if (!item.inventoryItem?.id) {
                throw new IllegalArgumentException("Each picklist item must specify an inventory item")
            }
            if (!InventoryItem.get(item.inventoryItem.id)) {
                throw new IllegalArgumentException("Inventory item ${item.inventoryItem.id} does not exist")
            }
            if (item.binLocation?.id && !findInFacility(item.binLocation.id as String, task.facility)) {
                throw new IllegalArgumentException("Bin location ${item.binLocation.id} is not a location of facility ${task.facility?.name}")
            }
        }

        // Delete only the specific picklist item being reallocated (task.id === picklistItem.id)
        String locationId = null
        String productId = requisitionItem?.product?.id
        String facilityId = requisitionItem?.requisition?.origin?.id
        PicklistItem currentPicklistItem = PicklistItem.get(task.id)
        if (currentPicklistItem) {
            Picklist picklist = currentPicklistItem.picklist
            locationId = currentPicklistItem.binLocation?.id
            currentPicklistItem.disableRefresh = Boolean.TRUE
            picklist?.removeFromPicklistItems(currentPicklistItem)
            requisitionItem.removeFromPicklistItems(currentPicklistItem)
            currentPicklistItem.delete(flush: true)
        }

        // Refresh product availability for the previous bin location so its quantityAllocated is recalculated.
        // Current bin locations are refreshed by createOrUpdatePicklistItem below.
        // TODO Consider one refresh at product or facility level instead of this refresh and second after creating a new pick list item
        if (locationId && productId && facilityId) {
            productAvailabilityService.refreshProductsAvailability(facilityId, [productId], [locationId], false)
        }

        // Create new picklist items for each selected bin location
        picklistItems.each { item ->
            InventoryItem inventoryItem = InventoryItem.get(item.inventoryItem.id)

            Location binLocation = item.binLocation?.id ?
                    findInFacility(item.binLocation.id as String, task.facility) : null

            Integer quantityToPick = item.quantity ? new Integer(item.quantity) : null

            stockMovementService.createOrUpdatePicklistItem(
                    requisitionItem,
                    null,
                    inventoryItem,
                    binLocation,
                    0,
                    null,
                    null,
                    false,
                    quantityToPick
            )
        }

        // Return newly created pick tasks for this requisition item
        return PickTask.findAllByRequisitionItem(requisitionItem)
    }

    def drop(String outboundContainerId, Map data = [:]) {
        Location outboundContainer = Location.findByLocationNumberOrId(outboundContainerId, outboundContainerId)
        if (!outboundContainer) {
            throw new IllegalArgumentException("Outbound container with identifier ${outboundContainerId} does not exist")
        }
        return drop(outboundContainer, data)
    }

    /**
     * Applies an action to a whole outbound container. The signed-in user is recorded as the user who staged it.
     */
    def drop(Location outboundContainer, Map data = [:]) {
        switch (data?.action) {

            case 'drop':
                DropPickTaskCommand command = new DropPickTaskCommand(
                        facility: outboundContainer.parentLocation,
                        outboundContainerId: outboundContainer.id,
                        stagingLocationId: data.stagingLocationId as String,
                        overrideStagingLocationZone: data.overrideStagingLocationZone as Boolean ?: false,
                )
                dropToStaging(command)
                break

            default:
                throw new UnsupportedOperationException("Unsupported action: ${data?.action}")
        }
    }

    void save(PickTask task) {
        task.discard()

        PicklistItem existingPickItem = PicklistItem.get(task.id)
        boolean statusChanged = existingPickItem.status != task.status.toString()
        existingPickItem.status = task.status.toString()
        Requisition requisition = existingPickItem?.requisitionItem?.requisition

        if (!requisition) {
            return
        }

        def allOrderTasks = requisition?.picklist?.picklistItems ?: []

        if (task.status == PickTaskStatus.PICKED) {
            boolean allTasksPicked = allOrderTasks.every {
                it.status in [PickTaskStatus.PICKED.name(), PickTaskStatus.STAGED.name()]
            }
            if (allTasksPicked && requisition.status < RequisitionStatus.PICKED && !requisition.isWaitingForStock()) {
                requisition.status = RequisitionStatus.PICKED
            }
        } else if (task.status == PickTaskStatus.STAGED) {
            RequisitionItem requisitionItem = existingPickItem.requisitionItem
            boolean allItemTasksStaged = allOrderTasks.findAll { it.requisitionItem?.id == requisitionItem.id }.every {
                it.status == PickTaskStatus.STAGED.name()
            }
            // Notify once per requisition item, when the last of its tasks is staged
            // (published before REQUISITION_STAGED so item events precede the order-level event)
            // Send the event only if the status changed, all tasks are staged and the item
            // has a quantity picked (it is not canceled)
            if (statusChanged && allItemTasksStaged && requisitionItem.calculateQuantityPicked() > 0) {
                grailsApplication.mainContext.publishEvent(new RequisitionItemEvent(requisitionItem.id, WebhookEventType.REQUISITION_ITEM_STAGED))
            }

            boolean allTasksStaged = allOrderTasks.every {
                it.status == PickTaskStatus.STAGED.name()
            }
            if (allTasksStaged && !requisition.isWaitingForStock()) {
                stageRequisition(requisition)
            }
        }

        requisition.save(cascade: true, failOnError: true)
    }

    void stageRequisition(Requisition requisition) {
        requisition.status = RequisitionStatus.STAGED

        // Staged again after an amendment, so the existing shipment items may no longer match the picks
        Shipment shipment = requisition.shipment
        if (shipment) {
            requisition.requisitionItems.each { RequisitionItem requisitionItem ->
                stockMovementService.refreshShipmentItems(requisitionItem, shipment)
            }
        } else {
            shipment = stockMovementService.createShipment(requisition)
            stockMovementService.createMissingShipmentItems(requisition, shipment)
        }

        grailsApplication.mainContext.publishEvent(new RequisitionEvent(requisition.id, WebhookEventType.REQUISITION_STAGED))
    }

    void executeStateTransition(PickTask task, PickTaskStatus to, boolean validate = true) {
        PickTaskStatus from = task.status ?: PickTaskStatus.PENDING
        if (validate && !PickTaskStatus.validateTransition(from, to)) {
            throw new IllegalStateException("Invalid transition ${from} -> ${to}")
        }
        task.status = to
    }

    /**
     * Moves every PICKED task matching the command's scope into the staging location. Driven by the
     * tasks rather than by what the container holds, because neither an order nor a subset of one can
     * be expressed in terms of container availability.
     */
    void dropToStaging(DropPickTaskCommand command) {
        if (!command.stagingLocationId?.trim()) {
            throw new IllegalArgumentException("Staging location is required")
        }
        Location stagingLocation = findInFacility(command.stagingLocationId, command.facility)
        if (!stagingLocation) {
            throw new StagingLocationNotFoundException(command.stagingLocationId)
        }
        validateStagingLocation(stagingLocation)

        List<PickTask> tasks = findTasksInDropScope(command)
        if (!tasks) {
            throw new IllegalStateException("No picked items found for the given scope")
        }

        // Explicit ids must all be stageable, otherwise the caller would believe items were staged
        // that another device already staged or that sit outside the scope
        if (command.pickTaskIds) {
            Set<String> missing = (command.pickTaskIds as Set<String>) - (tasks*.id as Set<String>)
            if (missing) {
                throw new IllegalStateException("Pick tasks ${missing.join(', ')} are not picked or are outside the given scope")
            }
        }

        // Every pick lands in a container since the bypass resolves to the picker's own location
        tasks.each { PickTask task ->
            if (!task.outboundContainer) {
                throw new IllegalStateException("Pick task ${task.identifier ?: task.id} has no outbound container")
            }
        }

        validateFullyAllocated(tasks)

        // Validate the zone for every task up front so the drop fails atomically rather than
        // partially transferring stock before hitting a mismatch on a later item.
        boolean overrideStagingLocationZone = command.overrideStagingLocationZone ?: false
        tasks.each { PickTask task -> validateStagingLocationZone(stagingLocation, task, overrideStagingLocationZone) }

        Person stagedBy = AuthService.currentUser
        tasks.each { PickTask task ->
            transferToStaging(task, task.outboundContainer, stagingLocation)
            // PickTask is backed by a view; transferToStaging only detaches it when it moves stock
            task.discard()

            executeStateTransition(task, PickTaskStatus.STAGED)
            PicklistItem existingPickItem = PicklistItem.get(task.id)
            existingPickItem.stagingLocation = stagingLocation
            existingPickItem.dateStaged = new Date()
            existingPickItem.stagedBy = stagedBy

            save(task)
        }
    }

    private static void validateFullyAllocated(List<PickTask> tasks) {
        tasks*.requisition.unique { it.id }.each { Requisition requisition ->
            List<RequisitionItem> unallocatedLines = requisition.unallocatedLines
            if (unallocatedLines) {
                throw new IllegalStateException("Order ${requisition.requestNumber} cannot be staged, not fully allocated: " +
                        "${unallocatedLines*.product*.productCode.join(', ')}. " +
                        "Amend the order or allocate the missing stock first.")
            }
        }
    }

    private List<PickTask> findTasksInDropScope(DropPickTaskCommand command) {
        Location outboundContainer = null
        if (command.outboundContainerId) {
            outboundContainer = findInFacility(command.outboundContainerId, command.facility)
            if (!outboundContainer) {
                throw new IllegalArgumentException("Outbound container with identifier ${command.outboundContainerId} does not exist")
            }
        }

        Requisition requisition = null
        if (command.requisitionId) {
            requisition = Requisition.get(command.requisitionId) ?: Requisition.findByRequestNumber(command.requisitionId)
            if (!requisition) {
                throw new IllegalArgumentException("Order with identifier ${command.requisitionId} does not exist")
            }
        }

        return PickTask.createCriteria().list {
            eq("facility", command.facility)
            eq("status", PickTaskStatus.PICKED)

            if (outboundContainer) {
                eq("outboundContainer", outboundContainer)
            }

            if (requisition) {
                eq("requisition", requisition)
            }

            if (command.pickTaskIds) {
                'in'("id", command.pickTaskIds)
            }
        }
    }

    void transferToContainer(PickTask task, Location container, Integer quantity) {
        if (!task.facility.supports(ActivityCode.TRACK_INTERNAL_TRANSACTIONS)) {
            log.warn("Skipping transfer to container: Facility does not support TRACK_INTERNAL_TRANSACTIONS activity")
            return
        }

        TransferStockCommand command = new TransferStockCommand()
        command.location = task.facility
        command.binLocation = task.location
        command.inventoryItem = task.inventoryItem
        command.quantity = quantity
        command.otherLocation = task.facility
        command.otherBinLocation = container
        command.transferOut = Boolean.TRUE
        command.disableRefresh = Boolean.TRUE
        transfer(task, command)
    }

    private Location findLostAndFoundLocation(PickTask task) {
        Location lostAndFound = task.facility?.internalLocations?.find { it.supports(ActivityCode.LOST_AND_FOUND) }
        if (!lostAndFound) {
            log.warn("Skipping transfer to lost and found for pick task ${task.identifier}: facility ${task.facility?.name} has no lost and found location")
        }
        return lostAndFound
    }

    /**
     * Moves the shorted quantity (quantity requested - quantity picked) from the pick bin to the lost and found
     * location. The quantity is capped at what is still recorded in the bin; when internal transactions are not
     * tracked, the picked quantity is still in the bin, so it is not available to move.
     *
     * The transfer is linked to the picklist (like the transfer to the outbound container), so rolling back the
     * pick tasks moves the stock back to the pick bin.
     *
     * @return the quantity moved to lost and found
     */
    private Integer transferShortageToLostAndFound(PickTask task, PicklistItem picklistItem, Location lostAndFound) {
        Integer quantityPicked = picklistItem.quantityPicked ?: 0
        Integer quantityShorted = (picklistItem.quantity ?: 0) - quantityPicked
        if (quantityShorted <= 0) {
            return 0
        }

        Integer quantityInBin = inventoryService.getBinLocationsByInventoryItem(task.facility, task.inventoryItem).find {
            it.binLocation == task.location
        }?.quantity ?: 0
        if (!task.facility.supports(ActivityCode.TRACK_INTERNAL_TRANSACTIONS)) {
            quantityInBin -= quantityPicked
        }

        Integer quantity = Math.min(quantityShorted, quantityInBin)
        if (quantity <= 0) {
            log.warn("Skipping transfer to lost and found for pick task ${task.identifier}: no stock left in ${task.location?.name}")
            return 0
        }
        if (quantity < quantityShorted) {
            log.warn("Only ${quantity} of ${quantityShorted} shorted units are left in ${task.location?.name} for pick task ${task.identifier}")
        }

        TransferStockCommand command = new TransferStockCommand()
        command.location = task.facility
        command.binLocation = task.location
        command.inventoryItem = task.inventoryItem
        command.quantity = quantity
        command.otherLocation = task.facility
        command.otherBinLocation = lostAndFound
        command.transferOut = Boolean.TRUE
        command.disableRefresh = Boolean.TRUE
        transfer(task, command)

        return quantity
    }

    private void sendShortageNotification(PicklistItem picklistItem, Integer quantityMovedToLostAndFound, Location lostAndFound) {
        try {
            grailsApplication.mainContext.publishEvent(new PickShortageEvent(picklistItem, quantityMovedToLostAndFound, lostAndFound))
        } catch (Exception e) {
            log.error("Error while processing PickShortageEvent", e)
        }
    }

    void transferToStaging(PickTask task, Location sourceBin, Location stagingLocation) {
        if (!task.facility.supports(ActivityCode.TRACK_INTERNAL_TRANSACTIONS)) {
            log.warn("Skipping transfer to staging: Facility does not support TRACK_INTERNAL_TRANSACTIONS activity")
            return
        }

        TransferStockCommand command = new TransferStockCommand()
        command.location = task.facility
        command.binLocation = sourceBin
        command.inventoryItem = task.inventoryItem
        command.quantity = task.quantityPicked.toInteger()
        command.otherLocation = task.facility
        command.otherBinLocation = stagingLocation
        command.transferOut = Boolean.TRUE
        command.disableRefresh = Boolean.TRUE
        transfer(task, command)
    }

    void transfer(PickTask task, TransferStockCommand command) {
        task.discard()

        Transaction transaction = inventoryService.transferStock(command)
        if (transaction.hasErrors()) {
            String errorMessage = transaction.errors.allErrors.collect { it.defaultMessage ?: it.code }.join('; ')
            throw new ValidationException(
                    "Unable to transfer stock for pick task ${task.identifier} (order ${task.requisitionNumber}): ${errorMessage}",
                    transaction.errors)
        }
        transaction.transactionSource = createPickTaskTransactionSource(task)

        grailsApplication.mainContext.publishEvent(new PickTaskUpdateEvent(task))
    }


    TransactionSource createPickTaskTransactionSource(PickTask pickTask) {
        PicklistItem picklistItem = PicklistItem.get(pickTask.id)
        if (!picklistItem) {
            throw new ValidationException("PicklistItem not found for PickTask id: ${pickTask.id}", null)
        }

        TransactionSource transactionSource = new TransactionSource(
                transactionAction: TransactionAction.PICK_TASK,
                picklist: picklistItem.picklist,
                origin: pickTask.facility
        )

        if (!transactionSource.validate()) {
            throw new ValidationException("Invalid transaction source", transactionSource.errors)
        }

        return transactionSource.save()
    }

    /**
     * Rollback the pick task from any state before ISSUED to pending state.
     *
     * @param requisition Requisition
     * @return boolean
     */
    boolean rollbackPickTasks(Requisition requisition) {
        if (requisition.status >= RequisitionStatus.ISSUED) {
            throw new IllegalStateException("Cannot rollback pick tasks for requisition with status: ${requisition.status}")
        }

        if (requisition.picklist) {
            // First delete local transfers and transaction sources
            List<TransactionSource> transactionSources = TransactionSource.findAllByPicklist(requisition.picklist)
            List<Transaction> transactions =  transactionSources?.associatedTransactions?.flatten()
            transactions?.each {
                inventoryService.deleteLocalTransfer(it)
            }
            transactionSources?.each {
                it.delete()
            }

            // Then delete shipment items associated with the requisition (if any)
            requisition.requisitionItems?.each { RequisitionItem requisitionItem ->
                stockMovementService.removeShipmentItemsForModifiedRequisitionItem(requisitionItem)
            }

            // Once we are done with deleting transactions and shipment items, we can clear the picklist
            // (delete picklist items)
            picklistService.clearPicklist(requisition.picklist.id)
        }

        // Finally set requisition status to VERIFYING
        requisition.status = RequisitionStatus.VERIFYING
        requisition.save()

        return true
    }

    /**
     * `.find` returns only the first picklist item that has an assignee, on the assumption that any item being
     * assigned means the whole order is assigned to that same person. Unassign/reassign (below) act on this
     * same assumption, clearing or overwriting the assignee on ALL picklist items at once.
     *
     * That assumption can currently be violated by the mobile app, which assigns one picklist item at a time
     * and could let different items on the same order end up with different assignees. Unassign/reassign exist
     * precisely to let an admin recover from that kind of stuck/inconsistent state from the web app.
     *
     * Items in any status count, so the picker is still shown once the items are picked or staged.
     */
    Person getCurrentAssignee(Requisition requisition) {
        return requisition?.picklist?.picklistItems?.find { PicklistItem item -> item.assignee }?.assignee
    }

    void unassign(Requisition requisition) {
        validateAssignmentChangeAllowed(requisition)

        Person previousAssignee = getCurrentAssignee(requisition)
        if (!previousAssignee) {
            return
        }

        requisition.picklist?.picklistItems?.each { PicklistItem item ->
            if (item.assignee) {
                item.assignee = null
                item.dateAssigned = null
                item.save(failOnError: true)
            }
        }

        requisitionService.logRequisitionEvent(requisition.id, "Picker ${previousAssignee.name} was unassigned", EventLogCode.INFO_OCCURRED)
    }

    void reassign(Requisition requisition, String assigneeId) {
        validateAssignmentChangeAllowed(requisition)

        Person newAssignee = Person.get(assigneeId)
        if (!newAssignee) {
            throw new IllegalArgumentException("Assignee ${assigneeId} not found")
        }

        Person previousAssignee = getCurrentAssignee(requisition)
        Date now = new Date()
        requisition.picklist?.picklistItems?.each { PicklistItem item ->
            item.assignee = newAssignee
            item.dateAssigned = now
            item.save(failOnError: true)
        }

        requisitionService.logRequisitionEvent(requisition.id,
                "Picker was reassigned from ${previousAssignee?.name ?: 'Unassigned'} to ${newAssignee.name}", EventLogCode.INFO_OCCURRED)
    }

    private void validateAssignmentChangeAllowed(Requisition requisition) {
        if (requisition.status >= RequisitionStatus.ISSUED) {
            throw new IllegalStateException("Cannot change picker assignment for requisition with status: ${requisition.status}")
        }
    }

    /**
     * The outbound container of the facility with this id or location number, or null.
     */
    @Transactional(readOnly = true)
    Location findOutboundContainer(String outboundContainerId, Location facility) {
        return findInFacility(outboundContainerId, facility)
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

    private List<String> findRequisitionIdsForPicking(SearchPickTaskCommand command) {
        Integer ordersCount = command.ordersCount
        if (!ordersCount) {
            return []
        }

        List<PickTaskStatus> statusesToSearch = command.status ?: [PickTaskStatus.PENDING, PickTaskStatus.PICKING]

        // FIXME refactor findRequisitionIdsWithPickTaskAssigned method to include it in the query itself,
        //  it could return a DetachedCriteria and be treated as a subquery instead of two separate queries
        List<String> assignedRequisitions = findRequisitionIdsWithPickTaskAssigned(command.facility, statusesToSearch)

        List<Requisition> candidates = PickTask.createCriteria().list {
            projections {
                distinct("requisition")
            }
            eq("facility", command.facility)
            'in'("requisitionStatus", RequisitionStatus.listNotYetPicked())
            'in'("status", statusesToSearch)

            if (command.deliveryTypeCode) {
                eq("deliveryTypeCode", command.deliveryTypeCode)
            }

            if (assignedRequisitions) {
                not {
                    'in'("requisition.id", assignedRequisitions)
                }
            }
        }

        return candidates.sort { a, b ->
            Integer p1 = a.deliveryTypeCode?.priority ?: 99
            Integer p2 = b.deliveryTypeCode?.priority ?: 99

            return p1 <=> p2 ?: a.dateCreated <=> b.dateCreated
        }.take(ordersCount)*.id
    }

    private List<String> findRequisitionIdsWithPickTaskAssigned(Location facility, List<PickTaskStatus> statusesToSearch) {
        // A requisition assigned to the current mobile user should still be offered to them (e.g. after
        // navigating back out of it), so only requisitions assigned to someone else are excluded here.
        Person currentUser = AuthService.currentUser

        List<Requisition> requisitions = PickTask.createCriteria().list {
            projections {
                distinct("requisition")
            }
            isNotNull("assignee")
            if (currentUser) {
                ne("assignee.id", currentUser.id)
            }
            if (statusesToSearch) {
                'in'("status", statusesToSearch)
            }
            'in' ("requisitionStatus", RequisitionStatus.listNotYetPicked())
            if (facility) {
                eq("facility", facility)
            }
        }

        return requisitions*.id
    }

    private void validateOutboundContainer(Location outboundContainer, PickTask pickTask) {
        if (!outboundContainer) {
            throw new IllegalArgumentException("Outbound container does not exist")
        }

        if (!outboundContainer.supports(ActivityCode.OUTBOUND_CONTAINER)) {
            throw new IllegalArgumentException("Container ${outboundContainer.name} does not support ${ActivityCode.OUTBOUND_CONTAINER} activity")
        }

        if (!outboundContainer.supports(ActivityCode.HOLD_STOCK)) {
            throw new IllegalArgumentException("Container ${outboundContainer.name} does not support ${ActivityCode.HOLD_STOCK} activity")
        }

        ActivityCode taskDeliveryTypeActivity = pickTask.getDeliveryTypeCode().getActivityCode()
        if (taskDeliveryTypeActivity && !outboundContainer.supports(taskDeliveryTypeActivity)) {
            throw new IllegalArgumentException("Container ${outboundContainer.name} does not support ${taskDeliveryTypeActivity} activity")
        }
    }

    private void validateStagingLocation(Location stagingLocation) {
        if (!stagingLocation.supports(ActivityCode.STAGING_LOCATION)) {
            throw new IllegalArgumentException("Staging location ${stagingLocation.name} does not support ${ActivityCode.STAGING_LOCATION} activity")
        }

        if (!stagingLocation.supports(ActivityCode.HOLD_STOCK)) {
            throw new IllegalArgumentException("Staging location ${stagingLocation.name} does not support ${ActivityCode.HOLD_STOCK} activity")
        }
    }

    // Zone-level check, on top of validateStagingLocation's bin-capability check. Opt-in per
    // facility via ActivityCode.VALIDATE_STAGING_LOCATION_ZONE so behaviour can be tuned per
    // facility rather than hard-coded (OBLS-853). Fails closed on missing zone/config so an
    // incomplete facility setup surfaces as a validation failure rather than silently no-op'ing.
    // The mismatch is overridable: the caller (mobile app) can show the message carried on the
    // thrown StagingLocationMismatchException and resubmit with overrideStagingLocationZone = true.
    private void validateStagingLocationZone(Location stagingLocation, PickTask task, boolean overrideStagingLocationZone) {
        ActivityCode deliveryTypeActivity = task.deliveryTypeCode?.activityCode
        if (!deliveryTypeActivity) {
            // Nothing to validate the zone against (e.g. DEFAULT delivery type)
            return
        }

        if (!task.facility?.supports(ActivityCode.VALIDATE_STAGING_LOCATION_ZONE)) {
            return
        }

        if (overrideStagingLocationZone) {
            return
        }

        Location zone = stagingLocation.zone
        if (!zone || !zone.supports(deliveryTypeActivity)) {
            List<Location> expectedZones = locationService.getZones(task.facility).findAll { it.supports(deliveryTypeActivity) }
            String zoneNames = expectedZones ? expectedZones*.name.join(', ') : 'none'
            String message = "This order is ${task.deliveryTypeCode}. You scanned ${stagingLocation.name} " +
                    "(zone: ${zone?.name ?: 'none'}), expected zone is ${zoneNames}."

            throw new StagingLocationMismatchException(message)
        }
    }
}
