/**
 * Copyright (c) 2012 Partners In Health.  All rights reserved.
 * The use and distribution terms for this software are covered by the
 * Eclipse Public License 1.0 (http://opensource.org/licenses/eclipse-1.0.php)
 * which can be found in the file epl-v10.html at the root of this distribution.
 * By using this software in any fashion, you are agreeing to be bound by
 * the terms of this license.
 * You must not remove this notice, or any other, from this software.
 **/
package org.pih.warehouse.requisition

import grails.validation.ValidationException
import org.pih.warehouse.allocation.AllocationStatus
import org.pih.warehouse.api.PickTaskStatus
import org.pih.warehouse.api.StockMovementItem
import org.pih.warehouse.auth.AuthService
import org.pih.warehouse.core.Person
import org.pih.warehouse.core.ReasonCode
import org.pih.warehouse.core.User
import org.pih.warehouse.inventory.Inventory
import org.pih.warehouse.inventory.InventoryItem
import org.pih.warehouse.picklist.PicklistItem
import org.pih.warehouse.product.Category
import org.pih.warehouse.product.Product
import org.pih.warehouse.product.ProductGroup
import org.pih.warehouse.product.ProductPackage

class RequisitionItem implements Comparable<RequisitionItem>, Serializable {

    // Fixme: this line throws: Class annotated with Log annotation cannot have log field declared
    // private static final transient Logger log = LoggerFactory.getLogger(RequisitionItem)

    def beforeInsert() {
        createdBy = AuthService.currentUser
        updatedBy = AuthService.currentUser
    }

    def beforeUpdate() {
        updatedBy = AuthService.currentUser
    }

    String id
    String description

    // Requested item or product
    Product product
    Category category
    InventoryItem inventoryItem
    RequisitionItemType requisitionItemType = RequisitionItemType.ORIGINAL
    ProductGroup productGroup
    ProductPackage productPackage
    Integer quantity

    // saved QOH in ward request
    Integer quantityCounted

    Integer quantityBackordered
    String backorderedReasonCode

    // Status is handled dynamically at the moment, but we might want to save it at some point
    //RequisitionItemStatus requisitionItemStatus

    // Cancellation / change
    Integer quantityApproved
    Integer quantityCanceled
    String cancelReasonCode
    String cancelComments

    // Miscellaneous information
    Float unitPrice
    Person requestedBy    // the person who actually requested the item
    Boolean substitutable = false
    String comment
    Integer orderIndex = 0
    String identifier

    Boolean autoAllocated

    // Used only with supplier stock movements
    String palletName
    String boxName
    String lotNumber
    Date expirationDate

    // Parent requisition item
    RequisitionItem parentRequisitionItem
    RequisitionItem substitutionItem
    RequisitionItem modificationItem

    Person recipient

    // Audit fields
    Date dateCreated
    Date lastUpdated
    User createdBy
    User updatedBy

    // Picking
    String pickReasonCode

    // Transient property to assist with product availability refresh
    Boolean disableRefresh = Boolean.FALSE

    static transients = [
            "type",
            "substitutionItems",
            "monthlyDemand",
            "totalCost",
            "quantityIssued",
            "quantityAdjusted",
            "status",
            "change",
            "substitution",
            "shipmentItems",
            "receiptItems",
            "pickablePicklistItems",
            "disableRefresh"
    ]

    static belongsTo = [requisition: Requisition]
    static hasMany = [requisitionItems: RequisitionItem, picklistItems: PicklistItem]

    static mapping = {
        id generator: 'uuid'
        picklistItems cascade: "all-delete-orphan", sort: "id"
        requisitionItems cascade: "all-delete-orphan", sort: "id", batchSize: 100
    }

    static mappedBy = [requisitionItems: 'parentRequisitionItem']

