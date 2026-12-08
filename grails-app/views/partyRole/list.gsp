
<%@ page import="org.hibernate.Hibernate; org.pih.warehouse.core.PartyRole" %>
<html>
    <head>
        <meta http-equiv="Content-Type" content="text/html; charset=UTF-8" />
        <meta name="layout" content="custom" />
        <g:set var="entityName" value="${warehouse.message(code: 'partyRole.label', default: 'PartyRole')}" />
        <title><warehouse:message code="default.list.label" args="[entityName]" /></title>
    </head>
    <body>
        <div class="body">
            <g:if test="${flash.message}">
            	<div class="message">${flash.message}</div>
            </g:if>
            <div class="list">
            
				<div class="button-bar">
                    <g:link class="button" action="list"><warehouse:message code="default.list.label" args="['partyRole']"/></g:link>
                    <g:link class="button" action="create"><warehouse:message code="default.add.label" args="['partyRole']"/></g:link>
	        	</div>

                <div class="box">
                    <h2><warehouse:message code="default.list.label" args="[entityName]" /></h2>
                    <table>
                        <thead>
                            <tr>
                            
                                <g:sortableColumn property="id" title="${warehouse.message(code: 'partyRole.id.label', default: 'Id')}" />
                            
                                <th><warehouse:message code="partyRole.party.label" default="Party" /></th>
                            
                                <g:sortableColumn property="roleType" title="${warehouse.message(code: 'partyRole.roleType.label', default: 'Role Type')}" />
                            
                                <g:sortableColumn property="startDate" title="${warehouse.message(code: 'partyRole.startDate.label', default: 'Start Date')}" />
                            
                                <g:sortableColumn property="endDate" title="${warehouse.message(code: 'partyRole.endDate.label', default: 'End Date')}" />
                            
                            </tr>
                        </thead>
                        <tbody>
                        <g:each in="${partyRoleInstanceList}" status="i" var="partyRoleInstance">
                            <tr class="${(i % 2) == 0 ? 'odd' : 'even'}">
                            
                                <td><g:link action="edit" id="${partyRoleInstance.id}">${fieldValue(bean: partyRoleInstance, field: "id")}</g:link></td>
                            
                                <%-- A lazy Party association is a Hibernate proxy of Party even when the row is an Organization --%>
                                <td>${Hibernate.unproxy(partyRoleInstance.party)}</td>
                            
                                <td>${fieldValue(bean: partyRoleInstance, field: "roleType")}</td>
                            
                                <td><g:formatDate date="${partyRoleInstance.startDate}" /></td>
                            
                                <td><g:formatDate date="${partyRoleInstance.endDate}" /></td>
                            
                            </tr>
                        </g:each>
                        </tbody>
                    </table>
                </div>
            </div>
            <div class="paginateButtons">
                <g:paginate total="${partyRoleInstanceTotal}" />
            </div>
        </div>
    </body>
</html>
