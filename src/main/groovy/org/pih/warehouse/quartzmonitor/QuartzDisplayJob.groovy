// Vendored from org.grails.plugins:quartz-monitor 1.3 (Apache-2.0); the plugin has no Grails 7 release.
// Source: github.com/jamescookie/quartz-monitor, tag v1.3 (commit 68301f252243). Changes: the package; no Hibernate
// session flush; the job description is no longer used as the display name; the map of the run is not cleared, as
// QuartzMonitorJobFactory passes a new one for every run.
// Full license text: src/main/resources/META-INF/licenses/quartz-monitor/LICENSE.txt
package org.pih.warehouse.quartzmonitor

import grails.plugins.quartz.GrailsJobFactory
import org.quartz.Job
import org.quartz.JobExecutionContext
import org.quartz.JobExecutionException

/**
 * Invokes execute() on the GrailsTaskClassJob instance whilst recording the time.
 */
class QuartzDisplayJob implements Job {
    GrailsJobFactory.GrailsJob job
    Map<String, Object> jobDetails

    QuartzDisplayJob(GrailsJobFactory.GrailsJob job, Map<String, Object> jobDetails) {
        this.job = job
        this.jobDetails = jobDetails
    }

    void execute(final JobExecutionContext context) throws JobExecutionException {
        jobDetails.lastRun = new Date()
        jobDetails.status = "running"
        long start = System.currentTimeMillis()
        try {
            job.execute(context)
            jobDetails.status = "complete"
        } catch (Throwable e) {
            jobDetails.error = e.class.simpleName + ' : ' + e.message
            jobDetails.status = "error"
            if (e instanceof JobExecutionException) {
                throw e
            }
            throw new JobExecutionException(e.message, e)
        } finally {
            jobDetails.duration = System.currentTimeMillis() - start
        }
    }
}