    static constraints = {
        requisitionItemType(nullable: true)
        description(nullable: true)
        category(nullable: true)
        product(nullable: false)
        productGroup(nullable: true)
        productPackage(nullable: true)
        inventoryItem(nullable: true)
        requestedBy(nullable: true)
        quantity(nullable: false, min: 0)
        quantityApproved(nullable: true)
        quantityBackordered(nullable: true,
                validator: { value, obj ->
                    // Must have a backordered reason code
                    if (value > 0 && ReasonCode.BACKORDER.toString() != obj.backorderedReasonCode) {
                        return false
                    } else {
                        return true
                    }
                })
        backorderedReasonCode(nullable: true)
        quantityCanceled(nullable: true,
                validator: { value, obj ->
                    // Must have a cancel reason code
                    if (value > 0 && !obj.cancelReasonCode) {
                        return false
                    } else {
                        return true
                    }
                })
        quantityCounted(nullable: true)
        cancelReasonCode(nullable: true)
        cancelComments(nullable: true)
        unitPrice(nullable: true)
        substitutable(nullable: false)
        comment(nullable: true)
        recipient(nullable: true)
        palletName(nullable: true)
        boxName(nullable: true)
        lotNumber(nullable: true)
        expirationDate(nullable: true)
        orderIndex(nullable: true)
        identifier(nullable: true)
        parentRequisitionItem(nullable: true)
        createdBy(nullable: true)
        updatedBy(nullable: true)
        pickReasonCode(nullable: true)
        substitutionItem(nullable: true)
        modificationItem(nullable: true)
        autoAllocated(nullable: true)
    }

    static RequisitionItem createFromStockMovementItem(StockMovementItem stockMovementItem) {
        return new RequisitionItem(
                id: stockMovementItem?.id,
                product: stockMovementItem?.product,
                inventoryItem: stockMovementItem?.inventoryItem,
                quantity: stockMovementItem.quantityRequested,
                recipient: stockMovementItem.recipient,
                orderIndex: stockMovementItem.sortOrder
        )
    }

    /**
     * @return
     */
    def getStatus() {
        if (isApproved() || parentRequisitionItem) {
            return RequisitionItemStatus.APPROVED
        }

        if (isSubstituted()) {
            return RequisitionItemStatus.SUBSTITUTED
        }

        if (isReduced()) {
            return RequisitionItemStatus.REDUCED
        }

        if (isIncreased()) {
            return RequisitionItemStatus.INCREASED
        }

        if (isChanged()) {
            return RequisitionItemStatus.CHANGED
        }

        if (isCanceled()) {
            return RequisitionItemStatus.CANCELED
        }

        if (isCompleted()) {
            return RequisitionItemStatus.COMPLETED
        }

        if (isBackordered()) {
            return RequisitionItemStatus.BACKORDERED
        }

        return RequisitionItemStatus.PENDING
    }

    RequisitionItemStatus getDisplayStatus() {
        if (quantityCanceled && isCanceled()) {
            return RequisitionItemStatus.CANCELED
        }

        if (requisition.status == RequisitionStatus.ISSUED && quantityIssued) {
            return getStatus()
        }

        if (isParentRequisitionPending()) {
            return RequisitionItemStatus.PENDING
        }

        if (isParentRequisitionRejected()) {
            return RequisitionItemStatus.CANCELED
        }

        List<RequisitionItem> effectiveItems = getEffectiveItems()
        List<PicklistItem> picks = effectiveItems.collectMany { it.picklistItems ?: [] }
        boolean pickingStarted = requisition.status >= RequisitionStatus.PICKING && requisition.status < RequisitionStatus.CANCELED
        if (pickingStarted && effectiveItems && !picks) {
            return RequisitionItemStatus.PENDING
        }

        boolean shortedToZero = picks && !isBackordered() &&
                picks.every { it.status == PickTaskStatus.STAGED.name() && !it.quantityPicked }
        if (shortedToZero || isCanceledDuringPick()) {
            return RequisitionItemStatus.CANCELED
        }

        return getStatus()
    }

    /**
     * We currently only support quantity change and substitution so there will be,
     * at most, one child requisition item.
     *
     * @return the child requisition item that represents the quantity change
     */
    def getChange() {
        return modificationItem ?: substitutionItem
    }

