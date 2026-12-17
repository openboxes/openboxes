package org.pih.warehouse.user

import com.nimbusds.oauth2.sdk.AuthorizationCode
import com.nimbusds.oauth2.sdk.pkce.CodeVerifier
import com.nimbusds.openid.connect.sdk.Nonce
import grails.testing.gorm.DataTest
import grails.testing.web.controllers.ControllerUnitTest
import spock.lang.Specification
import testutil.MessageLocalizerStub

import org.pih.warehouse.auth.OidcIdentity
import org.pih.warehouse.auth.OidcLoginException
import org.pih.warehouse.auth.OidcService
import org.pih.warehouse.core.Location
import org.pih.warehouse.core.LocationRole
import org.pih.warehouse.core.Role
import org.pih.warehouse.core.User

class OidcControllerSpec extends Specification implements ControllerUnitTest<OidcController>, DataTest {

    static final String PENDING = OidcController.PENDING_LOGINS_SESSION_KEY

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

    private void addPendingLogin(String state, Map overrides = [:]) {
        Map pendingLogins = (session[PENDING] ?: [:]) as Map
        pendingLogins[state] = [nonce: "nonce-${state}", codeVerifier: new CodeVerifier().value,
                                browserTimezone: "America/Chicago", startedAt: System.currentTimeMillis()] + overrides
        session[PENDING] = pendingLogins
    }

    private Map pendingLogins() {
        return (session[PENDING] ?: [:]) as Map
    }

    private static OidcIdentity identity(Map claims = [email: "ada@example.org"]) {
        return new OidcIdentity(claims, "the.id.token")
    }

    private void returnFromProvider(String state) {
        response.reset()
        params.clear()
        params.state = state
        params.code = "code-${state}"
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
        String state = pendingLogins().keySet().first()
        response.redirectedUrl.endsWith("state=${state}")
        Map pending = pendingLogins()[state] as Map
        pending.nonce
        pending.codeVerifier
        pending.browserTimezone == "America/Chicago"
    }

    void "login keeps only the most recent pending logins"() {
        given:
        (1..OidcController.MAX_PENDING_LOGINS).each { addPendingLogin("old-${it}") }

        when:
        controller.login()

        then:
        oidcService.buildAuthorizationUri(*_) >> new URI("https://sso.example.org/auth")
        pendingLogins().size() == OidcController.MAX_PENDING_LOGINS
        !pendingLogins().containsKey("old-1")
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
        !pendingLogins()
    }

    void "callback refuses an unknown state without cancelling the logins in progress"() {
        given:
        addPendingLogin("the-state")
        returnFromProvider("forged")

        when:
        controller.callback()

        then:
        0 * oidcService.exchangeCode(*_)
        response.redirectedUrl == "/auth/login"
        flash.message == "auth.oidc.failed.message"
        !session.user
        pendingLogins().containsKey("the-state")
    }

    void "callback refuses an expired login"() {
        given:
        addPendingLogin("the-state", [startedAt: System.currentTimeMillis() - OidcController.PENDING_LOGIN_TIMEOUT_MILLIS - 1000])
        returnFromProvider("the-state")

        when:
        controller.callback()

        then:
        0 * oidcService.exchangeCode(*_)
        response.redirectedUrl == "/auth/login"
        !pendingLogins()
    }

    void "callback reports an error returned by the provider"() {
        given:
        addPendingLogin("the-state")
        returnFromProvider("the-state")
        params.remove("code")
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
        addPendingLogin("the-state")
        returnFromProvider("the-state")

        when:
        controller.callback()

        then:
        1 * oidcService.exchangeCode(new AuthorizationCode("code-the-state"), _ as URI, _ as CodeVerifier, new Nonce("nonce-the-state")) >>
                identity()
        1 * oidcService.findOrProvisionUser([email: "ada@example.org"]) >> user
        session.user == user
        session.userName == "ada"
        session.timezone == TimeZone.getTimeZone("Europe/Berlin")
        session[OidcController.ID_TOKEN_SESSION_KEY] == "the.id.token"
        !pendingLogins()
        response.redirectedUrl == "/dashboard/index"
    }

    void "callback completes logins started in two tabs, in either order"() {
        given:
        addPendingLogin("tab-a")
        addPendingLogin("tab-b")
        oidcService.exchangeCode(*_) >> identity()
        oidcService.findOrProvisionUser(_) >> user

        when: "tab B returns first"
        returnFromProvider("tab-b")
        controller.callback()

        then:
        session.user == user
        pendingLogins().keySet() == ["tab-a"] as Set

        when: "tab A returns while already logged in"
        returnFromProvider("tab-a")
        controller.callback()

        then:
        response.redirectedUrl == "/dashboard/index"
        !pendingLogins()
    }

    void "callback does not replace a user who logged in meanwhile"() {
        given:
        User other = new User(username: "grace", firstName: "Grace", lastName: "Hopper", password: "secret123",
                active: true).save(validate: false, flush: true)
        addPendingLogin("the-state")
        session.user = other
        returnFromProvider("the-state")

        when:
        controller.callback()

        then:
        0 * oidcService.exchangeCode(*_)
        session.user == other
        response.redirectedUrl == "/dashboard/index"
    }

    void "callback returns the user to the page they asked for"() {
        given:
        addPendingLogin("the-state")
        session.targetUri = "/inventory/browse?q=gloves"
        returnFromProvider("the-state")
        oidcService.exchangeCode(*_) >> identity([:])
        oidcService.findOrProvisionUser(_) >> user

        when:
        controller.callback()

        then:
        response.redirectedUrl == "/inventory/browse?q=gloves"
        !session.targetUri
    }

    void "callback cannot be replayed"() {
        given:
        addPendingLogin("the-state")
        returnFromProvider("the-state")
        oidcService.exchangeCode(*_) >> { throw new OidcLoginException("auth.oidc.userNotFound.message", ["ada@example.org"]) }

        when:
        controller.callback()

        then:
        flash.message == "auth.oidc.userNotFound.message"
        !pendingLogins()
        !session.user

        when:
        returnFromProvider("the-state")
        controller.callback()

        then:
        0 * oidcService.exchangeCode(*_)
        response.redirectedUrl == "/auth/login"
    }

    void "callback reports an unexpected error as a failed login"() {
        given:
        addPendingLogin("the-state")
        returnFromProvider("the-state")
        oidcService.exchangeCode(*_) >> { throw new IllegalStateException("boom") }

        when:
        controller.callback()

        then:
        response.redirectedUrl == "/auth/login"
        flash.message == "auth.oidc.failed.message"
        !session.user
    }
}
