/**
 * Copyright (c) 2012 Partners In Health.  All rights reserved.
 * The use and distribution terms for this software are covered by the
 * Eclipse Public License 1.0 (http://opensource.org/licenses/eclipse-1.0.php)
 * which can be found in the file epl-v10.html at the root of this distribution.
 * By using this software in any fashion, you are agreeing to be bound by
 * the terms of this license.
 * You must not remove this notice, or any other, from this software.
 **/
package org.pih.warehouse.putaway

import grails.core.GrailsApplication
import grails.events.EventPublisher
import grails.events.annotation.Publisher
import grails.gorm.transactions.Transactional
import org.apache.commons.beanutils.BeanUtils
import org.grails.web.json.JSONObject
import org.hibernate.ObjectNotFoundException
import org.hibernate.criterion.CriteriaSpecification
import org.hibernate.sql.JoinType
import org.pih.warehouse.inventory.ProductAvailabilityService
import org.springframework.beans.factory.annotation.Value

import org.pih.warehouse.api.Putaway
import org.pih.warehouse.api.PutawayItem
import org.pih.warehouse.api.PutawayStatus
import org.pih.warehouse.api.PutawayTaskStatus
import org.pih.warehouse.api.StatusCategory
import org.pih.warehouse.core.ActivityCode
import org.pih.warehouse.core.Constants
import org.pih.warehouse.core.EventCode
import org.pih.warehouse.core.Location
import org.pih.warehouse.core.LocationTypeCode
import org.pih.warehouse.core.RoleType
import org.pih.warehouse.core.User
import org.pih.warehouse.core.UserService
import org.pih.warehouse.inventory.InventoryItem
import org.pih.warehouse.inventory.InventoryLevel
import org.pih.warehouse.inventory.InventoryService
import org.pih.warehouse.inventory.Transaction
import org.pih.warehouse.inventory.TransferStockCommand
import org.pih.warehouse.order.Order
import org.pih.warehouse.order.OrderEventManager
import org.pih.warehouse.order.OrderIdentifierService
import org.pih.warehouse.order.OrderItem
import org.pih.warehouse.order.OrderItemStatusCode
import org.pih.warehouse.order.OrderService
import org.pih.warehouse.order.OrderStatus
import org.pih.warehouse.order.OrderType
import org.pih.warehouse.product.Product
import org.pih.warehouse.product.ProductAvailability
import org.pih.warehouse.receiving.Receipt
import org.pih.warehouse.receiving.ReceiptItem
import org.pih.warehouse.replenishment.ReplenishmentTaskService
import org.pih.warehouse.shipping.Shipment

@Transactional
class PutawayService implements EventPublisher  {

    UserService userService
    InventoryService inventoryService
    ProductAvailabilityService productAvailabilityService
    GrailsApplication grailsApplication
    OrderIdentifierService orderIdentifierService
    OrderEventManager orderEventManager
    OrderService orderService

    @Value('${openboxes.receiving.createReceivingLocation.enabled:true}')
    Boolean dynamicReceivingBinsEnabled

    // Looked up on use, not injected: injecting it closes a bean cycle (stockMovementHistoryProvider -> putawayService
    // -> replenishmentTaskService -> picklistService -> stockMovementService -> stockMovementHistoryProvider)
    private ReplenishmentTaskService getReplenishmentTaskService() {
        return grailsApplication.mainContext.getBean(ReplenishmentTaskService)
    }

    Putaway getPutaway(String id) {
        Order putawayOrder = Order.get(id)
        return Putaway.createFromOrder(putawayOrder)
    }