    /**
     * We currently only support quantity change and substitution so there will be,
     * at most, one child requisition item.
     *
     * @return the child requisition item that represents the substitution
     */
    def getSubstitution() {
        return substitutionItem ?: modificationItem
    }
    /**
     * Undo any changes made to this requisition item.
     */
    def undoChanges() {
        // This is to protect from undo-ing changes to the child -- we should only undo changes from the parent
        if (parentRequisitionItem) {
            parentRequisitionItem.undoChanges()
        } else {
            quantityApproved = 0
            quantityCanceled = 0
            quantityBackordered = null
            backorderedReasonCode = null
            cancelComments = null
            cancelReasonCode = null

            if (substitutionItem) {
                removeFromRequisitionItems(substitutionItem)
                requisition.removeFromRequisitionItems(substitutionItem)
                substitutionItem.disableRefresh = Boolean.TRUE
                substitutionItem.delete()
            }

            if (modificationItem) {
                removeFromRequisitionItems(modificationItem)
                requisition.removeFromRequisitionItems(modificationItem)
                modificationItem.disableRefresh = Boolean.TRUE
                modificationItem.delete()
            }

            substitutionItem = null
            modificationItem = null

            // Need to remove from both associations
            if (requisitionItems) {
                // Avoid concurrent modification exception
                def requisitionItemIds = requisitionItems.collect { it.id }
                requisitionItemIds.each {
                    def requisitionItem = RequisitionItem.get(it)
                    requisition.removeFromRequisitionItems(requisitionItem)
                    removeFromRequisitionItems(requisitionItem)
                    requisitionItem.delete()
                }
            }
        }
    }

    /**
     * Allow user to change the quantity of a requisition item.
     *
     * @param newQuantity
     * @param reasonCode
     * @param comments
     * @return
     */
    def changeQuantity(Integer newQuantity, String reasonCode, String comments) {
        changeQuantity(newQuantity, null, reasonCode, comments)
    }

    /**
     * Allow user to change the quantity of a requisition item.
     *
     * @param newQuantity
     * @param reasonCode
     * @param comments
     * @return
     */
    def changeQuantity(Integer newQuantity, ProductPackage newProductPackage, String reasonCode, String comments) {

        log.info "Change quantity: ${newQuantity} ${reasonCode} ${comments}"
        // And then create a new requisition item for the remaining quantity (if not 0)
        if (newQuantity == 0) {
            if (ReasonCode.BACKORDER.toString() == reasonCode) {
                quantityBackordered = quantity
                backorderedReasonCode = reasonCode
            } else {
                cancelQuantity(reasonCode, comments)
            }
        } else {

            if (newProductPackage == productPackage && newQuantity == quantity) {
                errors.rejectValue("quantity", "requisitionItem.mustChangeQuantityOrPackage.message")
            }
            if (newQuantity < 0) {
                errors.rejectValue("quantity", "requisitionItem.quantityMustBeGreaterThanZero.message")
            }
            if (!reasonCode) {
                errors.rejectValue("cancelReasonCode", "requisitionItem.invalidReasonCode.message")
            }
            if (hasErrors() || !validate()) {
                throw new ValidationException("Validation errors on requisition item", errors)
            }

            // First we want to cancel the current requisition item
            cancelQuantity(reasonCode, comments)

            // TODO Refactor the following logic into a business method

            // And then create a new requisition item to represent the new quantity
            modificationItem = new RequisitionItem()
            modificationItem.requisitionItemType =
                    newProductPackage ? RequisitionItemType.PACKAGE_CHANGE : RequisitionItemType.QUANTITY_CHANGE

            modificationItem.requisition = requisition
            modificationItem.product = product
            modificationItem.productPackage = newProductPackage ?: productPackage
            modificationItem.parentRequisitionItem = this
            modificationItem.orderIndex = orderIndex
            modificationItem.quantity = newQuantity
            modificationItem.quantityApproved = newQuantity
            modificationItem.save(flush: true, failOnError: true)
        }
    }

    def chooseSubstitute(Product newProduct, ProductPackage newProductPackage, Integer newQuantity, String reasonCode, String comments) {
        chooseSubstitute(newProduct, newProductPackage, newQuantity, reasonCode, comments, null)
    }

