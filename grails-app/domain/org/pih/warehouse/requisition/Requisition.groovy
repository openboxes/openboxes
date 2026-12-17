/**
 * Copyright (c) 2012 Partners In Health.  All rights reserved.
 * The use and distribution terms for this software are covered by the
 * Eclipse Public License 1.0 (http://opensource.org/licenses/eclipse-1.0.php)
 * which can be found in the file epl-v10.html at the root of this distribution.
 * By using this software in any fashion, you are agreeing to be bound by
 * the terms of this license.
 * You must not remove this notice, or any other, from this software.
 * */
package org.pih.warehouse.requisition

import grails.util.Holders
import org.pih.warehouse.allocation.AllocationSourceStrategy
import org.pih.warehouse.allocation.AutomaticAllocationEvent
import org.pih.warehouse.core.Constants
import org.pih.warehouse.core.DeliveryTypeCode
import org.pih.warehouse.core.WebhookEventType
import org.pih.warehouse.core.OrderTypeCode
import org.pih.warehouse.core.RequisitionEvent
import org.pih.warehouse.inboundSortation.DemandTypeCode
import org.pih.warehouse.picklist.Picklist
import org.pih.warehouse.shipping.Shipment
import org.pih.warehouse.auth.AuthService
import org.pih.warehouse.core.ActivityCode
import org.pih.warehouse.core.Comment
import org.pih.warehouse.core.Event
import org.pih.warehouse.core.Location
import org.pih.warehouse.core.Person
import org.pih.warehouse.core.ReferenceDocument
import org.pih.warehouse.core.User
import org.pih.warehouse.core.history.EventLog
import org.pih.warehouse.core.history.EventLogCode
import org.pih.warehouse.core.history.Historizable
import org.pih.warehouse.fulfillment.Fulfillment
import org.pih.warehouse.inventory.Transaction
import org.pih.warehouse.product.Product

import java.time.Instant

class Requisition implements Comparable<Requisition>, Serializable, Historizable {

    def publishAutomaticAllocationEvent() {
        Holders.grailsApplication.mainContext.publishEvent(new AutomaticAllocationEvent(this.id))
    }

    def sendRequisitionEvent(WebhookEventType eventType) {
        Holders.grailsApplication.mainContext.publishEvent(new RequisitionEvent(this.id, eventType))
    }

    def beforeInsert() {
        createdBy = AuthService.currentUser
        updatedBy = AuthService.currentUser

        // The very first status assignment has no persisted old status to compare against -
        // RequisitionStatusChangedEventService records this as a forward transition from null
        // (see RequisitionEventManager#recordStatusChange). Guarded on status being
        // set at all, since a null-to-null "transition" isn't a real one.
        if (status) {
            publishStatusChangedEvent(null, status)
        }
    }

    def beforeUpdate() {
        updatedBy = AuthService.currentUser

        // requisition.status is the one field whose changes drive the requisition lifecycle timeline (see
        // RequisitionEventManager#recordStatusChange, invoked from RequisitionStatusChangedEventService).
        // isDirty already means "differs from the persisted value", so no extra equality check is needed.
        if (isDirty('status')) {
            publishStatusChangedEvent(getPersistentValue('status'), status)
        }
    }

    def publishStatusChangedEvent(RequisitionStatus oldStatus, RequisitionStatus newStatus) {
        Holders.grailsApplication.mainContext.publishEvent(new RequisitionStatusChangedEvent(this, oldStatus, newStatus))
    }

    def afterInsert() {
        publishAutomaticAllocationEvent()
        sendRequisitionEvent(WebhookEventType.REQUISITION_CREATED)
    }

    String id
    String name
    String description         // a user-defined, searchable name for the order
    String requestNumber     // an auto-generated reference number

    // Dates
    Date dateRequested = new Date()
    Date dateReviewed
    Date dateVerified
    Date dateChecked
    Date dateDelivered
    Date dateIssued
    Date dateReceived
    Date dateDeliveryRequested

