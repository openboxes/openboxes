package org.pih.warehouse.allocation

import grails.converters.JSON
import grails.gorm.transactions.Transactional
import org.pih.warehouse.requisition.Requisition
import org.springframework.http.HttpStatus

@Transactional
class AllocationApiController {

    AllocationService allocationService

    def allocate() {
        Requisition requisition = Requisition.get(params.id)
        if (!requisition) {
            render(status: HttpStatus.NOT_FOUND.value(),
                    [errorCode: 404, errorMessage: "Requisition not found for id: ${params.id}"] as JSON)
            return
        }

        try {
            def jsonBody = request.JSON ?: [:]
            AllocationMode mode = (jsonBody.mode as AllocationMode) ?: AllocationMode.AUTO
            List<AllocationSourceStrategy> strategies = parseStrategies(jsonBody.strategies)

            List<AllocationResult> results = allocationService.allocate(requisition, mode, strategies)
            allocationService.completeAllocation(requisition, results.any { it.suggestedItems || it.prepickItems })

            render([data: results] as JSON)
        } catch (Exception e) {
            render(status: HttpStatus.INTERNAL_SERVER_ERROR.value(),
                    [errorCode: 500, errorMessage: e.message] as JSON)
        }
    }

    def deallocate() {
        Requisition requisition = Requisition.get(params.id)
        if (!requisition) {
            render(status: HttpStatus.NOT_FOUND.value(),
                    [errorCode: 404, errorMessage: "Requisition not found for id: ${params.id}"] as JSON)
            return
        }

        try {
            allocationService.deallocate(requisition)
            render(status: HttpStatus.NO_CONTENT.value())
        } catch (Exception e) {
            render(status: HttpStatus.INTERNAL_SERVER_ERROR.value(),
                    [errorCode: 500, errorMessage: e.message] as JSON)
        }
    }

    def pauseAutoAllocation() {
        updateAutoAllocationPause { Requisition requisition -> allocationService.pauseAutoAllocation(requisition) }
    }

    def resumeAutoAllocation() {
        updateAutoAllocationPause { Requisition requisition -> allocationService.resumeAutoAllocation(requisition) }
    }

    private void updateAutoAllocationPause(Closure action) {
        Requisition requisition = Requisition.get(params.id)
        if (!requisition) {
            render(status: HttpStatus.NOT_FOUND.value(),
                    [errorCode: 404, errorMessage: "Requisition not found for id: ${params.id}"] as JSON)
            return
        }

        try {
            action.call(requisition)
            render([data: [
                    id                          : requisition.id,
                    autoAllocationPausedManually: requisition.autoAllocationPausedManually ?: false,
                    autoAllocationPaused        : requisition.autoAllocationPaused,
                    allocationAttemptCount      : requisition.allocationAttemptCount,
                    maxAutoAllocationAttempts   : requisition.maxAutoAllocationAttempts,
            ]] as JSON)
        } catch (IllegalArgumentException e) {
            render(status: HttpStatus.BAD_REQUEST.value(), [errorCode: 400, errorMessage: e.message] as JSON)
        } catch (Exception e) {
            render(status: HttpStatus.INTERNAL_SERVER_ERROR.value(),
                    [errorCode: 500, errorMessage: e.message] as JSON)
        }
    }

    private static List<AllocationSourceStrategy> parseStrategies(def strategies) {
        if (!strategies) {
            return []
        }
        return strategies.collect { String strategy ->
            try {
                return AllocationSourceStrategy.valueOf(strategy)
            } catch (IllegalArgumentException e) {
                return null
            }
        }.findAll { it != null }
    }
}