    void generatePutaways(Location location, User putawayAssignee) {
        List<PutawayItem> putawayCandidates = getPutawayCandidates(location)
        for (PutawayItem putawayCandidate in putawayCandidates) {
            // Ignore putaway candidates that already have a putaway order associated with it
            if (!putawayCandidate.id) {
                log.info "Attempting to generate putaway for putaway candidate ..." + new JSONObject(putawayCandidate?.toJson()).toString(4)

                // Keep a preset destination (staged replenishment goes to the bin it refills), otherwise get the next
                // available putaway location based on criteria (available vs unavailable, volume, weight, etc)
                Location putawayLocation = putawayCandidate.putawayLocation ?:
                        getNextAvailablePutawayLocation(location, putawayCandidate.product)
                if (!putawayLocation) {
                    log.warn("No available putaway location for ${putawayCandidate?.product?.productCode}, lotNumber: ${putawayCandidate?.inventoryItem?.lotNumber?:'Default'}, currentLocation: ${putawayCandidate.currentFacility}.${putawayCandidate?.currentLocation}, quantity=${putawayCandidate.quantity}")
                    continue
                }

                // Create a new putaway order for the putaway candidate
                Putaway putaway = new Putaway()
                putaway.origin = location
                putaway.destination = location
                putaway.putawayDate = new Date()
                putaway.putawayStatus = PutawayStatus.PENDING
                putaway.orderedBy = putawayAssignee
                putawayCandidate.putawayLocation = putawayLocation
                putaway.putawayItems.add(putawayCandidate)
                savePutaway(putaway)
            }
        }
    }

    def getPutawayUsers(Location location) {
        List<User> users = userService.findUsersByRoleType(RoleType.ROLE_PUTAWAY)
        if (!users) {
            String usernameOrId = grailsApplication.config.openboxes.jobs.automaticPutawayGenerationJob.defaultPutawayAssignee
            User user = User.findByIdOrUsername(usernameOrId, usernameOrId)
            users = [user]
        }
        return users
    }

    def getNextAvailablePutawayLocation(Location location, Product product) {
        def availableLocations

        InventoryLevel inventoryLevel = InventoryLevel.findByProductAndInventory(product, location.inventory)
        if (location.supports(ActivityCode.DYNAMIC_SLOTTING)) {
            // If inventory level specifies a putaway zone, assign a putaway location within that zone
            if (inventoryLevel?.preferredBinLocation && inventoryLevel?.preferredBinLocation?.isZoneLocation()) {
                availableLocations = getAvailablePutawayLocations(location, inventoryLevel?.preferredBinLocation)
            }
            // Assign a static putaway location has been specified
            else if (inventoryLevel?.preferredBinLocation && inventoryLevel?.preferredBinLocation?.isInternalLocation()) {
               availableLocations = [inventoryLevel?.preferredBinLocation]
            }
            // Otherwise assign any available putaway location
            else {
                availableLocations = getAvailablePutawayLocations(location, null)
            }
        }
        else if (location.supports(ActivityCode.STATIC_SLOTTING)) {
            if (inventoryLevel?.preferredBinLocation && inventoryLevel?.preferredBinLocation?.isInternalLocation()) {
               availableLocations = [inventoryLevel?.preferredBinLocation]
            }
        }
        else {
            availableLocations = getAvailablePutawayLocations(location, null)
        }
        return availableLocations ? availableLocations[0] : null
    }

    def getAvailablePutawayLocations(Location location, Location zone = null) {
        return getAvailableLocations(location, zone, [ActivityCode.PUTAWAY_STOCK])
    }

    def getAvailableLocations(Location location, Location zone = null, List activityCodes) {

        def unavailableLocations = ProductAvailability.createCriteria().list {
            projections {
                property("binLocation")
            }
            eq("location", location)
            gt("quantityOnHand", 0)
        }

        // Unfortunately, we cannot do filter by supported activity in the query because of a bug with Hibernate
        unavailableLocations = unavailableLocations.findAll {it && it.supports(ActivityCode.PUTAWAY_STRATEGY_SINGLE_LPN) }

        // Get all active internal locations within the given facility and zone (if provided)
        def internalLocations = Location.createCriteria().list {
            eq("active", Boolean.TRUE)
            eq("parentLocation", location)
            locationType {
                'in'("locationTypeCode", [LocationTypeCode.INTERNAL, LocationTypeCode.BIN_LOCATION])
            }
            if (zone) {
                eq("zone", zone)
            }
            locationType {
                order("sortOrder", "desc")
            }
            order("sortOrder","desc")
            order("name","asc")
        }

        // Get all available locations (with any of the given activity codes) that do not have a hold on them
        def supportedLocations = internalLocations.findAll { Location it ->
            it.supportsAny((ActivityCode[]) activityCodes.toArray())
        }

        // Get all putaway locations that have already been assigned in other putaway orders
        def pendingPutawayLocations = getPendingItems(location)?.collect { it.putawayLocation }?.findAll { it && it.supports(ActivityCode.PUTAWAY_STRATEGY_SINGLE_LPN) }

        // Return all putaway locations that are not already in use
        def availableLocations = supportedLocations - unavailableLocations - pendingPutawayLocations

        return availableLocations
    }