    Date requestedDeliveryDate = new Date()

    // Frequency - for stock requisitions we should know how often (monthly, weekly, daily)

    // Requisition type, status, and commodity class
    RequisitionType type
    RequisitionSourceType sourceType // temporary sourceType field for ELECTRONIC and PAPER types
    RequisitionStatus status
    CommodityClass commodityClass
    Requisition requisitionTemplate
    RequisitionItemSortByCode sortByCode

    // where stock is originating from
    Location origin

    // where stock is being issued to
    Location destination

    // Person who submitted the initial requisition paper form
    Person requestedBy

    // Person who reviewed the requisition
    Person reviewedBy

    // Pharmacist who verified the requisition before it was issued
    Person verifiedBy

    // Person who reviewed the requisition
    Person checkedBy

    // Pharmacist or nurse who signed for the issued stock
    Person deliveredBy

    // Pharmacist or nurse who signed for the issued stock
    Person issuedBy

    // Pharmacist or nurse who signed for the issued stock
    Person receivedBy

    // Intended recipient
    Person recipient

    // Intended recipient program
    String recipientProgram

    // Stock requisitions will need to be handled through a template version of a requisition
    Boolean isTemplate = false
    Boolean isPublished = false
    Date datePublished

    // Not used yet
    Date dateValidFrom
    Date dateValidTo

    Fulfillment fulfillment

    // Audit fields
    Date dateCreated
    Date lastUpdated
    User createdBy
    User updatedBy
    String monthRequested

    Integer replenishmentPeriod = 0
    ReplenishmentTypeCode replenishmentTypeCode = ReplenishmentTypeCode.PUSH

    Integer statusSortOrder

    // Request approval fields
    Person approvedBy
    Person rejectedBy
    Date dateApproved
    Date dateRejected
    Boolean approvalRequired
    // Temporary until we add the original order associated with this request
    OrderTypeCode orderTypeCode

    // Fulfillment properties
    Integer priority = 0
    DeliveryTypeCode deliveryTypeCode = DeliveryTypeCode.DEFAULT
    Integer deliveryTypePriority

    // for controlling partial allocation and issuance
    Boolean autoAllocationRequested
    // set when a person stops automatic allocation retries; see isAutoAllocationPaused()
    Boolean autoAllocationPausedManually
    Boolean partialAllocationAllowed
    Boolean partialIssuanceAllowed
    Boolean autoIssuanceRequested

    Boolean negativeAllocationAllowed = Boolean.FALSE

    FulfillmentPolicy fulfillmentPolicy

    AllocationSourceStrategy allocationSourceStrategy

    // Removed comments, documents, events for the time being.
    static transients = [
            "sortedStocklistItems",
            "requisitionItemsByDateCreated",
            "requisitionItemsByOrderIndex",
            "requisitionItemsByCategory",
            "shipment",
            "totalCost",
            "recentComment",
            "mostRecentEvent",
            "allocationAttemptCount",
            "maxAutoAllocationAttempts",
            "allocationAttemptCapReached",
            "autoAllocationPaused",
            "issuanceAttemptCount",
            "mostRecentErrorMessage",
            "inErrorState",
            "effectiveFulfillmentPolicy",
    ]
    static hasOne = [picklist: Picklist]
    static hasMany = [
            requisitionItems: RequisitionItem,
            transactions: Transaction,
            shipments: Shipment,
            comments: Comment,
            events: Event,
            approvers: Person,
            eventLogs: EventLog,
    ]
    static mapping = {
        id generator: 'uuid'
        requisitionItems cascade: "all-delete-orphan", sort: "orderIndex", order: 'asc', batchSize: 100

        statusSortOrder formula: RequisitionStatus.getStatusSortOrderFormula()
        monthRequested formula: "date_format(date_requested, '%M %Y')"
        comments joinTable: [name: "requisition_comment", key: "requisition_id"], cascade: "all-delete-orphan"
        events joinTable: [name: "requisition_event", key: "requisition_id"]
        approvers joinTable: [name: "requisition_approvers", key: "requisition_id"]
        eventLogs joinTable: [name: "requisition_event_log", key: "requisition_id", column: "event_log_id"], cascade: "all-delete-orphan"
        deliveryTypeCode enumType: "string"
        deliveryTypePriority formula: DeliveryTypeCode.getPriorityFormula()
        orderTypeCode enumType: "string"
        allocationSourceStrategy enumType: "string"
    }

