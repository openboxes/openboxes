// Vendored from org.grails.plugins:quartz-monitor 1.3 (Apache-2.0); the plugin has no Grails 7 release.
// Source: github.com/jamescookie/quartz-monitor, tag v1.3 (commit 68301f252243). Changes: the package; runs are
// recorded per job (JobKey) in a new map per run instead of per trigger name; no Hibernate session flush.
// Full license text: src/main/resources/META-INF/licenses/quartz-monitor/LICENSE.txt
package org.pih.warehouse.quartzmonitor

import grails.plugins.quartz.GrailsJobFactory
import org.quartz.JobKey
import org.quartz.spi.TriggerFiredBundle

import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.ConcurrentMap

/**
 * Enhances GrailsJobFactory.
 *
 * @author James Cook
 * @since 0.1
 */
class QuartzMonitorJobFactory extends GrailsJobFactory {

    /**
     * The latest started run of each Grails job: lastRun, status (running, complete or error), duration and error.
     */
    static final ConcurrentMap<JobKey, Map<String, Object>> jobRuns = new ConcurrentHashMap<JobKey, Map<String, Object>>()

    @Override
    protected createJobInstance(TriggerFiredBundle bundle) {
        def job = super.createJobInstance(bundle)
        if (!(job instanceof GrailsJobFactory.GrailsJob)) {
            return job
        }

        Map<String, Object> map = new ConcurrentHashMap<String, Object>()
        jobRuns[bundle.jobDetail.key] = map

        return new QuartzDisplayJob((GrailsJobFactory.GrailsJob) job, map)
    }
}