    List<PutawayItem> getPutawayCandidates(Location location) {
        List<PutawayItem> putawayItems = getReadyPutawayItems(location)

        List<PutawayItem> pendingPutawayItems = getPendingItems(location)

        putawayItems.removeAll { PutawayItem item ->
            pendingPutawayItems.find {
                item.currentLocation?.id == it.currentLocation?.id && item.inventoryItem?.id == it.inventoryItem?.id &&
                        item.product?.id == it.product?.id &&
                        // A preset destination (staged replenishment) tells apart stock of one lane going to other bins
                        (!item.putawayLocation || item.putawayLocation.id == it.putawayLocation?.id)
            }
        }

        putawayItems.addAll(pendingPutawayItems)

        return sortByCategoryAndProduct(putawayItems)
    }

    // Mobile only, so adopting putaway tasks here cannot regress the web putaway workflow
    List<PutawayItem> getPutawayCandidatesExcludingOpenTasks(Location location) {
        return mergeCandidatesWithOpenTasks(getReadyPutawayItems(location), getOpenPutawayTasks(location))
    }

    private List<PutawayItem> getReadyPutawayItems(Location location) {
        List binLocationEntries = productAvailabilityService.getAvailableQuantityOnHandByBinLocation(location)
        Map<String, List<Map>> stagedForPutaway = getReplenishmentTaskService().getStagedForPutaway(location)
                .groupBy { Map staged -> "${staged.stagingLocation.id}:${staged.inventoryItem.id}".toString() }

        return binLocationEntries.inject([], { putawayItems, binLocationEntry ->
            if (binLocationEntry.binLocation?.supports(ActivityCode.RECEIVE_STOCK)) {
                InventoryLevel inventoryLevel = InventoryLevel.findByProductAndInventory(binLocationEntry.product, location.inventory)

                return putawayItems + new PutawayItem(
                        putawayStatus: PutawayStatus.READY,
                        product: binLocationEntry.product,
                        inventoryItem: binLocationEntry.inventoryItem,
                        inventoryLevel: inventoryLevel,
                        currentLocation: binLocationEntry.binLocation,
                        currentFacility: location,
                        putawayFacility: null,
                        putawayLocation: null,
                        availableItems: [],
                        quantity: binLocationEntry.quantity,
                )
            }
            if (binLocationEntry.binLocation?.supports(ActivityCode.STAGING_LOCATION)
                    && binLocationEntry.binLocation?.supports(ActivityCode.BIN_REPLENISHMENT)) {
                String key = "${binLocationEntry.binLocation.id}:${binLocationEntry.inventoryItem?.id}".toString()
                return putawayItems + getStagedReplenishmentItems(location, binLocationEntry, stagedForPutaway[key] ?: [])
            }

            return putawayItems
        }) as List<PutawayItem>
    }

    /**
     * Stock of a bin replenishment staging lane, one item per bin it was staged for, with that bin preset as the
     * putaway location. Each takes what its tasks still have to put away, as far as the lane holds it; stock left in
     * the lane that no task accounts for is offered without a destination.
     */
    private List<PutawayItem> getStagedReplenishmentItems(Location location, Map binLocationEntry, List<Map> stagedEntries) {
        List<PutawayItem> items = []
        BigDecimal remaining = (binLocationEntry.quantity ?: 0) as BigDecimal
        stagedEntries.each { Map staged ->
            BigDecimal quantity = [remaining, staged.quantity as BigDecimal].min()
            if (quantity <= 0) {
                return
            }
            remaining -= quantity
            Location destination = staged.destinationLocation as Location
            // The location level inventory level of the bin being refilled (its min/max), not the facility level one
            InventoryLevel inventoryLevel = InventoryLevel.findByProductAndInventoryAndInternalLocation(
                    binLocationEntry.product, location.inventory, destination)
            items << createStagedPutawayItem(location, binLocationEntry, destination, inventoryLevel, quantity)
        }
        if (remaining > 0) {
            items << createStagedPutawayItem(location, binLocationEntry, null, null, remaining)
        }
        return items
    }