    /**
     *
     * @param product
     * @param newProductPackage
     * @param newQuantity
     * @param reasonCode
     * @param comments
     * @return
     */
    def chooseSubstitute(Product newProduct, ProductPackage newProductPackage, Integer newQuantity, String reasonCode, String comments, Integer sortOrder) {

        if (!newProduct) {
            errors.rejectValue("product", "requisitionItem.product.invalid")
        }
        if (newQuantity <= 0) {
            errors.rejectValue("quantity", "requisitionItem.quantity.invalid")
        }
        if (!reasonCode) {
            errors.rejectValue("cancelReasonCode", "requisitionItem.reasonCode.invalid")
        }
        if (hasErrors() || !validate()) {
            throw new ValidationException("Validation errors on requisition item", errors)
        }
        // First we want to cancel the current requisition item
        cancelQuantity(reasonCode, comments)

        // And then create a new requisition item to represent the new quantity
        substitutionItem = new RequisitionItem()
        substitutionItem.requisition = requisition
        substitutionItem.requisitionItemType = RequisitionItemType.SUBSTITUTION
        substitutionItem.product = newProduct
        substitutionItem.productPackage = newProductPackage ?: productPackage
        substitutionItem.quantity = newQuantity
        substitutionItem.quantityApproved = newQuantity
        addToRequisitionItems(substitutionItem)
        substitutionItem.orderIndex = sortOrder ?: orderIndex
        substitutionItem.save(flush: true, failOnError: true)
    }

    /**
     *
     * @param reasonCode
     * @param comments
     * @return
     */
    def cancelQuantity(reasonCode, comments) {

        if (isCanceled()) {
            errors.reject("requisitionItem.alreadyCancelled.message")
        }
        if (!reasonCode) {
            errors.rejectValue("cancelReasonCode", "requisitionItem.reasonCode.invalid")
        }
        if (!requisition.isEligibleForCancellation()) {
            // Order has progressed past Allocated (picking already started) - cancelling would
            // require rolling back picklist/shipment items that may already be picked or staged.
            // Refuse outright rather than cancelling the quantity while leaving the allocation in
            // place; the picked items must be manually rolled back before this item can be cancelled.
            errors.reject("requisitionItem.notEligibleForCancellation.message")
        }
        if (hasErrors() || !validate()) {
            throw new ValidationException("Validation errors on requisition item", errors)
        }

        quantityCanceled = quantity
        cancelReasonCode = reasonCode
        cancelComments = comments

        // Remove all picklist items
        def picklistItems = getPicklistItems()
        picklistItems?.toArray()?.each {
            removeFromPicklistItems(it)
            it.picklist.removeFromPicklistItems(it)
            it.delete()
        }
    }


    def approveQuantity() {
        if (quantityCanceled >= quantity) {
            errors.rejectValue("quantityApproved", "requisitionItem.quantityApproved.invalid")
            throw new ValidationException("Quantity cancelled already exceeds or equals quantity requested. Undo previous changes and try again.", errors)
        } else {
            quantityApproved = (quantity ?: 0) - (quantityCanceled ?: 0)
        }
    }

    /**
     * @return the quantity (in uom) that has not been canceled
     */
    def quantityNotCanceled() {
        return quantity ? (quantity ?: 0) - (quantityCanceled ?: 0) : 0
    }

    /**
     * Return the package quantity multiplied by the quantity requested.
     *
     * @return
     */
    def totalQuantity() {
        return (productPackage?.quantity ?: 1) * (quantity ?: 0)
    }

    def totalQuantityCanceled() {
        return (productPackage?.quantity ?: 1) * (quantityCanceled ?: 0)
    }

    def totalQuantityBackordered() {
        return (productPackage?.quantity ?: 1) * (quantityBackordered ?: 0)
    }

    def totalQuantityApproved() {
        return (productPackage?.quantity ?: 1) * (quantityApproved ?: 0)
    }


    def totalQuantityNotCanceled() {
        return (productPackage?.quantity ?: 1) * (quantityNotCanceled() ?: 0)
    }

    def totalQuantityPicked() {
        return calculateQuantityPicked()
    }

