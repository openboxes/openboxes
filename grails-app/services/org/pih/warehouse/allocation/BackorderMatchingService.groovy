/**
 * Copyright (c) 2012 Partners In Health.  All rights reserved.
 * The use and distribution terms for this software are covered by the
 * Eclipse Public License 1.0 (http://opensource.org/licenses/eclipse-1.0.php)
 * which can be found in the file epl-v10.html at the root of this distribution.
 * By using this software in any fashion, you are agreeing to be bound by
 * the terms of this license.
 * You must not remove this notice, or any other, from this software.
 **/
package org.pih.warehouse.allocation

import grails.gorm.transactions.Transactional
import org.hibernate.sql.JoinType
import org.pih.warehouse.core.ActivityCode
import org.pih.warehouse.product.Product
import org.pih.warehouse.putaway.PutawayTask
import org.pih.warehouse.putaway.PutawayTaskService
import org.pih.warehouse.requisition.Requisition
import org.pih.warehouse.requisition.RequisitionItem
import org.pih.warehouse.shipping.Shipment
import org.pih.warehouse.shipping.ShipmentItem

/**
 * Single place that decides which inbound quantity covers which outbound demand line.
 */
@Transactional
class BackorderMatchingService {

    PutawayTaskService putawayTaskService

    List<BackorderMatch> match(Requisition backorder, Collection<ShipmentItem> inboundItems) {
        List<BackorderMatch> matches = []
        Map<String, Integer> quantityRemainingByDemand = [:]
        demandItems(backorder).each { RequisitionItem demand ->
            quantityRemainingByDemand[demand.id] = remainingDemand(demand)
        }

        for (ShipmentItem inboundItem : inboundItems) {
            int quantityToMatch = inboundItem.quantity ?: 0
            for (RequisitionItem demand : candidatesFor(backorder, inboundItem.product, quantityRemainingByDemand)) {
                if (quantityToMatch <= 0) {
                    break
                }
                int quantityMatched = Math.min(quantityToMatch, quantityRemainingByDemand[demand.id])
                matches << new BackorderMatch(
                        inboundItem: inboundItem,
                        demand: demand,
                        quantityMatched: quantityMatched)
                quantityRemainingByDemand[demand.id] -= quantityMatched
                quantityToMatch -= quantityMatched
            }
        }
        return matches
    }

    /**
     * Resolves how much of the quantity on hand should be cross-docked, summed across every line of the
     * order for the product. Returns null when there is no demand left to cover, in which case the quantity
     * belongs in storage.
     */
    BackorderMatch resolveCrossDockMatch(String backorderReference, RequisitionItem backorderItem,
                                        Product product, Integer quantityAvailable) {
        int quantity = quantityAvailable ?: 0
        if (quantity <= 0) {
            return null
        }

        List<RequisitionItem> demands
        if (backorderItem) {
            demands = [backorderItem]
        } else {
            Requisition backorder = backorderReference ? Requisition.findByRequestNumber(backorderReference) : null
            if (!backorder) {
                return null
            }
            demands = demandItems(backorder).findAll { it.product == product }
        }

        List<RequisitionItem> candidates = demands.findAll { remainingDemand(it) > 0 }
        if (!candidates) {
            return null
        }

        int quantityMatched = Math.min(quantity, candidates.sum { remainingDemand(it) } as int)
        return new BackorderMatch(demand: candidates.first(), quantityMatched: quantityMatched)
    }

    /**
     * Lines whose cross-dock delivery has already been put away, with the quantity each of them may take from the zone.
     * They are found through the putaways and not through the backordered quantity, which a release clears.
     */
    List<BackorderMatch> findCrossDockedDemand(Requisition backorder) {
        List<ShipmentItem> inboundItems = findInboundItems(backorder)
        Map<String, List<PutawayTask>> completedTasks = inboundItems*.shipment.unique { it.id }.collectEntries {
            [(it.id): putawayTaskService.findCompletedCrossDockTasks(it)]
        }
        inboundItems = inboundItems.findAll { completedTasks[it.shipment.id] }
        if (!inboundItems) {
            return []
        }

        List<String> inboundItemIds = inboundItems*.id
        Map<String, List<PutawayTask>> tasksByProduct = completedTasks.values().flatten()
                .findAll { inboundItemIds.contains(it.shipmentItem.id) }
                .groupBy { it.product.id }
        List<BackorderMatch> crossDocked = demandItems(backorder).groupBy { it.product.id }.collectMany { productId, demands ->
            tasksByProduct[productId] ? shareCrossDockStock(demands, tasksByProduct[productId]) : []
        }

        // The rest was put away outside the zone, so it can only come from ordinary stock
        List<String> crossDockedIds = crossDocked*.demand*.id
        return crossDocked + match(backorder, inboundItems)*.demand.unique { it.id }
                .findAll { !crossDockedIds.contains(it.id) }
                .collect { new BackorderMatch(demand: it, quantityMatched: 0) }
    }

