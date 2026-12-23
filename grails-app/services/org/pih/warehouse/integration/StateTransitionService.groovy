/**
* Copyright (c) 2012 Partners In Health.  All rights reserved.
* The use and distribution terms for this software are covered by the
* Eclipse Public License 1.0 (http://opensource.org/licenses/eclipse-1.0.php)
* which can be found in the file epl-v10.html at the root of this distribution.
* By using this software in any fashion, you are agreeing to be bound by
* the terms of this license.
* You must not remove this notice, or any other, from this software.
**/
package org.pih.warehouse.integration

import org.grails.web.json.JSONObject
import org.pih.warehouse.api.StockMovement

import org.pih.warehouse.inventory.StockMovementStatusCode
import org.pih.warehouse.picklist.Picklist
import org.pih.warehouse.requisition.Requisition
import org.pih.warehouse.requisition.RequisitionStatus

class StateTransitionService {

    def stockMovementService

    def requisitionService

    // Candidate id -> number of the poll that last handed it off
    private final Map<String, Long> lastHandOff = [:]

    private long poll = 0

    static class PickedPoll {
        List<String> ids
        int candidates
    }

    /**
     * The next batch of requisitions with a fully picked picklist for the state transition job: candidates
     * never handed off first (oldest first), then the ones handed off longest ago. A requisition that is
     * no longer a candidate is forgotten.
     */
    synchronized PickedPoll nextRequisitionIdsForPicked(int batchSize) {
        poll++
        List<String> candidates = requisitionService.findRequisitionIdsWithFullyPickedPicklist()
        lastHandOff.keySet().retainAll(candidates as Set)
        // stable sort: the order of the query is kept among equal keys
        List<String> batch = candidates.sort(false) { String id -> lastHandOff[id] ?: 0L }.take(batchSize)
        batch.each { String id -> lastHandOff[id] = poll }
        return new PickedPoll(ids: batch, candidates: candidates.size())
    }

    def triggerStockMovementStatusUpdate(StockMovement stockMovement) {

        Requisition requisition = stockMovement?.requisition
        Picklist picklist = stockMovement?.requisition?.picklist

        // Picklist and/or requisition is not ready to be checked
        if (!picklist || !requisition) {
            return
        }

        // If requisition is in picking and is fully picked, then transition to PICKED status
        if (requisition.status == RequisitionStatus.PICKING) {
            if (!picklist?.picklistItems?.empty) {
                if (picklist.isFullyPicked) {
                    log.info "Stock movement ${stockMovement.identifier} has been picked"
                    stockMovementService.transitionRequisitionBasedStockMovement(stockMovement, [status: StockMovementStatusCode.PICKED] as JSONObject)
                }
            }
        }
    }
}