    private static PutawayItem createStagedPutawayItem(Location location, Map binLocationEntry, Location destination,
                                                       InventoryLevel inventoryLevel, BigDecimal quantity) {
        return new PutawayItem(
                putawayStatus: PutawayStatus.READY,
                product: binLocationEntry.product,
                inventoryItem: binLocationEntry.inventoryItem,
                inventoryLevel: inventoryLevel,
                currentLocation: binLocationEntry.binLocation,
                currentFacility: location,
                putawayFacility: destination ? location : null,
                putawayLocation: destination,
                availableItems: [],
                quantity: quantity,
        )
    }

    // Deliberately the same status set the sortation flow filters on, so the two features cannot disagree
    private List<PutawayTask> getOpenPutawayTasks(Location facility) {
        return PutawayTask.createCriteria().list {
            eq("facility", facility)
            'in'("status", PutawayTaskStatus.toSet(StatusCategory.OPEN))
        } as List<PutawayTask>
    }

    // Quantity already covered by an open task is subtracted, so a partially tasked bin still offers its remainder
    // Tasked quantity is taken first from the item going to the task's destination (a staged replenishment lane has
    // one item per bin), then from the other items of the same bin, lot and product
    private List<PutawayItem> mergeCandidatesWithOpenTasks(List<PutawayItem> readyItems, List<PutawayTask> openTasks) {
        Map<String, List<PutawayItem>> itemsByKey = readyItems.groupBy {
            candidateKey(it.currentLocation, it.inventoryItem, it.product)
        }
        openTasks.each { PutawayTask task ->
            List<PutawayItem> items = itemsByKey[candidateKey(task.location, task.inventoryItem, task.product)] ?: []
            BigDecimal taskedQuantity = task.quantity ?: 0.0G
            List<PutawayItem> sameDestinationFirst = items.sort(false) { PutawayItem item ->
                item.putawayLocation && item.putawayLocation.id == task.destination?.id ? 0 : 1
            }
            sameDestinationFirst.each { PutawayItem item ->
                BigDecimal taken = [taskedQuantity, item.quantity].min()
                if (taken > 0) {
                    item.quantity -= taken
                    taskedQuantity -= taken
                }
            }
        }

        List<PutawayItem> putawayItems = readyItems.findAll { it.quantity > 0 }
        putawayItems.addAll(openTasks.collect { PutawayItem.createFromOrderItem(it.putawayOrderItem) })

        return sortByCategoryAndProduct(putawayItems)
    }

    private static List<PutawayItem> sortByCategoryAndProduct(List<PutawayItem> putawayItems) {
        return putawayItems.sort { a, b ->
            a.product?.category?.name <=> b.product?.category?.name ?:
                    a.product?.name <=> b.product?.name
        }
    }

    private static String candidateKey(Location binLocation, InventoryItem inventoryItem, Product product) {
        return "${binLocation?.id}:${inventoryItem?.id}:${product?.id}"
    }

    List<PutawayItem> getPendingItems(Location location) {
        List<Order> orders = Order.createCriteria().list {
            setResultTransformer(CriteriaSpecification.DISTINCT_ROOT_ENTITY)
            and {
                eq("origin", location)
                eq("orderType", OrderType.findByCode(Constants.PUTAWAY_ORDER))
            }
            createAlias("origin", "o")
            createAlias("picklist", "p", JoinType.LEFT_OUTER_JOIN)
            createAlias("orderItems", "oi", JoinType.LEFT_OUTER_JOIN)
            createAlias("oi.product", "oip", JoinType.LEFT_OUTER_JOIN)
            createAlias("oi.inventoryItem", "ii",JoinType.LEFT_OUTER_JOIN)
            createAlias("oi.recipient", "oir", JoinType.LEFT_OUTER_JOIN)
            createAlias("oip.category", "oipc", JoinType.LEFT_OUTER_JOIN)
            createAlias("oip.synonyms", "oips",JoinType.LEFT_OUTER_JOIN)
            createAlias("oi.originBinLocation", "oibl", JoinType.LEFT_OUTER_JOIN)
            createAlias("oi.destinationBinLocation", "oidl", JoinType.LEFT_OUTER_JOIN)
            createAlias("oi.orderItems", "oioi", JoinType.LEFT_OUTER_JOIN)
        }

        // Filter out items before creating putaways
        List<OrderItem> filteredItems = orders*.orderItems.flatten().findAll { OrderItem it ->
            !it.parentOrderItem && (
                    it.orderItemStatusCode == OrderItemStatusCode.PENDING || (
                            it.orderItemStatusCode == OrderItemStatusCode.CANCELED && it.orderItems?.any {
                                item -> item.orderItemStatusCode == OrderItemStatusCode.PENDING
                            })

            )}

        return filteredItems.collect { PutawayItem.createFromOrderItem(it) }
    }

