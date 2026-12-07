// Vendored from org.grails.plugins:quartz-monitor 1.3 (Apache-2.0); the plugin has no Grails 7 release.
// Source: github.com/jamescookie/quartz-monitor, tag v1.3 (commit 68301f252243). Changes: the package; no Hibernate
// session flush.
// Full license text: src/main/resources/META-INF/licenses/quartz-monitor/LICENSE.txt
package org.pih.warehouse.quartzmonitor

import grails.plugins.quartz.GrailsJobFactory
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

    static final ConcurrentMap<String, Map<String, Object>> jobRuns = new ConcurrentHashMap<String, Map<String, Object>>()

    @Override
    protected createJobInstance(TriggerFiredBundle bundle) {
        String uniqueTriggerName = bundle.trigger.key.name
        def job = super.createJobInstance(bundle)
        if (!(job instanceof GrailsJobFactory.GrailsJob)) {
            return job
        }

        Map<String, Object> map = jobRuns[uniqueTriggerName]
        if (map == null) {
            jobRuns[uniqueTriggerName] = map = new ConcurrentHashMap<String, Object>()
        }

        return new QuartzDisplayJob((GrailsJobFactory.GrailsJob) job, map)
    }
}