    def totalQuantityRemaining() {
        return calculateQuantityRemaining()
    }

    /**
     * @return true if the requisition item has been completely canceled
     */
    def isCanceled() {
        return totalQuantityCanceled() == totalQuantity() && !modificationItem && !substitutionItem && !requisitionItems && !isBackordered()
    }

    def isBackordered() {
        return totalQuantityBackordered() > 0
    }

    def isCanceledDuringPick() {
         return requisition.status >= RequisitionStatus.PICKED && (modificationItem ? modificationItem.calculateQuantityPicked() == 0 : calculateQuantityPicked() == 0) && !isBackordered()
    }

    /**
     * @return true if the requisition item has any child requisition items or has any quantity canceled
     */
    def isChanged() {
        def startTime = System.currentTimeMillis()
        return quantityCanceled > 0 && (modificationItem || substitutionItem || requisitionItems)
    }

    def isIncreased() {
        return (modificationItem ? quantity - modificationItem.quantity : requisition.status >= RequisitionStatus.PICKED ? quantity - calculateQuantityPicked() : 0) < 0 && !isBackordered()
    }

    def isReduced() {
        return (modificationItem ? quantity - modificationItem.quantity : requisition.status >= RequisitionStatus.PICKED ? quantity - calculateQuantityPicked() : 0) > 0 && !isBackordered() && !isCanceled()
    }

    /**
     * @return true if this child requisition item's parent is canceled and the child product and product package is different from its parent
     */
    def isSubstituted() {
        def isSubstituted = requisitionItems.any {
            it.requisitionItemType == RequisitionItemType.SUBSTITUTION
        }
        return isSubstituted || (quantityCanceled > 0 && substitutionItem)
    }

    def isCanceledOrSubstituted() {
        return isCanceled() || isSubstituted()
    }

    /**
     * The item itself, or the items that replaced it, leaving out any that are fully canceled. An empty
     * list means the line has no demand left. A substitution is not carried any backorder recorded
     * against the line it replaces: the product has usually changed, and even when it has not the
     * substitution starts from its own quantity.
     */
    List<RequisitionItem> getEffectiveItems() {
        if (isSubstituted()) {
            // isSubstituted() also covers a substitution linked only through substitutionItem, in which
            // case the typed child collection is empty
            Collection<RequisitionItem> substitutions = substitutionItems ?: [substitutionItem].findAll()
            return substitutions.collectMany { it.getEffectiveItems() }
        }
        if (modificationItem) {
            return modificationItem.getEffectiveItems()
        }
        // Cancellation is all or nothing (cancelQuantity sets quantityCanceled to the full quantity), so
        // a canceled line has no demand left. isCanceled() cannot be used here because it reports false
        // while a backorder is still recorded against the item, and whenever the item has been replaced.
        boolean isFullyCanceled = (quantityCanceled ?: 0) >= (quantity ?: 0)
        return isFullyCanceled ? [] : [this]
    }


    /**
     * @return true if the requisition is no longer in the reviewing stage and there are no changes
     */
    def isApproved() {
        return quantityApproved > 0 && !isChanged() && !isCanceled()
    }

    def isPending() {
        return !(isApproved() || isSubstituted() || isChanged() || isCanceled())
    }

    Boolean isParentRequisitionPending() {
        return requisition.status in [RequisitionStatus.CREATED, RequisitionStatus.PENDING, RequisitionStatus.PENDING_APPROVAL]
    }

    Boolean isParentRequisitionRejected() {
        return requisition.status == RequisitionStatus.REJECTED
    }

    /**
     * @return true if this child requisition item's parent is canceled and the child product and product package is different from its parent
     */
    def isSubstitution() {
        return parentRequisitionItem?.isChanged() && (parentRequisitionItem?.product != product)
    }

    def isPartiallyFulfilled() {
        return totalQuantityPicked() > 0 && totalQuantityRemaining() > 0
    }

    def isFulfilled() {
        return totalQuantityPicked() >= totalQuantity()
    }

    def isCompleted() {
        return calculatePercentageCompleted() >= 100
    }

    boolean isRejected() {
        return requisition.status == RequisitionStatus.REJECTED
    }