    /**
     * Returns all putaway orders originating from the given shipment.
     */
    Collection<Order> getPutawayOrders(Shipment shipment) {
        if (!shipment) {
            return []
        }

        // Because we don't have a formal relationship between putaway order and receipt, if we are not creating
        // designated receiving/putaway bins, we can't establish a unique mapping between the receipt and its putaway.
        if (!dynamicReceivingBinsEnabled) {
            return []
        }

        // A shipment can be received multiple times into multiple receiving bins, or multiple times into the same
        // receiving bin, so check each receipt and collect to a unique set of putaways.
        Set<Order> putaways = []
        for (Receipt receipt in (shipment.receipts as SortedSet<Receipt>)) {
            putaways.addAll(getPutawayOrders(receipt))
        }
        return putaways
    }

    /**
     * Returns all putaway orders originating from the given receipt.
     */
    Collection<Order> getPutawayOrders(Receipt receipt) {
        // TODO: This is an imperfect solution. We should model this relationship between receipt and putaways more
        //       concretely in the database, likely via a OrderItem (ie putaway item) <-> ReceiptItem relationship.
        Set<Order> putawayOrders = []
        for (ReceiptItem receiptItem in receipt.receiptItems) {
            // If the item was directly received to a non-receiving bin, there won't be any putaway orders.
            Location receiptBinLocation = receiptItem.binLocation
            if (!receiptBinLocation?.supports(ActivityCode.PUTAWAY_STOCK)) {
                continue
            }

            /*
             * If a location is not using direct putaways, a receipt is made into a newly created receiving bin.
             * The putaway(s) of that receipt are putaway orders originating from that same receiving bin. Because we
             * don't have a direct relationship between a receipt and a putaway, we link the two by relying on the fact
             * that they operate on the same receiving bin location(s).
             *
             * Because we are generating new receiving bins for each receipt, we should be able to assume that the
             * receiving bin does not get used for anything other than the initial receipt and its putaways. However,
             * we don't strictly block users from using receiving bins as the origin for other stock movements, so
             * we need to make sure to specifically filter for only the orders that are putaways.
             */
            List<Order> putawaysForReceipt = OrderItem.createCriteria().listDistinct {
                projections {
                    property "order"
                }
                eq("inventoryItem", receiptItem.inventoryItem)
                eq("originBinLocation", receiptItem.binLocation)
                order {
                    orderType {
                        eq("code", Constants.PUTAWAY_ORDER)
                    }
                }
            } as List<Order>
            putawayOrders.addAll(putawaysForReceipt)
        }

        return putawayOrders
    }

    List<Putaway> getPendingPutawayOrders(Product product, List<Location> destinationBinLocations, Location origin) {
        OrderType putawayOrderType = OrderType.findByCode(Constants.PUTAWAY_ORDER)

        List<OrderStatus> statusesBelowCompleted = OrderStatus.listPending()
        List<OrderItemStatusCode> orderItemStatusCodes = OrderItemStatusCode.listPending()

        List<Order> orders = OrderItem.createCriteria().list {
            projections {
                distinct "order"
            }
            eq("product", product)
            'in'("destinationBinLocation", destinationBinLocations)
            'in'("orderItemStatusCode", orderItemStatusCodes)
            order {
                eq("origin", origin)
                eq("orderType", putawayOrderType)
                'in'("status", statusesBelowCompleted)
            }
        } as List<OrderItem>
        return orders?.collect { Putaway.createFromOrder(it)} ?: []
    }

