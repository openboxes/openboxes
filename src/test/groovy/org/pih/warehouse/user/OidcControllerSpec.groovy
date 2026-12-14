package org.pih.warehouse.user

import com.nimbusds.oauth2.sdk.AuthorizationCode
import com.nimbusds.oauth2.sdk.pkce.CodeVerifier
import com.nimbusds.openid.connect.sdk.Nonce
import grails.testing.gorm.DataTest
import grails.testing.web.controllers.ControllerUnitTest
import spock.lang.Specification
import testutil.MessageLocalizerStub

import org.pih.warehouse.auth.OidcLoginException
import org.pih.warehouse.auth.OidcService
import org.pih.warehouse.core.Location
import org.pih.warehouse.core.LocationRole
import org.pih.warehouse.core.Role
import org.pih.warehouse.core.User

class OidcControllerSpec extends Specification implements ControllerUnitTest<OidcController>, DataTest {

    static final String PENDING = OidcController.PENDING_LOGIN_SESSION_KEY

    OidcService oidcService = Mock()
    User user

    void setupSpec() {
        mockDomains(Location, LocationRole, Role, User)
    }

    void setup() {
        controller.oidcService = oidcService
        controller.messageLocalizer = MessageLocalizerStub.MESSAGE_LOCALIZER_STUB
        oidcService.enabled >> true
        user = new User(username: "ada", email: "ada@example.org", firstName: "Ada", lastName: "Lovelace",
                password: "secret123", active: true, timezone: "Europe/Berlin").save(validate: false, flush: true)
    }

    private void startPendingLogin(Map overrides = [:]) {
        session[PENDING] = [state: "the-state", nonce: "the-nonce", codeVerifier: new CodeVerifier().value,
                            browserTimezone: "America/Chicago"] + overrides
    }

    void "login returns 404 when single sign-on is disabled"() {
        when:
        controller.login()

        then:
        oidcService.enabled >> false
        response.status == 404
    }

    void "login remembers state, nonce and PKCE verifier and redirects to the provider"() {
        given:
        params.browserTimezone = "America/Chicago"

        when:
        controller.login()

        then:
        1 * oidcService.buildAuthorizationUri(_, _, _, _) >> { URI redirectUri, state, nonce, verifier ->
            assert redirectUri.toString().endsWith("/oidc/callback")
            new URI("https://sso.example.org/auth?state=${state.value}")
        }
        response.redirectedUrl.startsWith("https://sso.example.org/auth?state=")
        Map pending = session[PENDING] as Map
        response.redirectedUrl.endsWith("state=${pending.state}")
        pending.nonce
        pending.codeVerifier
        pending.browserTimezone == "America/Chicago"
    }

    void "login uses the configured redirect URI"() {
        when:
        controller.login()

        then:
        oidcService.redirectUri >> "https://proxy.example.org/openboxes/oidc/callback"
        1 * oidcService.buildAuthorizationUri(new URI("https://proxy.example.org/openboxes/oidc/callback"), _, _, _) >>
                new URI("https://sso.example.org/auth")
    }

    void "login goes back to the login page when the provider cannot be reached"() {
        when:
        controller.login()

        then:
        oidcService.buildAuthorizationUri(*_) >> { throw new IOException("Connection refused") }
        response.redirectedUrl == "/auth/login"
        flash.message == "auth.oidc.unavailable.message"
        !session[PENDING]
    }

    void "callback refuses a response whose state does not match"() {
        given:
        startPendingLogin()
        params.state = "forged"
        params.code = "the-code"

        when:
        controller.callback()

        then:
        0 * oidcService.exchangeCode(*_)
        response.redirectedUrl == "/auth/login"
        flash.message == "auth.oidc.failed.message"
        !session.user
    }

    void "callback refuses a response without a pending login"() {
        given:
        params.state = "the-state"
        params.code = "the-code"

        when:
        controller.callback()

        then:
        0 * oidcService.exchangeCode(*_)
        response.redirectedUrl == "/auth/login"
        !session.user
    }

    void "callback reports an error returned by the provider"() {
        given:
        startPendingLogin()
        params.state = "the-state"
        params.error = "access_denied"

        when:
        controller.callback()

        then:
        0 * oidcService.exchangeCode(*_)
        response.redirectedUrl == "/auth/login"
        flash.message == "auth.oidc.failed.message"
    }

    void "callback logs the matched user in and sends them to the dashboard"() {
        given:
        startPendingLogin()
        params.state = "the-state"
        params.code = "the-code"

        when:
        controller.callback()

        then:
        1 * oidcService.exchangeCode(new AuthorizationCode("the-code"), _ as URI, _ as CodeVerifier, new Nonce("the-nonce")) >>
                [email: "ada@example.org"]
        1 * oidcService.findOrProvisionUser([email: "ada@example.org"]) >> user
        session.user == user
        session.userName == "ada"
        session.timezone == TimeZone.getTimeZone("Europe/Berlin")
        !session[PENDING]
        response.redirectedUrl == "/dashboard/index"
    }

    void "callback returns the user to the page they asked for"() {
        given:
        startPendingLogin()
        session.targetUri = "/inventory/browse?q=gloves"
        params.state = "the-state"
        params.code = "the-code"
        oidcService.exchangeCode(*_) >> [:]
        oidcService.findOrProvisionUser(_) >> user

        when:
        controller.callback()

        then:
        response.redirectedUrl == "/inventory/browse?q=gloves"
        !session.targetUri
    }

    void "callback cannot be replayed"() {
        given:
        startPendingLogin()
        params.state = "the-state"
        params.code = "the-code"
        oidcService.exchangeCode(*_) >> { throw new OidcLoginException("auth.oidc.userNotFound.message", ["ada@example.org"]) }

        when:
        controller.callback()

        then:
        flash.message == "auth.oidc.userNotFound.message"
        !session[PENDING]
        !session.user

        when:
        response.reset()
        controller.callback()

        then:
        0 * oidcService.exchangeCode(*_)
        response.redirectedUrl == "/auth/login"
    }

    void "callback reports an unexpected error as a failed login"() {
        given:
        startPendingLogin()
        params.state = "the-state"
        params.code = "the-code"
        oidcService.exchangeCode(*_) >> { throw new IllegalStateException("boom") }

        when:
        controller.callback()

        then:
        response.redirectedUrl == "/auth/login"
        flash.message == "auth.oidc.failed.message"
        !session.user
    }
}
