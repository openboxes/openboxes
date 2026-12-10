/**
 * Copyright (c) 2012 Partners In Health.  All rights reserved.
 * The use and distribution terms for this software are covered by the
 * Eclipse Public License 1.0 (http://opensource.org/licenses/eclipse-1.0.php)
 * which can be found in the file epl-v10.html at the root of this distribution.
 * By using this software in any fashion, you are agreeing to be bound by
 * the terms of this license.
 * You must not remove this notice, or any other, from this software.
 **/
package org.pih.warehouse.api.picking

import grails.converters.JSON
import grails.rest.RestfulController
import grails.validation.ValidationException
import org.pih.warehouse.auth.AuthService
import org.pih.warehouse.core.Location
import org.pih.warehouse.core.RoleType
import org.pih.warehouse.core.UserService
import org.pih.warehouse.picking.PickTask
import org.pih.warehouse.picking.PickTaskService
import org.pih.warehouse.picking.StagingLocationNotFoundException
import org.springframework.http.HttpStatus

class PickTaskApiController extends RestfulController<PickTask> {

    static responseFormats = ['json']
    static allowedMethods = [
            search: 'GET',
            counts: 'GET',
            read: 'GET',
            patch: 'PATCH',
            drop: 'PATCH',
            dropContainer: 'PATCH',
            reallocate: 'POST'
    ]

    PickTaskService pickTaskService
    UserService userService

    PickTaskApiController() {
        super(PickTask)
    }

    def search(SearchPickTaskCommand command) {
        log.info "Pick tasks search params " + params

        Location facility = facilityFor(RoleType.ROLE_BROWSER)
        if (!facility) {
            return
        }
        command.facility = facility
        if (command.hasErrors()) {
            throw new ValidationException("Validation errors", command.errors)
        }

        Integer max = params.int('max') ?: 100
        Integer offset = params.int('offset') ?: 0

        def tasks = pickTaskService.search(command, params)
        pickTaskService.populateOrderStagedLocations(tasks)

        render ([
                data: tasks,
                totalCount: tasks.totalCount,
                max: max,
                offset: offset
        ] as JSON)
    }

    def counts(SearchPickTaskCommand command) {
        Location facility = facilityFor(RoleType.ROLE_BROWSER)
        if (!facility) {
            return
        }
        command.facility = facility
        if (command.hasErrors()) {
            throw new ValidationException("Validation errors", command.errors)
        }

        def data = pickTaskService.countOrdersByDeliveryType(command)

        render([data: data] as JSON)
    }

    def read(String id) {
        Location facility = facilityFor(RoleType.ROLE_BROWSER)
        if (!facility) {
            return
        }
        PickTask task = pickTaskService.get(id, facility)
        if (!task) {
            render (status: HttpStatus.NOT_FOUND.value(), [errorCode: 404, message: "Pick task not found"] as JSON)
            return
        }
        pickTaskService.populateOrderStagedLocations([task])

        render ([data: task.toJson()] as JSON)
    }

    def patch() {
        Location facility = facilityFor(RoleType.ROLE_ASSISTANT)
        if (!facility) {
            return
        }
        def jsonBody = request.JSON ?: [:]

        PickTask task = pickTaskService.patch(params.id, jsonBody, facility)
        if (!task) {
            return render(status: HttpStatus.NOT_FOUND.value())
        }
        pickTaskService.populateOrderStagedLocations([task])

        render([data: task.toJson()] as JSON)
    }

    def reallocate() {
        Location facility = facilityFor(RoleType.ROLE_ASSISTANT)
        if (!facility) {
            return
        }
        def jsonBody = request.JSON ?: [:]

        PickTask task = pickTaskService.get(params.id, facility)
        if (!task) {
            render (status: HttpStatus.NOT_FOUND.value(), [errorCode: 404, message: "Pick task not found"] as JSON)
            return
        }

        List<PickTask> newTasks = pickTaskService.reallocate(task, jsonBody.picklistItems as List)
        pickTaskService.populateOrderStagedLocations(newTasks)

        render([data: newTasks.collect { it.toJson() }] as JSON)
    }

    def drop(DropPickTaskCommand command) {
        Location facility = facilityFor(RoleType.ROLE_ASSISTANT)
        if (!facility) {
            return
        }
        if (isBlank(command.stagingLocationId)) {
            render(status: HttpStatus.BAD_REQUEST.value(),
                    [errorCode: 400, errorMessage: "Staging location is required"] as JSON)
            return
        }
        // Validated here rather than relying on the automatic pass: the facility comes from the URL,
        // which is not part of the binding source for a request carrying a JSON body.
        command.facility = facility
        if (!command.validate()) {
            throw new ValidationException("Validation errors", command.errors)
        }

        try {
            pickTaskService.dropToStaging(command)
        } catch (StagingLocationNotFoundException e) {
            log.info "Drop at facility ${facility.id} rejected: ${e.message}"
            render(status: HttpStatus.NOT_FOUND.value(), [errorCode: 404, errorMessage: e.message] as JSON)
            return
        }
        render status: 200
    }

    /**
     * Deprecated: drops a whole outbound container. Kept for mobile app versions released before
     * the scoped drop endpoint; remove once they are no longer in use.
     */
    def dropContainer() {
        Location facility = facilityFor(RoleType.ROLE_ASSISTANT)
        if (!facility) {
            return
        }
        def jsonBody = request.JSON ?: [:]
        String outboundContainerId = params.outboundContainerId
        Location outboundContainer = pickTaskService.findOutboundContainer(outboundContainerId, facility)
        if (!outboundContainer) {
            render(status: HttpStatus.NOT_FOUND.value(),
                    [errorCode: 404, errorMessage: "Outbound container ${outboundContainerId} not found"] as JSON)
            return
        }
        if (jsonBody.action == 'drop' && isBlank(jsonBody.stagingLocationId)) {
            render(status: HttpStatus.BAD_REQUEST.value(),
                    [errorCode: 400, errorMessage: "Staging location is required"] as JSON)
            return
        }
        try {
            pickTaskService.drop(outboundContainer, jsonBody)
        } catch (StagingLocationNotFoundException e) {
            log.info "Drop of ${outboundContainer.locationNumber} at facility ${facility.id} rejected: ${e.message}"
            render(status: HttpStatus.NOT_FOUND.value(), [errorCode: 404, errorMessage: e.message] as JSON)
            return
        }
        render status: 200
    }

    // Missing, JSON null (Grails' JSONObject holds it as a Java null) or only whitespace.
    private static boolean isBlank(Object value) {
        return value == null || !value.toString().trim()
    }

    /**
     * The facility in the request URL, when the signed-in user holds at least the given role there (globally or at
     * that facility). Otherwise renders 404 (unknown facility) or 403 and returns null.
     */
    private Location facilityFor(RoleType minimumRole) {
        Location facility = params.facility ? Location.get(params.facility as String) : null
        if (!facility) {
            render(status: HttpStatus.NOT_FOUND.value(), [errorCode: 404, errorMessage: "Facility ${params.facility} not found"] as JSON)
            return null
        }
        if (!userService.isUserInRoleAtLocation(AuthService.currentUser, facility, minimumRole)) {
            render(status: HttpStatus.FORBIDDEN.value(), [errorCode: 403, errorMessage: "Access denied"] as JSON)
            return null
        }
        return facility
    }
}