    void processSplitItems(Putaway putaway) {

        putaway.putawayItems.toArray().each { PutawayItem oldPutawayItem ->

            if (oldPutawayItem.splitItems) {

                // Iterate over split items and create new putaway items for them
                // NOTE: The only fields we change from the original are the putaway bin and quantity.
                oldPutawayItem.splitItems.each { PutawayItem splitPutawayItem ->
                    PutawayItem newPutawayItem = new PutawayItem()
                    BeanUtils.copyProperties(newPutawayItem, oldPutawayItem)
                    newPutawayItem.quantity = splitPutawayItem.quantity
                    newPutawayItem.putawayFacility = splitPutawayItem.putawayFacility
                    newPutawayItem.putawayLocation = splitPutawayItem.putawayLocation
                    putaway.putawayItems.add(newPutawayItem)
                }

                // Remove the original putaway item since it was replaced with the above
                putaway.putawayItems.remove(oldPutawayItem)
            }

        }
    }


    /**
     * Refuses a putaway of staged replenishment stock into any bin but the one it was staged for (or lost and found),
     * beyond the lane's surplus, split parts included; see ReplenishmentTaskService.validatePutawayDestination. The
     * quantities going from one lane and lot into one bin are checked together. Checked on completion, and when a
     * putaway is created or changed through the API, as one into another bin could never be completed.
     */
    void validateReplenishmentDestinations(Putaway putaway) {
        Map<List<String>, Map> moves = [:]
        putaway.putawayItems.each { PutawayItem putawayItem ->
            Location from = putawayItem.currentLocation
            if (!from?.supports(ActivityCode.BIN_REPLENISHMENT) || putawayItem.putawayStatus == PutawayStatus.CANCELED) {
                return
            }
            List<PutawayItem> parts = putawayItem.splitItems ?: [putawayItem]
            parts.findAll { it.putawayLocation }.each { PutawayItem part ->
                List<String> key = [from.id, putawayItem.inventoryItem?.id, part.putawayLocation.id]
                Map move = moves[key] ?: (moves[key] = [
                        facility   : putaway.origin ?: putawayItem.currentFacility,
                        from       : from,
                        lot        : putawayItem.inventoryItem,
                        destination: part.putawayLocation,
                        quantity   : 0.0G,
                ])
                move.quantity = (move.quantity as BigDecimal) + ((part.quantity ?: 0) as BigDecimal)
            }
        }
        moves.values().each { Map move ->
            getReplenishmentTaskService().validatePutawayDestination(move.facility as Location, move.from as Location,
                    move.lot as InventoryItem, move.destination as Location, move.quantity as BigDecimal)
        }
    }

    Order completePutaway(Putaway putaway) {
        validatePutaway(putaway)
        validateReplenishmentDestinations(putaway)

        // Save the putaway as a transfer order
        Order order = savePutaway(putaway)

        // Need to process the split items
        processSplitItems(putaway)

        putaway.putawayItems.each { PutawayItem putawayItem ->
            TransferStockCommand command = new TransferStockCommand()
            command.location = putawayItem.currentFacility
            command.binLocation = putawayItem.currentLocation
            command.inventoryItem = putawayItem.inventoryItem
            command.quantity = putawayItem.quantity
            command.otherLocation = putawayItem.putawayFacility
            command.otherBinLocation = putawayItem.putawayLocation
            command.order = order
            command.transferOut = Boolean.TRUE
            command.disableRefresh = Boolean.TRUE
            inventoryService.transferStock(command)
        }

        createPutawayEvent(order, putaway)

        if (putaway.putawayItems.any { it.currentLocation?.supports(ActivityCode.BIN_REPLENISHMENT) }) {
            getReplenishmentTaskService().completeStagedOrders(putaway.origin)
        }

        grailsApplication.mainContext.publishEvent(new PutawayCompletedEvent(putaway))

        return order
    }

    /**
     * Create a putaway event and log its occurrence.
     */
    private void createPutawayEvent(Order order, Putaway putaway) {
        EventCode eventCode = !dynamicReceivingBinsEnabled || isFinalPutaway(order, putaway) ?
                EventCode.PUTAWAY :
                EventCode.PARTIALLY_PUTAWAY

        orderEventManager.createPutawayEvent(order, putaway, eventCode)
    }

    /**
     * Returns true if after the given putaway is completed, all receipts of the original inbound will have
     * been put away.
     */
    private boolean isFinalPutaway(Order order, Putaway putaway) {
        // TODO: We currently do not have a distinction between partial and final putaways. This will need to be
        //       implemented once we get a better sense of the requirements and can design a more long term solution.
        // 1) Fetch all completed receipts whose destination receiving bin is the same as the bin the putaway is originating from
        // 2) Fetch all completed putaways matching each of the receipts
        // 3) Do a diff between the quantity in the receipts and their matching putaways
        // 4) If there is no remaining quantity after factoring in this putaway, this is the final putaway
        return true
    }