    def isQuantityIssued() {
        return isApproved() && !requisition?.isPending()
    }

    /**
     * @return true if the item has been completed cancelled and has some child items that are substitutes
     */
    def hasSubstitution() {
        def hasSubstitution = requisitionItems?.any {
            it.requisitionItemType == RequisitionItemType.SUBSTITUTION
        }
        return hasSubstitution || substitutionItem != null
    }

    def canUndoChanges() {
        def startTime = System.currentTimeMillis()
        def canUndoChanges = isChanged() || isApproved() || isCanceled()

        //println "canUndoChanges: " + (System.currentTimeMillis() - startTime) + " ms"
        return canUndoChanges
    }

    def canApproveQuantity() {
        def startTime = System.currentTimeMillis()
        def canChangeQuantity = !isChanged() && !isApproved() && !isCanceled()

        //println "canChangeQuantity: " + (System.currentTimeMillis() - startTime) + " ms"
        return canChangeQuantity
    }

    def canChangeQuantity() {
        def startTime = System.currentTimeMillis()
        def canChangeQuantity = !isChanged() && !isApproved() && !isCanceled()

        //println "canChangeQuantity: " + (System.currentTimeMillis() - startTime) + " ms"
        return canChangeQuantity
    }

    def canCancelQuantity() {
        def startTime = System.currentTimeMillis()
        def canCancelQuantity = !isChanged() && !isApproved() && !isCanceled() && requisition.isEligibleForCancellation()

        //println "canCancelQuantity: " + (System.currentTimeMillis() - startTime) + " ms"
        return canCancelQuantity
    }

    def canChooseSubstitute() {
        def startTime = System.currentTimeMillis()
        def canChooseSubstitute = !isChanged() && !isApproved() && !isCanceled()

        return canChooseSubstitute
    }

    def calculateQuantityPicked() {
        long startTime = System.currentTimeMillis()
        def quantityPicked = 0
        try {
            if (substitutionItems) {
                substitutionItems.each { substitutionItem ->
                    quantityPicked += PicklistItem.findAllByRequisitionItem(substitutionItem).sum { it.quantityPicked }
                }
            } else {
                quantityPicked = PicklistItem.findAllByRequisitionItem(this).sum { it.quantityPicked }
            }
        } catch (Exception e) {

        }
        return quantityPicked ?: 0
    }


    def calculateQuantityRevised() {
        return modificationItem ? modificationItem?.quantity :
                quantityCanceled ? (quantity - quantityCanceled) :
                quantityBackordered ? (quantity - quantityBackordered) : null
    }

    /**
     * Quantity that still needs to be picked from ordinary stock: the ordered quantity after any
     * cancellation, less anything backordered and waiting on an inbound delivery. A revised item
     * carries its own quantity and backorder, so the modification item answers for itself.
     */
    def calculateQuantityRequired() {
        if (modificationItem) {
            return modificationItem.calculateQuantityRequired()
        }
        Integer quantityOrdered = quantityCanceled ? (quantity - quantityCanceled) : quantity
        return Math.max(0, (quantityOrdered ?: 0) - (quantityBackordered ?: 0))
    }

    def calculateQuantityRemaining() {
        long startTime = System.currentTimeMillis()
        def quantityRemaining = totalQuantity() - (totalQuantityPicked() + totalQuantityCanceled())


        return Math.max(0,quantityRemaining)
    }

    def calculateNumInventoryItem(Inventory inventory) {
        def numInventoryItem = InventoryItem.findAllByProduct(product).size()
        return numInventoryItem
    }

    def calculateQuantityAllocated() {
        def quantityAllocated = 0
        // Handle revised/modified items - get allocation from the modification item
        if (modificationItem) {
            return modificationItem.calculateQuantityAllocated()
        }
        if (substitutionItems) {
            substitutionItems.each { substitutionItem ->
                quantityAllocated += PicklistItem.findAllByRequisitionItem(substitutionItem).sum { picklistItem ->
                    // When a shortage occurred (reasonCode is set), use quantityPicked instead of quantity
                    // to avoid counting canceled/unpicked quantities
                    picklistItem.reasonCode ? (picklistItem.quantityPicked ?: 0) : picklistItem.quantity
                } ?: 0
            }
        } else {
            quantityAllocated = PicklistItem.findAllByRequisitionItem(this).sum { picklistItem ->
                picklistItem.reasonCode ? (picklistItem.quantityPicked ?: 0) : picklistItem.quantity
            }
        }

        return quantityAllocated ?: 0
    }

