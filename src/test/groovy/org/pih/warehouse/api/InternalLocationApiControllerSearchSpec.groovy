/**
 * Copyright (c) 2012 Partners In Health.  All rights reserved.
 * The use and distribution terms for this software are covered by the
 * Eclipse Public License 1.0 (http://opensource.org/licenses/eclipse-1.0.php)
 * which can be found in the file epl-v10.html at the root of this distribution.
 * By using this software in any fashion, you are agreeing to be bound by
 * the terms of this license.
 * You must not remove this notice, or any other, from this software.
 **/
package org.pih.warehouse.api

import grails.testing.gorm.DataTest
import grails.testing.web.controllers.ControllerUnitTest
import org.pih.warehouse.core.LocationService
import spock.lang.Specification
import spock.lang.Unroll

/**
 * The internal location search is both a typeahead (a typed term of at least openboxes.typeahead.minLength) and a
 * paged list of internal locations (no term, e.g. the zone and bin tables of the location configuration wizard).
 */
class InternalLocationApiControllerSearchSpec extends Specification implements ControllerUnitTest<InternalLocationApiController>, DataTest {

    Closure doWithConfig() {{ config ->
        config.openboxes.typeahead.minLength = 3
    }}

    void setup() {
        controller.locationService = Mock(LocationService)
    }

    @Unroll
    void "search should list the locations when the search term is #description"() {
        given:
        params['parentLocation.id'] = "facility-1"
        if (searchTerm != null) {
            params.searchTerm = searchTerm
        }

        when:
        controller.search()

        then:
        1 * controller.locationService.searchInternalLocations({ Map p -> !p.searchTerm }, _) >> []
        response.status == 200
        response.json.data == []

        where:
        searchTerm | description
        null       | "missing"
        ""         | "empty"
        "  "       | "blank"
    }

    @Unroll
    void "search should return nothing without searching when the typed term '#searchTerm' is shorter than the minimum"() {
        given:
        params.searchTerm = searchTerm

        when:
        controller.search()

        then:
        0 * controller.locationService.searchInternalLocations(_, _)
        response.json.data == []
        response.json.totalCount == 0

        where:
        searchTerm << ["a", "ab", " ab "]
    }

    void "search should search with a typed term of the minimum length and not limit the results"() {
        given:
        params.searchTerm = "abc"

        when:
        controller.search()

        then:
        1 * controller.locationService.searchInternalLocations({ Map p -> p.searchTerm == "abc" && !p.max }, _) >> []
    }

    void "search should limit the results to the default page size when listing without a term and without max"() {
        given:
        params['parentLocation.id'] = "facility-1"

        when:
        controller.search()

        then:
        1 * controller.locationService.searchInternalLocations({ Map p -> p.max == InternalLocationApiController.DEFAULT_LIST_MAX }, _) >> []
    }

    void "search should keep the requested page when listing without a term"() {
        given:
        params['parentLocation.id'] = "facility-1"
        params.max = "10"
        params.offset = "20"

        when:
        controller.search()

        then:
        1 * controller.locationService.searchInternalLocations({ Map p -> p.max == "10" && p.offset == "20" }, _) >> []
    }
}