    Order savePutaway(Putaway putaway) {

        Order order = Order.get(putaway.id)
        if (!order) {
            order = new Order()
        }

        OrderType orderType = OrderType.findByCode(Constants.PUTAWAY_ORDER)
        order.orderType = orderType
        order.status = OrderStatus.valueOf(putaway.putawayStatus.toString())
        if (!order.orderNumber) {
            order.orderNumber = "P-${putaway.putawayNumber ?: orderIdentifierService.generate(order)}"
        }
        order.orderedBy = putaway.orderedBy
        order.dateOrdered = new Date()
        order.origin = putaway.origin
        order.destination = putaway.destination

        // Set auditing data on completion
        if (putaway.putawayStatus == PutawayStatus.COMPLETED) {
            order.completedBy = putaway.putawayAssignee
            order.dateCompleted = new Date()
        }

        // Generate name
        order.name = order.generateName()

        putaway.putawayItems.toArray().each { PutawayItem putawayItem ->

            OrderItem orderItem
            if (putawayItem.id) {
                orderItem = order.orderItems?.find { it.id == putawayItem.id }
            }

            if (!orderItem) {
                orderItem = new OrderItem()
                order.addToOrderItems(orderItem)
            }

            orderItem = updateOrderItem(putawayItem, orderItem)

            putawayItem.splitItems.each { PutawayItem splitItem ->
                OrderItem childOrderItem
                if (splitItem.id) {
                    childOrderItem = order.orderItems?.find { it.id == splitItem.id }
                }

                if (!childOrderItem && !splitItem.delete) {
                    childOrderItem = new OrderItem()
                    order.addToOrderItems(childOrderItem)
                }

                if (childOrderItem && splitItem.delete) {
                    orderItem.removeFromOrderItems(childOrderItem)
                    order.removeFromOrderItems(childOrderItem)

                    childOrderItem.delete()
                } else if (childOrderItem) {
                    childOrderItem = updateOrderItem(splitItem, childOrderItem)
                    childOrderItem.parentOrderItem = orderItem
                    orderItem.addToOrderItems(childOrderItem)
                }
            }
        }

        order.save(flush: true, failOnError: true)
        return order
    }

    void deletePutawayItem(String id) {
        OrderItem orderItem = OrderItem.get(id)
        if (!orderItem) {
            throw new IllegalArgumentException("No putaway item found with ID ${id}")
        }

        def splitItems = orderItem.orderItems?.toArray()

        splitItems?.each { OrderItem item ->
            orderItem.removeFromOrderItems(item)
            item.order.removeFromOrderItems(item)
            item.delete()
        }

        orderItem.order.removeFromOrderItems(orderItem)
        orderItem.delete()
    }

    OrderItem updateOrderItem(PutawayItem putawayItem, OrderItem orderItem) {
        OrderItemStatusCode orderItemStatusCode =
                !putawayItem?.splitItems?.empty ? OrderItemStatusCode.CANCELED :
                        putawayItem.putawayStatus == PutawayStatus.COMPLETED ? OrderItemStatusCode.COMPLETED :
                                putawayItem.putawayStatus == PutawayStatus.CANCELED ? OrderItemStatusCode.CANCELED : OrderItemStatusCode.PENDING

        orderItem.orderItemStatusCode = orderItemStatusCode
        orderItem.product = putawayItem.product
        orderItem.inventoryItem = putawayItem.inventoryItem
        orderItem.quantity = putawayItem.quantity
        orderItem.recipient = putawayItem.recipient
        orderItem.originBinLocation = putawayItem.currentLocation
        orderItem.destinationBinLocation = putawayItem.putawayLocation
        orderItem.containerLocation = putawayItem.containerLocation
        orderItem.receipt = putawayItem.receipt
        orderItem.receiptItem = putawayItem.receiptItem
        orderItem.description = putawayItem.comment
        return orderItem
    }

    void validatePutaway(Putaway putaway) {
        putaway.putawayItems.toArray().each { PutawayItem putawayItem ->
            validatePutawayItem(putawayItem)
        }
    }


