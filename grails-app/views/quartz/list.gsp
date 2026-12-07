%{--
Copy of quartz/list.gsp from quartz-monitor 1.3, which is vendored in org.pih.warehouse.quartzmonitor.
Modified to link to the jobs/show action, to use the custom layout and the vendored assets, and to always show the
trigger names (as quartz.monitor.showTriggerNames did on Grails 3). The ticking clock is left out.
Full license text: src/main/resources/META-INF/licenses/quartz-monitor/LICENSE.txt
--}%

<%@ page import="org.quartz.Trigger" %>
<html>
<head>
	<meta http-equiv="Content-Type" content="text/html; charset=UTF-8" />
	<meta name="layout" content="custom" />
	<title>Quartz Jobs</title>
	<asset:javascript src="quartz-monitor/quartz-monitor-main.js"/>
	<asset:stylesheet src="quartz-monitor/quartz-monitor-main.css"/>
	<asset:javascript src="quartz-monitor/jquery.countdown.js" />
	<asset:javascript src="quartz-monitor/jquery.color.js" />
	<asset:stylesheet src="quartz-monitor/jquery.countdown.css"/>
</head>
<body>
<div class="nav">
	<span class="menuButton"><a class="home" href="${createLink(uri: '/')}"><g:message code="default.home.label"/></a></span>
</div>
<div class="body">
	<h1 id="quartz-title">
		Quartz Jobs
		<g:if test="${schedulerInStandbyMode}">
			<a href="<g:createLink action="startScheduler"/>"><asset:image class="quartz-tooltip" data-tooltip="Start scheduler" src="quartz-monitor/play-all.png" /></a>
		</g:if>
		<g:else>
			<a href="<g:createLink action="stopScheduler"/>"><asset:image class="quartz-tooltip" data-tooltip="Pause scheduler" src="quartz-monitor/pause-all.png" /></a>
		</g:else>
	</h1>
	<g:if test="${flash.message}">
		<div class="message" role="status" aria-label="message">${flash.message}</div>
	</g:if>
	<div id="clock" data-time="${now.time}">
		<h3>Current Time: ${now}</h3>
	</div>
	<div class="list">
		<table id="quartz-jobs">
			<thead>
			<tr>
				<th>Name</th>
				<th>Trigger Name</th>
				<th>Last Run</th>
				<th class="quartz-to-hide">Result</th>
				<th>Next Scheduled Run</th>
				<th>Actions</th>
			</tr>
			</thead>
			<tbody>
			<g:each in="${jobs}" status="i" var="job">
				<tr class="${(i % 2) == 0 ? 'odd' : 'even'}">
					<td><g:link controller="jobs" action="show" id="${job.name}">${job.name}</g:link></td>
					<td>${job.trigger?.name}</td>
					<g:set var="tooltip">${(job.error ? "Job threw exception: " + job.error + ". " : "") + (job.duration >= 0 ? "Job ran in: " + job.duration + "ms" : "")}</g:set>
					<td class="quartz-tooltip quartz-status ${job.status?:"not-run"}" data-tooltip="${tooltip}">${job.lastRun}</td>
					<td class="quartz-to-hide">${tooltip}</td>
					<g:if test="${schedulerInStandbyMode || job.triggerStatus == Trigger.TriggerState.PAUSED}">
						<td class="hasCountdown countdown_amount">Paused</td>
					</g:if>
					<g:else>
						<td class="quartz-countdown" data-next-run="${job.trigger?.nextFireTime?.time ?: ""}">${job.trigger?.nextFireTime}</td>
					</g:else>
					<td class="quartz-actions">
						<g:if test="${job.status != 'running'}">
							<g:if test="${job.trigger}">
								<a href="<g:createLink action="stop" params="[jobName:job.name, triggerName:job.trigger.name, triggerGroup:job.trigger.group]"/>"><asset:image class="quartz-tooltip" data-tooltip="Stop job from running again" src="quartz-monitor/stop.png"/></a>
								<g:if test="${job.triggerStatus == Trigger.TriggerState.PAUSED}">
									<a href="<g:createLink action="resume" params="[jobName:job.name, jobGroup:job.group]"/>"><asset:image class="quartz-tooltip" data-tooltip="Resume job schedule" src="quartz-monitor/resume.png"/></a>
								</g:if>
								<g:elseif test="${job.trigger.mayFireAgain()}">
									<a href="<g:createLink action="pause" params="[jobName:job.name, jobGroup:job.group]"/>"><asset:image class="quartz-tooltip" data-tooltip="Pause job schedule" src="quartz-monitor/pause.png"/></a>
								</g:elseif>
							</g:if>
							<g:else>
								<a href="<g:createLink action="start" params="[jobName:job.name, jobGroup:job.group]"/>"><asset:image class="quartz-tooltip" data-tooltip="Start job schedule" src="quartz-monitor/start.png"/></a>
							</g:else>
							<a href="<g:createLink action="runNow" params="[jobName:job.name, jobGroup:job.group]"/>"><asset:image class="quartz-tooltip" data-tooltip="Run now" src="quartz-monitor/run.png"/></a>
							<g:if test="${job.trigger instanceof org.quartz.CronTrigger}">
								<a href="<g:createLink action="editCronTrigger" params="[triggerName:job.trigger.name, triggerGroup:job.trigger.group]"/>"><asset:image class="quartz-tooltip" data-tooltip="Reschedule" src="quartz-monitor/reschedule.png"/></a>
							</g:if>
						</g:if>
					</td>
				</tr>
			</g:each>
			</tbody>
		</table>
	</div>
</div>
</body>
</html>