    /**
     * A reason code settles the whole line. Reallocating a pick leaves the code only on the line itself.
     */
    boolean hasUnallocatedQuantity() {
        if (picklistItems && (pickReasonCode || picklistItems.any { it.reasonCode })) {
            return false
        }
        return (picklistItems?.sum { it.quantity } ?: 0) < calculateQuantityRequired()
    }

    Boolean isAllocated() {
        def quantityRequired = calculateQuantityRequired()
        if (quantityRequired == 0) return false

        return calculateQuantityAllocated() >= quantityRequired
    }

    Boolean isPartiallyAllocated() {
        def quantityAllocated = calculateQuantityAllocated() ?: 0
        def quantityRequired = calculateQuantityRequired() ?: 0

        return quantityAllocated > 0 && quantityAllocated < quantityRequired
    }

    AllocationStatus getAllocationStatus() {
        if (isAllocated()) return AllocationStatus.ALLOCATED
        if (isPartiallyAllocated()) return AllocationStatus.PARTIALLY_ALLOCATED
        return AllocationStatus.UNALLOCATED
    }

    def retrievePicklistItems() {
        def picklistItems = PicklistItem.findAllByRequisitionItem(this)
        return picklistItems
    }

    def retrievePicklistItemsSortedByBinName() {
        def picklistItems = PicklistItem.findAllByRequisitionItem(this)
        picklistItems.sort { a, b ->
            a.binLocation?.name <=> b.binLocation?.name
        }
        return picklistItems
    }

    def availableInventoryItems() {
        return InventoryItem.findAllByProduct(product)
    }

    def calculatePercentagePicked() {
        return totalQuantity() ? (totalQuantityPicked() / totalQuantity()) * 100 : 0
    }

    def calculatePercentageCanceled() {
        return totalQuantity() ? (totalQuantityCanceled() / totalQuantity()) * 100 : 0
    }

    def calculatePercentageCompleted() {
        return totalQuantity() ? ((totalQuantityCanceled() + totalQuantityApproved()) / totalQuantity()) * 100 : 0
    }

    def calculatePercentageRemaining() {
        return totalQuantity() ? (totalQuantityRemaining() / totalQuantity()) * 100 : 0
    }

    Integer getMonthlyDemand() {
        return requisition?.replenishmentPeriod ? Math.ceil(((Double) quantity) / requisition.replenishmentPeriod * 30) : null
    }

    BigDecimal getTotalCost() {
        return product.pricePerUnit ? quantity * product?.pricePerUnit : null
    }

    Integer getQuantityIssued() {
        return substitutionItems ? substitutionItems?.sum { it.quantityIssued } ?: 0 :
                requisition?.shipment?.shipmentItems?.findAll { it.requisitionItem == this }?.sum { it.quantity } ?: 0
    }

    Integer getQuantityAdjusted() {
        def quantityAdjusted = 0

        if (modificationItem) {
            quantityAdjusted = modificationItem.quantityIssued - quantity
        } else if (substitutionItems) {
            def subQuantityIssued = substitutionItems.sum { it.quantityIssued }
            quantityAdjusted = subQuantityIssued - quantity
        } else {
            quantityAdjusted = quantityIssued - quantity
        }

        return quantityAdjusted
    }

    def next() {
        def requisitionItems = requisition.requisitionItems as List
        def currentIndex = requisitionItems.findIndexOf { it == this }
        def nextItem = requisitionItems[currentIndex + 1] ?: requisitionItems[0]
        return nextItem
    }