    void validatePutawayItem(PutawayItem putawayItem) {
        if (putawayItem.putawayLocation?.isNegativeInventoryFallbackLocation()) {
            throw new IllegalArgumentException("Cannot putaway into the inventory shortfall location " +
                    "${putawayItem.putawayLocation?.name}. Assign the product a real bin instead.")
        }

        // Mobile validation for scanned putaway location
        // TODO: add a config property around this part instead checking if the scannedPutawayLocation != null
        if (putawayItem.scannedPutawayLocation != null) {
            Location scannedPutawayLocation =
                    Location.findByNameOrLocationNumber(putawayItem.scannedPutawayLocation, putawayItem.scannedPutawayLocation)

            if (scannedPutawayLocation != putawayItem.putawayLocation) {
                throw new IllegalArgumentException("Expected putaway location ${putawayItem.putawayLocation?.locationNumber} " +
                        "does not match ${putawayItem?.scannedPutawayLocation}")
            }
        }

        def quantity = putawayItem.quantity

        if (putawayItem.splitItems) {
            quantity = putawayItem.splitItems.sum { it.quantity }
        }

        validateQuantityAvailable(putawayItem.currentFacility, putawayItem.currentLocation, putawayItem.inventoryItem, quantity)
    }


    void validateQuantityAvailable(Location facility, Location internalLocation, InventoryItem inventoryItem, BigDecimal quantity) {

        if (!facility) {
            throw new IllegalArgumentException("Facility is required")
        }

        Integer quantityAvailable = productAvailabilityService.getQuantityOnHandInBinLocation(inventoryItem, internalLocation)
        log.info "Quantity: ${quantity} vs ${quantityAvailable}"

        if (quantityAvailable < 0) {
            throw new IllegalStateException("The inventory item is no longer available at the specified facility ${facility} and bin ${internalLocation} ")
        }

        if (quantity > quantityAvailable) {
            throw new IllegalStateException("Quantity available ${quantityAvailable} is less than quantity to putaway ${quantity} for product ${inventoryItem.product.productCode} ${inventoryItem.product.name}")
        }

    }

    @Publisher('putaway.rollback')
    Putaway rollbackPutaway(Putaway putaway) {

        Order order = Order.get(putaway.id)
        if (!order) {
            throw new ObjectNotFoundException(putaway.id, "Putaway ${putaway.id} not found")
        }

        log.info "Rollback putaway " + putaway.id + " with status: ${order.status}"
        rollbackOrder(order)

        // Returned only so that we have a payload for the event
        return putaway
    }

    void rollbackAndDelete(Putaway putaway) {
        Order order = Order.get(putaway.id)
        if (!order) {
            throw new ObjectNotFoundException(putaway.id, "Putaway ${putaway.id} not found")
        }

        log.info "Rollback and delete putaway " + putaway.id + " with status: ${order.status}"
        // If exists, delete the transaction and reset status of putaway
        rollbackOrder(order)
        orderService.deleteOrder(order)
    }

    void rollbackOrder(Order order) {
        if (order.status in [OrderStatus.APPROVED, OrderStatus.PLACED, OrderStatus.COMPLETED, OrderStatus.CANCELED]) {

            // Get transaction
            List<Transaction> transactions = Transaction.where {
                order == order
            }.list()

            log.info "Rolling back ${transactions.size()} transactions"

            if (transactions) {
                for (Transaction transaction : transactions) {
                    if (transaction.localTransfer) {
                        transaction.localTransfer.delete()
                    }
                    transaction.delete()
                }
            }

            def allItems = order.orderItems.toList()
            def itemsToKeep = allItems.findAll { it.parentOrderItem == null }
            def itemsToDelete = allItems.findAll { it.parentOrderItem != null }

            itemsToDelete.toList().each { item ->
                def parent = item.parentOrderItem
                if (parent) {
                    parent.removeFromOrderItems(item)
                    item.parentOrderItem = null
                }
                order.removeFromOrderItems(item)
                item.delete(flush: false)
            }

            itemsToKeep.each { item ->
                item.orderItemStatusCode = OrderItemStatusCode.PENDING
                item.discrepancyReasonCode = null
            }

            order.status = OrderStatus.PENDING
            order.completedBy = null
            order.dateCompleted = null
            order.approvedBy = null
            order.dateApproved = null
            order.save(flush:true)
        }
    }
}