    static constraints = {
        status(nullable: true)
        type(nullable: true)
        sourceType(nullable: true)
        name(nullable: false, blank: false)
        description(nullable: true)
        requestNumber(nullable: true, maxSize: 255)
        origin(nullable: false)
        destination(nullable: false)
        fulfillment(nullable: true)
        recipient(nullable: true)
        requestedBy(nullable: false)
        reviewedBy(nullable: true)
        verifiedBy(nullable: true)
        checkedBy(nullable: true)
        issuedBy(nullable: true)
        deliveredBy(nullable: true)
        receivedBy(nullable: true)
        picklist(nullable: true)
        dateRequested(nullable: false)
        requestedDeliveryDate(nullable: false)

        // FIXME Even though Grails complains that "derived properties may not be constrained", when you remove the constraint there are validation errors on Requisition
        // OB-3180 Derived properties may not be constrained. Property [monthRequested] of domain class Requisition will not be checked during validation.
        monthRequested(nullable: true)
        dateCreated(nullable: true)
        dateChecked(nullable: true)
        dateReviewed(nullable: true)
        dateVerified(nullable: true)
        dateDelivered(nullable: true)
        dateReceived(nullable: true)
        dateIssued(nullable: true)
        lastUpdated(nullable: true)
        dateValidFrom(nullable: true)
        dateValidTo(nullable: true)
        dateDeliveryRequested(nullable: true)
        createdBy(nullable: true)
        updatedBy(nullable: true)
        recipientProgram(nullable: true)
        commodityClass(nullable: true)
        isTemplate(nullable: true)
        isPublished(nullable: true)
        datePublished(nullable: true)
        requisitionTemplate(nullable: true)
        replenishmentPeriod(nullable: true)
        replenishmentTypeCode(nullable: true)
        sortByCode(nullable: true)
        statusSortOrder(nullable: true)
        approvedBy(nullable: true)
        rejectedBy(nullable: true)
        dateApproved(nullable: true)
        dateRejected(nullable: true)
        approvalRequired(nullable: true)
        deliveryTypeCode(nullable: true)
        deliveryTypePriority(nullable: true)
        orderTypeCode(nullable: true)
        priority(nullable: true)
        autoAllocationRequested(nullable: true)
        autoAllocationPausedManually(nullable: true)
        partialAllocationAllowed(nullable: true)
        partialIssuanceAllowed(nullable: true)
        allocationSourceStrategy(nullable: true)
        autoIssuanceRequested(nullable: true)
        negativeAllocationAllowed(nullable: true)
        fulfillmentPolicy(nullable: true, validator: { value -> value != FulfillmentPolicy.NONE })
    }

    FulfillmentPolicy getEffectiveFulfillmentPolicy() {
        return fulfillmentPolicy ?: FulfillmentPolicy.getDefault()
    }

    Comment getRecentComment() {
        return comments?.sort({ a, b ->
            b.dateCreated <=> a.dateCreated
        })?.find { true }
    }

    def getRequisitionItemCount() {
        return getOriginalRequisitionItems()?.size()
    }


    def calculatePercentageCompleted() {
        def numerator = getCompleteRequisitionItems()?.size() ?: 0
        def denominator = getInitialRequisitionItems()?.size() ?: 1
        if (denominator) {
            return (numerator / denominator) * 100
        } else {
            return 0
        }
    }

