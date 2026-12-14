package org.pih.warehouse.user

import grails.testing.gorm.DataTest
import grails.testing.web.controllers.ControllerUnitTest
import spock.lang.Specification

import org.pih.warehouse.auth.OidcService
import org.pih.warehouse.core.User

class AuthControllerLogoutSpec extends Specification implements ControllerUnitTest<AuthController>, DataTest {

    OidcService oidcService = Mock()

    void setupSpec() {
        mockDomain(User)
    }

    void setup() {
        controller.oidcService = oidcService
        Expando messageTagLib = new Expando()
        messageTagLib.message = { Map attrs -> attrs.code }
        controller.metaClass.warehouse = messageTagLib
        session.user = new User(username: "ada")
    }

    void "logout also logs out at the provider when the user signed in with single sign-on"() {
        given:
        session[OidcController.ID_TOKEN_SESSION_KEY] = "the.id.token"

        when:
        controller.logout()

        then:
        1 * oidcService.buildLogoutUri("the.id.token", { URI uri -> uri.toString().endsWith("/auth/login") }) >>
                new URI("https://sso.example.org/logout?id_token_hint=the.id.token")
        response.redirectedUrl == "https://sso.example.org/logout?id_token_hint=the.id.token"
    }

    void "logout returns to the login page when there is no provider session to end"() {
        when:
        controller.logout()

        then:
        1 * oidcService.buildLogoutUri(null, _) >> null
        response.redirectedUrl == "/auth/login"
    }
}