    def previous() {
        def requisitionItems = requisition.requisitionItems as List
        def lastIndex = requisitionItems?.size() - 1
        def currentIndex = requisitionItems.findIndexOf { it == this }
        def previousItem = requisitionItems[currentIndex - 1] ?: requisitionItems[lastIndex]
        return previousItem
    }

    RequisitionItem newInstance() {
        return new RequisitionItem()
    }

    Set<RequisitionItem> getSubstitutionItems() {
        return requisitionItems?.findAll { RequisitionItem it ->
            it.requisitionItemType == RequisitionItemType.SUBSTITUTION
        }
    }

    def getShipmentItems() {
        return requisition?.shipment?.shipmentItems?.findAll { it.requisitionItem?.id == id }?.flatten()
    }

    def getReceiptItems(InventoryItem ii) {
        return shipmentItems?.receiptItems*.findAll { it.inventoryItem == (ii?:inventoryItem)}?.flatten()
    }

    def getPickablePicklistItems() {
        return picklistItems.findAll { it.pickable }
    }

    List<String> getPicklistReasonCodes() {
        List<String> reasonCodes = picklistItems?.findResults { it.reasonCode } ?: []
        return ([pickReasonCode] + reasonCodes).findAll { it }.unique()
    }

    String getEffectiveCancelReasonCode() {
        return cancelReasonCode?.contains("(") ? cancelReasonCode.split("\\(", 2)[1].replace(")", "") : cancelReasonCode
    }

    /**
     * Sort by sort order, name
     *
     * Sort requisitions by receiving location (alphabetical), requisition type, commodity class (consumables or medications), then date requested, then date created,
     */
    int compareTo(RequisitionItem requisitionItem) {
        return orderIndex <=> requisitionItem.orderIndex ?:
                requisitionItemType <=> requisitionItem?.requisitionItemType ?:
                        id <=> requisitionItem?.id
    }

    String toString() {
        return "${product.productCode}:${status}:${requisitionItemType}:${quantity}"
    }


    Map toJson() {
        [
                id                    : id,
                version               : version,
                productId             : product?.id,
                productName           : product?.productCode + " " + product?.name + ((productPackage) ? " (" + productPackage?.uom?.code + "/" + productPackage?.quantity + ")" : " (EA/1)"),
                productPackageId      : productPackage?.id,
                productPackageName    : productPackage ? (productPackage?.uom?.code + "/" + productPackage?.quantity) : null,
                productPackageQuantity: productPackage?.quantity ?: 1,
                unitOfMeasure         : product?.unitOfMeasure ?: "EA",
                quantity              : quantity,
                requisitionItemType   : requisitionItemType,
                status                : getStatus(),
                totalQuantity         : totalQuantity(),
                quantityCanceled      : quantityCanceled,
                totalQuantityCanceled : totalQuantityCanceled(),
                quantityBackordered   : quantityBackordered,
                backorderedReasonCode : backorderedReasonCode,
                comment               : comment,
                recipient             : recipient,
                substitutable         : substitutable,
                isChanged             : isChanged(),
                isSubstituted         : isSubstituted(),
                isPending             : isPending(),
                isSubstitution        : isSubstitution(),
                isCompleted           : isCompleted(),
                isApproved            : isApproved(),
                isCanceled            : isCanceled(),
                isBackordered         : isBackordered(),
                orderIndex            : orderIndex,
                identifier            : identifier
        ]
    }

    Map toStockListDetailsJson() {
        [
                id              : id,
                quantity        : quantity,
                monthlyDemand   : monthlyDemand,
                productPackageId: productPackage?.id,
                totalCost       : totalCost ?: 0,
                product         : [
                        active       : product.active,
                        id           : product.id,
                        productCode  : product.productCode,
                        name         : product.name,
                        displayName     : product.displayName,
                        category     : product.category?.name,
                        unitOfMeasure: product.unitOfMeasure,
                        pricePerUnit : product.pricePerUnit ?: 0,
                        packages     : product.packages?.collect {
                            [
                                    id      : it.id,
                                    quantity: it.quantity,
                                    uom     : [
                                            code: it.uom?.code,
                                            name: it.uom?.name
                                    ]
                            ]
                        },
                        color       : product.color
                ]
        ]
    }

}
