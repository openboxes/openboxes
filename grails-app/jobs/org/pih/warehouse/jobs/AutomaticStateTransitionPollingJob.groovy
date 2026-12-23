package org.pih.warehouse.jobs

import grails.util.Holders
import org.pih.warehouse.integration.StateTransitionService
import org.quartz.JobExecutionContext

class AutomaticStateTransitionPollingJob {

    static final int DEFAULT_BATCH_SIZE = 200

    def stateTransitionService

    def sessionRequired = false

    static concurrent = false

    static triggers = {
        cron name: JobUtils.getCronName(AutomaticStateTransitionPollingJob),
        cronExpression: JobUtils.getCronExpression(AutomaticStateTransitionPollingJob)
    }

    def execute(JobExecutionContext context) {
        if (!Holders.config.openboxes.jobs.automaticStateTransitionPollingJob.enabled) {
            log.info "Automatic state transition job is disabled"
            return
        }

        int batchSize = getBatchSize()
        StateTransitionService.PickedPoll picked = stateTransitionService.nextRequisitionIdsForPicked(batchSize)
        picked.ids.each { String id ->
            log.debug "Trigger automatic state transition job for requisition ${id}"
            AutomaticStateTransitionJob.triggerNow([id: id])
        }

        String summary = "Handed off ${picked.ids.size()} of ${picked.candidates} fully picked requisitions in PICKING to the state transition job"
        if (picked.candidates > picked.ids.size()) {
            log.warn "${summary} (batchSize ${batchSize})"
        } else {
            log.info summary
        }
    }

    static int getBatchSize() {
        def value = Holders.config.openboxes.jobs.automaticStateTransitionPollingJob.batchSize
        Integer batchSize = value instanceof Number ? value.intValue() : (value instanceof String && value.isInteger() ? value.toInteger() : null)
        return (batchSize != null && batchSize > 0) ? batchSize : DEFAULT_BATCH_SIZE
    }
}