    /**
     * @return all requisition items that have been completed (canceled or fulfilled)
     */
    def getCompleteRequisitionItems() {
        return initialRequisitionItems?.findAll { it.isCompleted() }
    }

    /**
     * @return all requisition items that have not been completed
     */
    def getIncompleteRequisitionItems() {
        return initialRequisitionItems?.findAll { !it.isCompleted() }
    }

    /**
     * @return all requisition items that were apart of the original requisition
     */
    def getInitialRequisitionItems() {
        return requisitionItems?.findAll { !it.parentRequisitionItem }
    }

    def getOriginalRequisitionItems() {
        return requisitionItems?.findAll { it.requisitionItemType == RequisitionItemType.ORIGINAL }
    }

    /**
     * @return all requisition items that have been added as substitutions or supplements
     */
    def getAdditionalRequisitionItems() {
        return requisitionItems?.findAll { it.parentRequisitionItem }
    }

    Boolean isWardRequisition() {
        return (type in [RequisitionType.NON_STOCK, RequisitionType.STOCK, RequisitionType.ADHOC])
    }

    Boolean isOpen() {
        return (status in [RequisitionStatus.CREATED, RequisitionStatus.EDITING])
    }

    Boolean isPending() {
        return (status in [RequisitionStatus.CREATED, RequisitionStatus.EDITING, RequisitionStatus.VERIFYING, RequisitionStatus.PICKING, RequisitionStatus.PENDING])
    }

    Boolean isRequested() {
        return (status in [RequisitionStatus.VERIFYING, RequisitionStatus.PICKING, RequisitionStatus.PENDING, RequisitionStatus.ISSUED, RequisitionStatus.RECEIVED])
    }


    /**
     * Sort by sort order, name
     *
     * Sort requisitions by receiving location (alphabetical), requisition type, commodity class (consumables or medications), then date requested, then date created,
     */
    int compareTo(Requisition requisition) {
        return origin <=> requisition.origin ?:
                destination <=> requisition.destination ?:
                        type <=> requisition.type ?:
                                commodityClass <=> requisition.commodityClass ?:
                                        requisition.dateRequested <=> dateRequested ?:
                                                requisition.dateCreated <=> dateCreated
    }

    String toString() {
        return id
    }

    Requisition newInstance() {
        def requisition = new Requisition()
        requisition.origin = origin
        requisition.destination = destination
        requisition.type = type
        requisition.commodityClass = commodityClass
        requisition.requisitionItems = []
        requisitionItems.each {
            def requisitionItem = new RequisitionItem()
            requisitionItem.product = it.product
            requisitionItem.productPackage = it.productPackage
            requisitionItem.quantity = it.quantity
            requisitionItem.orderIndex = it.orderIndex
            requisition.addToRequisitionItems(requisitionItem)
        }

        return requisition
    }

    Boolean isRelatedToMe(Integer userId) {
        return (createdBy?.id == userId || updatedBy?.id == userId)
    }

    /**
     * Returns stocklist items in sorted order. Should only be used in stocklist-related operations.
     * @return
     */
    def getSortedStocklistItems() {

        if (!isTemplate) {
            throw new IllegalStateException("Must only be used with a stocklist")
        }

        return requisitionItems.sort { a, b ->
            a.product?.category?.name <=> b.product?.category?.name ?:
                    a.product?.name <=> b.product?.name ?:
                            a.orderIndex <=> b.orderIndex
        }
    }

    def getRequisitionItemsByDateCreated() {
        return requisitionItems.sort { a, b ->
            a.dateCreated <=> b.dateCreated
        }
    }

    def getRequisitionItemsByOrderIndex() {
        return requisitionItems.sort { a, b ->
            a.orderIndex <=> b.orderIndex
        }
    }