    private List<BackorderMatch> shareCrossDockStock(List<RequisitionItem> demands, List<PutawayTask> tasks) {
        // What a line has already taken stays with it
        int quantityLeft = tasks.sum { it.quantity } - demands.sum { quantityTakenFromCrossDock(it) }

        // A line that is not backordered may be an ordinary one, so it only counts for what the others leave
        return demands.sort { a, b ->
            b.isBackordered() <=> a.isBackordered() ?: remainingDemand(a) <=> remainingDemand(b) ?:
                    a.quantityNotCanceled() <=> b.quantityNotCanceled()
        }.findResults { RequisitionItem demand ->
            int quantityTaken = quantityTakenFromCrossDock(demand)
            int quantityToTake = Math.max(0, Math.min(quantityLeft, demand.quantityNotCanceled() - quantityTaken))
            if (!quantityTaken && !quantityToTake) {
                return null
            }
            quantityLeft -= quantityToTake
            return new BackorderMatch(
                    demand: demand,
                    // The picklist of a backordered line is added to, any other one is rebuilt
                    quantityMatched: demand.isBackordered() ? quantityToTake : quantityToTake + quantityTaken,
                    crossDockedBins: tasks*.destination.unique { it.id })
        }
    }

    private static Integer quantityTakenFromCrossDock(RequisitionItem demand) {
        return demand.picklistItems?.findAll { it.binLocation?.supports(ActivityCode.CROSS_DOCKING) }?.sum { it.quantity } ?: 0
    }

    private static List<ShipmentItem> findInboundItems(Requisition backorder) {
        List<String> productIds = backorder?.requisitionItems*.product*.id?.unique()
        if (!productIds) {
            return []
        }
        return ShipmentItem.createCriteria().list {
            createAlias("backorderItem", "bi", JoinType.LEFT_OUTER_JOIN)
            'in'("product.id", productIds)
            or {
                eq("backorderReference", backorder.requestNumber)
                eq("bi.requisition.id", backorder.id)
            }
        }
    }

    /**
     * Quantity a cross-dock delivery may still cover on a demand line. Only a backordered line is
     * cross-docked, and it is measured against the whole ordered quantity less everything allocated.
     */
    Integer remainingDemand(RequisitionItem demand) {
        if (!demand.isBackordered()) {
            return 0
        }
        Integer quantityOrdered = (demand.quantity ?: 0) - (demand.quantityCanceled ?: 0)
        return Math.max(0, quantityOrdered - (demand.calculateQuantityAllocated() ?: 0))
    }

    /**
     * Inbound items covering the given backorder through either link: the soft reference used before
     * the demand line is resolved, or the direct one once it is.
     */
    Collection<ShipmentItem> findInboundItemsForRequisition(Shipment shipment, Requisition backorder) {
        return shipment.shipmentItems.findAll {
            it.backorderReference == backorder.requestNumber ||
                    it.backorderItem?.requisition?.id == backorder.id
        }
    }

    /**
     * Demand lines for the product that still need cover
     */
    private List<RequisitionItem> candidatesFor(Requisition backorder, Product product,
                                                Map<String, Integer> quantityRemainingByDemand) {
        return demandItems(backorder)
                .findAll { it.product == product && quantityRemainingByDemand[it.id] > 0 }
                .sort { quantityRemainingByDemand[it.id] }
    }

    /**
     * Items that carry demand in their own right. A revised or substituted line keeps its original row
     * on the requisition alongside the row that replaced it, and both report the same quantity, so
     * matching against the original as well would cover the same demand twice and would record the
     * cross-dock allocation against the row that is never picked. Walk down from the original lines
     * and take only the item at the end of each chain.
     */
    private static List<RequisitionItem> demandItems(Requisition backorder) {
        return backorder.initialRequisitionItems.collectMany { RequisitionItem item ->
            item.getEffectiveItems()
        }
    }
}
