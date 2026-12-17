package org.pih.warehouse.jobs

import grails.util.Holders
import org.pih.warehouse.allocation.AllocationResult
import org.pih.warehouse.allocation.AllocationSourceStrategy
import org.pih.warehouse.allocation.BackorderMatch
import org.pih.warehouse.requisition.Requisition
import org.pih.warehouse.requisition.RequisitionStatus
import org.pih.warehouse.shipping.Shipment
import org.pih.warehouse.shipping.ShipmentItem
import org.quartz.JobExecutionContext

class AutomaticBackorderReallocationJob {

    def shipmentService
    def allocationService
    def stockMovementService
    def putawayTaskService
    def backorderMatchingService

    def sessionRequired = false

    def execute(JobExecutionContext context) {
        if (!Holders.config.openboxes.jobs.automaticBackorderReallocationJob.enabled) {
            log.info"Backorder re-allocation job is disabled"
            return
        }

        String shipmentId = context.mergedJobDataMap.get('shipmentId')
        if (shipmentId) {
            try {
                Shipment shipment = shipmentService.getShipmentInstance(shipmentId)
                if (!shipment) {
                    log.warn("Shipment ${shipmentId} not found, skipping")
                    return
                }
                if (shipment.shipmentItems?.any { it.backorderItem || it.backorderReference }) {
                    if (!putawayTaskService.isCrossDockPutawayCompleted(shipment)) {
                        log.info("Shipment ${shipmentId} has no completed cross-dock putaway yet, " +
                                "allocation is deferred until the stock reaches the cross-dock zone")
                        return
                    }
                    log.info("Handle backorder re-allocation for shipment ${shipmentId}")
                    def backorderItems = shipment.shipmentItems?.findAll { it.backorderReference || it.backorderItem }

                    List<AllocationSourceStrategy> strategies = []
                    Set<Requisition> backorders = []
                    backorderItems.forEach { ShipmentItem it ->
                        def backorderedRequisition = it.backorderItem?.requisition
                        if (!backorderedRequisition) {
                            backorderedRequisition = Requisition.findByRequestNumber(it.backorderReference)
                        }
                        if (backorderedRequisition) {
                            backorders.add(backorderedRequisition)
                        }
                    }

                    backorders.forEach { Requisition requisition ->
                        if (requisition.autoAllocationRequested) {
                            releaseCrossDockDemand(shipment, requisition, strategies)
                        }
                    }
                }
            } catch (Exception e) {
                log.error("Error processing shipment ${shipmentId}", e)
            }
        }
    }

    /**
     * Allocates a backorder once its cross-dock stock has landed in the cross-dock zone. The
     * quantity covered by the sales link comes from that zone, anything still missing may be taken
     * from ordinary stock, and whatever is left over stays backordered so the order waits for the
     * next delivery. An order that is not allocated yet is allocated as a whole or not at all.
     */
    private void releaseCrossDockDemand(Shipment shipment, Requisition requisition, List<AllocationSourceStrategy> strategies) {
        List<BackorderMatch> matches = backorderMatchingService.match(
                requisition, backorderMatchingService.findInboundItemsForRequisition(shipment, requisition))
        Set<String> demandItemIds = matches.collect { it.demand?.id }.findAll() as Set

        if (!demandItemIds) {
            log.info("No demand covered by shipment ${shipment.shipmentNumber} on ${requisition.requestNumber}")
            return
        }

        if (requisition.status < RequisitionStatus.PICKING) {
            AutomaticAllocationJob.triggerNow([requisitionId: requisition.id])
            return
        }

        List<AllocationResult> results = backorderMatchingService.findCrossDockedDemand(requisition)
                .findAll { demandItemIds.contains(it.demand.id) }
                .findResults { allocationService.releaseCrossDockedLine(it, strategies) }

        if (results.any { it.suggestedItems }) {
            stockMovementService.updateRequisitionStatus(requisition.id, RequisitionStatus.PICKING)
        }
    }
}