    def getRequisitionItemsByCategory() {
        return requisitionItems.sort { a, b ->
            a.product?.category?.name <=> b.product?.category?.name ?:
                    a.product?.name <=> b.product?.name ?:
                            a.orderIndex <=> b.orderIndex
        }
    }

    /**
     * Return the shipment associated with the requisition.
     *
     * @throws IllegalStateException if there are multiple shipments associated with a requisition (might be supported some day)
     *
     * @return
     */
    Shipment getShipment() {
        Shipment shipment

        if (shipments) {
            if (shipments.size() > 1) {
                throw new IllegalStateException("There are too many shipments associated with requisition ${requestNumber}")
            }
            shipment = shipments.iterator().next()
        }
        return shipment
    }

    /**
     * Return total value of the issued shipment
     *
     * @return
     */
    BigDecimal getTotalCost() {
        def itemsWithPrice = requisitionItems?.findAll { it.product.pricePerUnit }
        return itemsWithPrice.collect { it?.quantity * it?.product?.pricePerUnit }.sum() ?: 0
    }

    BigDecimal getQuantityByProduct(Product product) {
        return requisitionItems?.findAll { it.product == product }?.collect {
            it.quantity
        }?.sum() ?: 0
    }

    Event getMostRecentEvent() {
        if (events?.size() > 0) {
            return events.sort().iterator().next()
        }
        return null
    }

    boolean shouldSendApprovalNotification() {
        if (status == RequisitionStatus.PENDING_APPROVAL) {
            // if submitted for approval, then check if destination (requesting location)
            // has enabled notifications to the approvers (fulfilling location)
            // and should send notification to approvers
            return destination.supports(ActivityCode.ENABLE_FULFILLER_APPROVAL_NOTIFICATIONS)
        } else if ([RequisitionStatus.APPROVED, RequisitionStatus.REJECTED, RequisitionStatus.ISSUED].contains(status)) {
            // if approved or rejected, then check if destination (requesting location)
            // has enabled notifications and should get notification  about approval or rejection
            return destination.supports(ActivityCode.ENABLE_REQUESTOR_APPROVAL_NOTIFICATIONS)
        }

        // If status is not handled above assume it is wrongly triggered and don't send notification
        return false
    }

    boolean isElectronicType() {
        return sourceType == RequisitionSourceType.ELECTRONIC
    }

    boolean isEligibleForAutomaticAllocation() {
        if (status != RequisitionStatus.CREATED) {
            log.info "Requisition ${requestNumber} (${id}) not eligible for automatic allocation: status is ${status}, expected CREATED"
            return false
        }
        if (!autoAllocationRequested) {
            log.info "Requisition ${requestNumber} (${id}) not eligible for automatic allocation: autoAllocationRequested is not set"
            return false
        }
        if (autoAllocationPausedManually) {
            log.info "Requisition ${requestNumber} (${id}) not eligible for automatic allocation: paused manually"
            return false
        }
        if (isAllocationAttemptCapReached()) {
            log.info "Requisition ${requestNumber} (${id}) not eligible for automatic allocation: paused after " +
                    "${allocationAttemptCount} failed attempts (max ${maxAutoAllocationAttempts})"
            return false
        }
        if (!origin?.supports(ActivityCode.AUTOMATIC_ALLOCATION_ENABLED)) {
            log.info "Requisition ${requestNumber} (${id}) not eligible for automatic allocation: origin '${origin?.name}' does not support activity ${ActivityCode.AUTOMATIC_ALLOCATION_ENABLED}"
            return false
        }
        if (!requisitionItems) {
            log.info "Requisition ${requestNumber} (${id}) not eligible for automatic allocation: no Requisition Items configured"
            return false
        }
        return true
    }

    boolean isEligibleForCancellation() {
        return status < RequisitionStatus.PICKING
    }

