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

import org.pih.warehouse.api.PickStatusCode
import org.pih.warehouse.api.PickTaskStatus
import org.pih.warehouse.core.ActivityCode
import org.pih.warehouse.core.DeliveryTypeCode
import org.pih.warehouse.core.Location
import org.pih.warehouse.core.Person
import org.pih.warehouse.inventory.InventoryItem
import org.pih.warehouse.picklist.PicklistItem
import org.pih.warehouse.product.Product
import org.pih.warehouse.requisition.FulfillmentPolicy
import org.pih.warehouse.requisition.Requisition
import org.pih.warehouse.requisition.RequisitionItem
import org.pih.warehouse.requisition.RequisitionStatus
import org.pih.warehouse.requisition.RequisitionType

class PickTask {

    String id
    String identifier

    Requisition requisition
    String requisitionNumber
    DeliveryTypeCode deliveryTypeCode
    Date dateRequested
    Integer priority = 0
    Person requestedBy
    RequisitionStatus requisitionStatus
    Location facility
    RequisitionType requisitionType

    RequisitionItem requisitionItem
    Product product

    Location location
    Location outboundContainer
    Location stagingLocation
    InventoryItem inventoryItem
    BigDecimal quantityRequired = 0
    BigDecimal quantityPicked = 0
    Person assignee
    Date dateAssigned
    Date dateStarted
    Person pickedBy
    Date datePicked
    Person stagedBy
    Date dateStaged
    String reasonCode
    PickTaskStatus status = PickTaskStatus.PENDING

    Date dateCreated
    Date lastUpdated

    // Not backed by a column - set at query time by PickTaskService.search() for a PICKED-only
    // search, since PickTask is a denormalized snapshot that can drift from the live stock ledger
    // (see the pick_task DB view). Null/absent for any other search.
    Boolean hasStockIssue

    static transients = ["hasStockIssue"]
    // Order level pick progress, aggregated across the whole requisition by the pick_task view.
    Integer orderTotalTaskCount
    Integer orderOpenTaskCount
    PickStatusCode orderPickStatusCode

    static constraints = {
        requisition nullable: false
        requisitionNumber nullable: true
        deliveryTypeCode nullable: true
        dateRequested nullable: true
        priority nullable: true
        requestedBy nullable: true
        requisitionStatus nullable: true
        facility nullable: true
        requisitionType nullable: true
        requisitionItem nullable: true
        product nullable: false
        location nullable: true
        outboundContainer nullable: true
        stagingLocation nullable: true
        inventoryItem nullable: false
        quantityRequired nullable: false
        quantityPicked nullable: true
        assignee nullable: true
        dateAssigned nullable: true
        dateStarted nullable: true
        pickedBy nullable: true
        datePicked nullable: true
        stagedBy nullable: true
        dateStaged nullable: true
        reasonCode nullable: true
        status nullable: false
        orderTotalTaskCount nullable: true
        orderOpenTaskCount nullable: true
        orderPickStatusCode nullable: true
    }

    static mapping = {
        table 'pick_task'
        version false
    }

    Map toJson() {
        [
                id              : id,
                identifier      : identifier,
                requisitionId   : requisition?.id,
                requisitionItemId: requisitionItem?.id,
                requisitionNumber : requisition?.requestNumber,
                destination     : requisition?.destination?.name,
                destinationLocationType : requisition?.destination?.locationType?.name,
                destinationAddress : requisition?.destination?.address,
                deliveryTypeCode: deliveryTypeCode?.name(),
                orderTypeCode   : requisition?.orderTypeCode,
                dateRequested   : dateRequested,
                priority        : priority,
                requestedBy     : requestedBy?.name,
                requisitionStatus: requisitionStatus,
                facility        : facility?.toBaseJson(),
                internalTransactionsEnabled: facility?.supports(ActivityCode.TRACK_INTERNAL_TRANSACTIONS),
                outboundContainerBypassAllowed: facility?.supports(ActivityCode.ALLOW_OUTBOUND_CONTAINER_BYPASS),
                requisitionType : requisitionType?.name(),
                product         : product?.toJson(),
                location        : location?.toJson(location?.locationType?.locationTypeCode),
                outboundContainer: outboundContainer?.toJson(location?.locationType?.locationTypeCode),
                employeeLocation   : outboundContainer?.supports(ActivityCode.EMPLOYEE_LOCATION) ?: false,
                stagingLocation : stagingLocation?.toJson(location?.locationType?.locationTypeCode),
                inventoryItem   : inventoryItem?.toJson(),
                quantityRequired: quantityRequired,
                quantityPicked  : quantityPicked,
                assignee        : assignee,
                dateAssigned    : dateAssigned,
                dateStarted     : dateStarted,
                pickedBy        : pickedBy,
                datePicked      : datePicked,
                stagedBy        : stagedBy,
                dateStaged      : dateStaged,
                reasonCode      : reasonCode,
                status          : status?.name(),
                orderTotalTaskCount: orderTotalTaskCount,
                orderOpenTaskCount : orderOpenTaskCount,
                orderPickStatusCode: orderPickStatusCode?.name(),
                orderStagedLocations: orderStagedLocations(),
                dateCreated     : dateCreated,
                lastUpdated     : lastUpdated,
                hasStockIssue   : hasStockIssue,
                comments        : requisition?.comments?.toSorted { it.dateCreated } ?: [],
                fulfillmentPolicy: requisition?.fulfillmentPolicy?.name(),
                handlingRequirements: [
                        holdUntilComplete  : requisition?.fulfillmentPolicy == FulfillmentPolicy.WHEN_REQUISITION_COMPLETE,
                        coldChain          : product?.coldChain ?: false,
                        controlledSubstance: product?.controlledSubstance ?: false,
                        hazardousMaterial  : product?.hazardousMaterial ?: false,
                        reconditioned      : product?.reconditioned ?: false,
                ],
        ]
    }

    private List<Map> orderStagedLocations() {
        Collection<PicklistItem> stagedItems = requisition?.picklist?.picklistItems?.findAll { PicklistItem item ->
            item.status == PickTaskStatus.STAGED.name() && item.dateStaged && item.stagingLocation
        } ?: []

        return stagedItems.groupBy { it.stagingLocation.id }.values().collect { List<PicklistItem> items ->
            [location: items.first().stagingLocation.toBaseJson(), taskCount: items.size()]
        }.sort { Map a, Map b -> b.taskCount <=> a.taskCount ?: a.location.name <=> b.location.name }
    }
}
