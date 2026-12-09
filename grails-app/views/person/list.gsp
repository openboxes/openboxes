
<%@ page import="org.hibernate.Hibernate; org.pih.warehouse.core.Person" %>
<html>
    <head>
        <meta http-equiv="Content-Type" content="text/html; charset=UTF-8" />
        <meta name="layout" content="custom" />
        <title><warehouse:message code="person.list.label"/></title>
    </head>
    <body>
        <div class="body">
            <g:if test="${flash.message}">
            	<div class="message" role="status" aria-label="message">${flash.message}</div>
            </g:if>

            <div class="list dialog">

				<div class="buttonBar">
	            	<span class="linkButton">
	            		<g:link class="list" action="list"><warehouse:message code="default.list.label" args="[warehouse.message(code:'persons.label').toLowerCase()]"/></g:link>
	            	</span>
	            	<span class="linkButton">
	            		<g:link class="new" action="create"><warehouse:message code="default.add.label" args="[warehouse.message(code:'person.label').toLowerCase()]"/></g:link>
	            	</span>
            	</div>

	            <div class="box">
                    <h2><g:message code="default.list.label" args="[g.message(code:'persons.label')]"/></h2>
                    <g:form action="list" method="get">
                        <div class="filter">
                            <label><warehouse:message code="default.search.label"/></label>
                            <g:textField name="q" size="45" value="${params.q}" class="text" data-testid="person-search-field" />
                            <button type="submit" class="button"><img
                                src="${resource(dir:'images/icons/silk',file:'zoom.png')}" style="vertical-align: middle;"
                                alt="Save" /> ${warehouse.message(code: 'default.button.find.label')}
                            </button>
                        </div>
                    </g:form>
                    <table>
                        <thead>
                            <tr>

                                <g:sortableColumn property="active" title="${warehouse.message(code: 'user.active.label')}" params="${params}" />

                                <g:sortableColumn property="lastName" title="${warehouse.message(code: 'default.name.label')}" params="${params}" />

                                <g:sortableColumn property="title" title="${warehouse.message(code: 'person.title.label')}" params="${params}" />

                                <g:sortableColumn property="type" title="${warehouse.message(code: 'person.type.label')}" params="${params}" />

                                <g:sortableColumn property="email" title="${warehouse.message(code: 'person.email.label')}" params="${params}" />

                                <g:sortableColumn property="phoneNumber" title="${warehouse.message(code: 'person.phoneNumber.label')}" params="${params}" />

                                <th><g:message code="default.actions.label"/></th>
                            </tr>
                        </thead>
                        <tbody>
                        <g:each in="${personInstanceList}" status="i" var="personInstance">
                            <tr class="${(i % 2) == 0 ? 'odd' : 'even'}">

                                <td>
                                    <g:if test="${personInstance?.active }">
                                        <span class="active"><warehouse:message code="default.yes.label"/></span></g:if>
                                    <g:else><span class="inactive"><warehouse:message code="default.no.label"/></span></g:else>
                                </td>

                                <td>
                                    <g:link action="edit" id="${personInstance.id}">
                                        ${fieldValue(bean: personInstance, field: "name")}
                                    </g:link>
                                </td>

                                <td>${fieldValue(bean: Hibernate.unproxy(personInstance), field: "title")}</td>

                                <td>
                                    ${warehouse.message(code: (personInstance.class.simpleName.toLowerCase() + '.label'))}
                                </td>

                                <td>
                                    <g:if test="${grailsApplication.config.openboxes.anonymize.enabled}">
                                        ${util.StringUtil.mask(personInstance?.email)}
                                    </g:if>
                                    <g:else>
                                        ${fieldValue(bean: personInstance, field: "email")}
                                    </g:else>
                                </td>

                                <td>${fieldValue(bean: personInstance, field: "phoneNumber")}</td>

                                <td>
                                    <g:link controller="person" action="delete" id="${personInstance?.id}">
                                        <g:message code="default.button.delete.label"/>
                                    </g:link>
                                </td>
                            </tr>
                        </g:each>
                        </tbody>
                    </table>
                </div>
            </div>
            <div class="paginateButtons">
                <g:paginate total="${personInstanceTotal}" params="${params}" />
            </div>
        </div>
    </body>
</html>