    /**
     * Message based count of ERROR_OCCURRED "Allocation failed" event logs recorded since the requisition's
     * most recent real transition, used as the allocation-attempt count for the retry cap. Only meaningful
     * before the requisition has reached PICKING - once it has, allocation succeeded, so any earlier failures
     * are a resolved past cycle rather than the current one.
     * FIXME: stand-in for a proper classification subtype on EventLog (see EventLogCode#ERROR_OCCURRED).
     */
    Integer getAllocationAttemptCount() {
        return getAttemptCount(Constants.ALLOCATION_FAILED, RequisitionStatus.PICKING)
    }

    /**
     * Message based count of ERROR_OCCURRED "Issuance failed" event logs recorded since the requisition's most
     * recent real transition, used as the issuance-attempt count for a retry cap. Only meaningful before the
     * requisition has reached ISSUED - once it has, issuance succeeded, so any earlier failures are a resolved
     * past cycle rather than the current one.
     * FIXME: stand-in for a proper classification subtype on EventLog (see EventLogCode#ERROR_OCCURRED).
     */
    /**
     * Number of failed automatic allocation attempts (see {@link #getAllocationAttemptCount()}) after which the
     * automatic allocation stops retrying the requisition.
     */
    Integer getMaxAutoAllocationAttempts() {
        return (Holders.config.openboxes.order.allocation.maxAutoAllocationAttempts ?: 3) as Integer
    }

    boolean isAllocationAttemptCapReached() {
        return allocationAttemptCount >= maxAutoAllocationAttempts
    }

    /**
     * Whether automatic allocation retries are stopped: either a person paused them, or the windowed count of
     * failed attempts reached the cap. Derived, so resuming clears only the manual pause - once the cap is
     * reached the requisition has to be allocated manually, which moves it on and resets the window.
     */
    boolean isAutoAllocationPaused() {
        return autoAllocationPausedManually || isAllocationAttemptCapReached()
    }

    Integer getIssuanceAttemptCount() {
        return getAttemptCount(Constants.ISSUANCE_FAILED, RequisitionStatus.ISSUED)
    }

    /**
     * Counts ERROR_OCCURRED event logs whose message starts with messagePrefix, windowed to those recorded
     * since the requisition's most recent real transition (Event) - so failures from a since-resolved earlier
     * cycle aren't counted towards the current one. Short-circuits to 0 once the requisition has reached
     * expectedStatus, since the failures being counted are no longer relevant past that point.
     */
    private Integer getAttemptCount(String messagePrefix, RequisitionStatus expectedStatus) {
        Event mostRecentEvent = getMostRecentEvent()
        RequisitionStatus mostRecentStatus = mostRecentEvent ? RequisitionEventManager.toRequisitionStatus(mostRecentEvent.eventType) : null
        if (mostRecentStatus != null && mostRecentStatus.sortOrder >= expectedStatus.sortOrder) {
            return 0
        }

        Instant since = mostRecentEvent?.dateCreated?.toInstant()
        return eventLogs?.count {
            it.eventLogCode == EventLogCode.ERROR_OCCURRED &&
                    it.message?.startsWith(messagePrefix) &&
                    (!since || it.dateCreated >= since)
        } ?: 0
    }

    /**
     * The most recent ERROR_OCCURRED message, for display - but only when the error is still the most recent
     * thing that happened to the requisition. If a real transition (Event) has happened since, the requisition
     * has moved on and the error is no longer the current problem.
     */
    String getMostRecentErrorMessage() {
        EventLog mostRecentErrorLog = eventLogs?.findAll { it.eventLogCode == EventLogCode.ERROR_OCCURRED }
                ?.max { it.dateCreated }
        if (!mostRecentErrorLog) {
            return null
        }

        Event mostRecentEvent = getMostRecentEvent()
        if (mostRecentEvent?.dateCreated?.toInstant() > mostRecentErrorLog.dateCreated) {
            return null
        }

        return mostRecentErrorLog.message
    }

