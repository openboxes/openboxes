%{--
Vendored from org.grails.plugins:quartz-monitor 1.3 (Apache-2.0); the plugin has no Grails 7 release.
Source: github.com/jamescookie/quartz-monitor, tag v1.3 (commit 68301f252243). Changes: this header and the custom layout.
Full license text: src/main/resources/META-INF/licenses/quartz-monitor/LICENSE.txt
--}%
<html>
<head>
    <meta http-equiv="Content-Type" content="text/html; charset=UTF-8"/>
    <meta name="layout" content="custom"/>
    <title>Quartz Jobs - Reschedule</title>
</head>
<body>
<div class="content">
    <div class="nav">
        <span class="menuButton"><a class="home" href="${createLink(uri: '/')}"><g:message code="default.home.label"/></a></span>
    </div>

    <div class="body">
        <g:if test="${flash.message}">
            <div class="message">${flash.message}</div>
        </g:if>
        <h1 id="quartz-title">Reschedule [${trigger.name}]</h1>
        <g:form action="saveCronTrigger">
            <g:hiddenField name="triggerName" value="${trigger.name}"/>
            <g:hiddenField name="triggerGroup" value="${trigger.group}"/>
            <fieldset class="form">
                <div>
                    <label>Cron Expression</label>
                    <span class="required-indicator">*</span>
                    <g:textField name="cronexpression" value="${trigger.cronExpression}"/>
                </div>
            </fieldset>
            <fieldset class="buttons">
                <g:submitButton name="save" value="Reschedule"/>
                <g:actionSubmit action="list" name="cancel" value="Cancel"/>
            </fieldset>
        </g:form>
    </div>
</div>
</body>
</html>