    /**
     * Whether the requisition needs manual intervention: its most recent EventLog - ignoring purely
     * informational entries (e.g. INFO_OCCURRED audit notes like a picker reassignment), which must never mask
     * an unresolved error just by being more recent - is an ERROR_OCCURRED. In practice this rests at CREATED
     * (allocation failed, will retry) or PICKING (issuance failed, awaiting a person) - status itself keeps
     * reflecting lifecycle state only, so this is derived rather than stored.
     */
    Boolean isInErrorState() {
        if (!(status in [RequisitionStatus.CREATED, RequisitionStatus.PICKING])) {
            return false
        }
        EventLog mostRecentEventLog = eventLogs?.findAll { it.eventLogCode != EventLogCode.INFO_OCCURRED }
                ?.max { it.dateCreated }
        return mostRecentEventLog?.eventLogCode == EventLogCode.ERROR_OCCURRED
    }

    @Override
    ReferenceDocument getReferenceDocument() {
        return new ReferenceDocument(
                label: requestNumber,
                url: "/openboxes/stockMovement/show/${id}",
                id: id,
                identifier: requestNumber,
                description: description,
                name: name,
                source: "requisition.label",
        )
    }

    DemandTypeCode getDemandTypeCode() {
        if (description.length() >= 2) {
            String codeFromDescription = description[0..1]
            return DemandTypeCode.findByCode(codeFromDescription) ?: DemandTypeCode.DEFAULT
        }

        return null
    }

    Map toJson() {
        [
                id                   : id,
                name                 : name,
                version              : version,
                requestedById        : requestedBy?.id,
                requestedByName      : requestedBy?.name,
                description          : description,
                dateRequested        : dateRequested.format("MM/dd/yyyy"),
                requestedDeliveryDate: requestedDeliveryDate.format("MM/dd/yyyy HH:mm XXX"),
                lastUpdated          : lastUpdated?.format("dd/MMM/yyyy hh:mm a"),
                status               : status?.name(),
                type                 : type?.name(),
                sourceType           : sourceType?.name(),
                originId             : origin?.id,
                originName           : origin?.name,
                destinationId        : destination?.id,
                destinationName      : destination?.name,
                recipientProgram     : recipientProgram,
                requisitionTemplate  : requisitionTemplate?.toJson(),
                requisitionItems     : requisitionItems?.sort()?.collect { it?.toJson() },
                autoAllocationRequested   : autoAllocationRequested,
                autoAllocationPausedManually: autoAllocationPausedManually,
                autoAllocationPaused: autoAllocationPaused,
                partialAllocationAllowed: partialAllocationAllowed,
                partialIssuanceAllowed  : partialIssuanceAllowed,
                allocationSourceStrategy      : allocationSourceStrategy?.name(),
                autoIssuanceRequested     : autoIssuanceRequested,
                negativeAllocationAllowed: negativeAllocationAllowed,
                fulfillmentPolicy: fulfillmentPolicy?.name(),
                deliveryTypeCode: deliveryTypeCode?.name(),
        ]
    }

    /**
     * DTO for Requisition Template API (/api/stocklists)
     * */
    Map toStocklistJson() {
        [
            id: id,
            name: name,
            origin: origin?.name,
            destination: destination?.name,
            requisitionItemCount: requisitionItemCount,
            requestedBy: requestedBy?.name,
            createdBy: createdBy?.name,
            updatedBy: updatedBy?.name,
            dateCreated: dateCreated?.format("MMM dd, yyyy"),
            lastUpdated: lastUpdated?.format("MMM dd, yyyy"),
            isPublished: isPublished,
            autoAllocationRequested: autoAllocationRequested,
            partialAllocationAllowed: partialAllocationAllowed,
            partialIssuanceAllowed: partialIssuanceAllowed,
            allocationSourceStrategy: allocationSourceStrategy?.name(),
            autoIssuanceRequested: autoIssuanceRequested,
            negativeAllocationAllowed: negativeAllocationAllowed,
        ]
    }
}
