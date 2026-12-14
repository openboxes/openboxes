package org.pih.warehouse.auth

import com.nimbusds.jose.JWSAlgorithm
import com.nimbusds.jose.JWSHeader
import com.nimbusds.jose.crypto.RSASSASigner
import com.nimbusds.jose.jwk.JWKSet
import com.nimbusds.jose.jwk.RSAKey
import com.nimbusds.jose.jwk.gen.RSAKeyGenerator
import com.nimbusds.jose.proc.BadJOSEException
import com.nimbusds.jwt.JWTClaimsSet
import com.nimbusds.jwt.SignedJWT
import com.nimbusds.common.contenttype.ContentType
import com.nimbusds.oauth2.sdk.AuthorizationCode
import com.nimbusds.oauth2.sdk.http.HTTPRequest
import com.nimbusds.oauth2.sdk.http.HTTPResponse
import com.nimbusds.oauth2.sdk.id.ClientID
import com.nimbusds.oauth2.sdk.id.Issuer
import com.nimbusds.oauth2.sdk.id.State
import com.nimbusds.oauth2.sdk.pkce.CodeVerifier
import com.nimbusds.oauth2.sdk.util.URLUtils
import com.nimbusds.openid.connect.sdk.Nonce
import com.nimbusds.openid.connect.sdk.SubjectType
import com.nimbusds.openid.connect.sdk.op.OIDCProviderMetadata
import com.nimbusds.openid.connect.sdk.validators.IDTokenValidator
import grails.testing.gorm.DataTest
import grails.testing.services.ServiceUnitTest
import spock.lang.Shared
import spock.lang.Specification

import org.pih.warehouse.core.Location
import org.pih.warehouse.core.LocationRole
import org.pih.warehouse.core.Role
import org.pih.warehouse.core.RoleType
import org.pih.warehouse.core.User

class OidcServiceSpec extends Specification implements ServiceUnitTest<OidcService>, DataTest {

    static final String ISSUER = "https://sso.example.org/realms/openboxes"
    static final String CLIENT_ID = "openboxes"

    @Shared
    RSAKey signingKey = new RSAKeyGenerator(2048).keyID("test-key").generate()

    Closure doWithConfig() {{ config ->
        config.openboxes.security.oidc.enabled = true
        config.openboxes.security.oidc.issuer = ISSUER
        config.openboxes.security.oidc.clientId = CLIENT_ID
        config.openboxes.security.oidc.requireVerifiedEmail = true
        config.openboxes.security.oidc.autoProvision.enabled = false
        config.openboxes.security.oidc.autoProvision.defaultRoles = ""
    }}

    void setupSpec() {
        mockDomains(Location, LocationRole, Role, User)
    }

    void cleanup() {
        // The service bean is shared by all features: forget the stubbed provider and HTTP calls
        service.reset()
        service.metaClass = null
        config.openboxes.security.oidc.requireVerifiedEmail = true
        config.openboxes.security.oidc.autoProvision.enabled = false
        config.openboxes.security.oidc.autoProvision.defaultRoles = ""
        config.openboxes.security.oidc.autoProvision.allowedDomains = ""
        config.openboxes.security.oidc.scope = ""
        config.openboxes.security.oidc.logoutAtProvider = true
    }

    private static User createUser(Map props) {
        return new User([firstName: "Ada", lastName: "Lovelace", password: "secret123", active: true] + props)
                .save(validate: false, flush: true)
    }

    void "isEnabled requires the enabled flag, an issuer and a client id"() {
        expect:
        service.enabled

        when:
        config.openboxes.security.oidc.clientId = ""

        then:
        !service.enabled

        cleanup:
        config.openboxes.security.oidc.clientId = CLIENT_ID
    }

    void "findOrProvisionUser matches an existing user by email, ignoring case"() {
        given:
        createUser(username: "grace", email: "grace@example.org")
        User user = createUser(username: "ada", email: "Ada@Example.org")
        createUser(username: "nobody", email: null)

        expect:
        service.findOrProvisionUser([email: "ada@example.org", email_verified: true])?.id == user.id
    }

    void "findOrProvisionUser refuses claims without an email address"() {
        when:
        service.findOrProvisionUser([sub: "123"])

        then:
        OidcLoginException e = thrown()
        e.messageCode == "auth.oidc.emailMissing.message"
    }

    void "findOrProvisionUser refuses an unverified email address unless configured otherwise"() {
        given:
        User user = createUser(username: "ada", email: "ada@example.org")

        when:
        service.findOrProvisionUser([email: "ada@example.org", email_verified: false])

        then:
        OidcLoginException e = thrown()
        e.messageCode == "auth.oidc.emailNotVerified.message"

        when:
        config.openboxes.security.oidc.requireVerifiedEmail = false

        then:
        service.findOrProvisionUser([email: "ada@example.org"])?.id == user.id
    }

    void "findOrProvisionUser refuses an inactive user"() {
        given:
        createUser(username: "ada", email: "ada@example.org", active: false)

        when:
        service.findOrProvisionUser([email: "ada@example.org", email_verified: true])

        then:
        OidcLoginException e = thrown()
        e.messageCode == "auth.accountRequestUnderReview.message"
    }

    void "findOrProvisionUser refuses an email address shared by several active users"() {
        given:
        createUser(username: "ada1", email: "ada@example.org")
        createUser(username: "ada2", email: "ada@example.org")

        when:
        service.findOrProvisionUser([email: "ada@example.org", email_verified: true])

        then:
        OidcLoginException e = thrown()
        e.messageCode == "auth.oidc.ambiguousUser.message"
    }

    void "findOrProvisionUser picks the only active user when deactivated accounts share the email address"() {
        given:
        createUser(username: "old-ada", email: "ada@example.org", active: false)
        User user = createUser(username: "ada", email: "ada@example.org")

        expect:
        service.findOrProvisionUser([email: "ada@example.org", email_verified: true])?.id == user.id
    }

    void "findOrProvisionUser matches regardless of the server's default locale"() {
        given:
        Locale defaultLocale = Locale.default
        Locale.default = new Locale("tr", "TR")
        User user = createUser(username: "ivan", email: "ivan@example.org")

        expect:
        service.findOrProvisionUser([email: "IVAN@example.org", email_verified: true])?.id == user.id

        cleanup:
        Locale.default = defaultLocale
    }

    void "findOrProvisionUser refuses an unknown user when auto-provisioning is disabled"() {
        given:
        createUser(username: "grace", email: "grace@example.org")

        when:
        service.findOrProvisionUser([email: "new@example.org", email_verified: true])

        then:
        OidcLoginException e = thrown()
        e.messageCode == "auth.oidc.userNotFound.message"
        User.count() == 1
    }

    void "findOrProvisionUser creates an active user with the default roles"() {
        given:
        Role browser = new Role(roleType: RoleType.ROLE_BROWSER, name: "Browser").save(validate: false, flush: true)
        config.openboxes.security.oidc.autoProvision.enabled = true
        config.openboxes.security.oidc.autoProvision.defaultRoles = "ROLE_BROWSER, ROLE_DOES_NOT_EXIST"

        when:
        User user = service.findOrProvisionUser(
                [email: "grace@example.org", email_verified: true, given_name: "Grace", family_name: "Hopper"])

        then:
        user.id
        user.username == "grace@example.org"
        user.email == "grace@example.org"
        user.firstName == "Grace"
        user.lastName == "Hopper"
        user.active
        user.roles*.id == [browser.id]
        user.password // random, so password login cannot be used for this account
    }

    void "findOrProvisionUser creates an inactive user awaiting approval when no default roles are configured"() {
        given:
        config.openboxes.security.oidc.autoProvision.enabled = true

        when:
        service.findOrProvisionUser([email: "grace@example.org", email_verified: true, name: "Grace Brewster Hopper"])

        then:
        OidcLoginException e = thrown()
        e.messageCode == "auth.accountRequestUnderReview.message"

        and:
        User user = User.findByEmail("grace@example.org")
        user.active == Boolean.FALSE
        user.firstName == "Grace"
        user.lastName == "Brewster Hopper"
    }

    void "findOrProvisionUser does not provision a user whose email is another user's username"() {
        given:
        config.openboxes.security.oidc.autoProvision.enabled = true
        createUser(username: "grace@example.org", email: "someone.else@example.org")

        when:
        service.findOrProvisionUser([email: "grace@example.org", email_verified: true])

        then:
        OidcLoginException e = thrown()
        e.messageCode == "auth.oidc.provisioningFailed.message"
        User.count() == 1
    }

    void "findOrProvisionUser falls back to the email address for names the provider leaves blank"() {
        given:
        config.openboxes.security.oidc.autoProvision.enabled = true
        config.openboxes.security.oidc.autoProvision.defaultRoles = "ROLE_BROWSER"
        new Role(roleType: RoleType.ROLE_BROWSER, name: "Browser").save(validate: false, flush: true)

        when:
        User user = service.findOrProvisionUser([email: "jo@example.org", email_verified: true, name: name, given_name: "  "])

        then:
        user.firstName == "jo"
        user.lastName == "jo"

        where:
        name << [null, "", "   "]
    }

    void "findOrProvisionUser only provisions users from the allowed domains"() {
        given:
        config.openboxes.security.oidc.autoProvision.enabled = true
        config.openboxes.security.oidc.autoProvision.defaultRoles = "ROLE_BROWSER"
        config.openboxes.security.oidc.autoProvision.allowedDomains = "example.org, Partner.org"
        new Role(roleType: RoleType.ROLE_BROWSER, name: "Browser").save(validate: false, flush: true)

        when:
        service.findOrProvisionUser([email: "stranger@gmail.com", email_verified: true])

        then:
        OidcLoginException e = thrown()
        e.messageCode == "auth.oidc.userNotFound.message"
        User.count() == 0

        when:
        User colleague = service.findOrProvisionUser([email: "colleague@partner.ORG", email_verified: true])

        then:
        colleague.active
    }

    void "validateIdToken accepts a token signed by the provider for this client"() {
        given:
        useValidatorWithKey(signingKey)
        Nonce nonce = new Nonce()

        expect:
        service.validateIdToken(idToken(nonce: nonce.value), nonce).getStringClaim("email") == "ada@example.org"
    }

    void "validateIdToken rejects a token with #problem"() {
        given:
        useValidatorWithKey(signingKey)
        Nonce nonce = new Nonce("expected")

        when:
        service.validateIdToken(idToken([nonce: "expected"] + overrides, key), nonce)

        then:
        thrown(BadJOSEException)

        where:
        problem               | overrides                                                       | key
        "the wrong nonce"     | [nonce: "other"]                                                | signingKey
        "the wrong audience"  | [audience: "another-client"]                                    | signingKey
        "the wrong issuer"    | [issuer: "https://evil.example.org"]                            | signingKey
        "an expired lifetime" | [expiration: new Date(System.currentTimeMillis() - 3600_000L)] | signingKey
        "an unknown key"      | [:]                                                             | new RSAKeyGenerator(2048).keyID("test-key").generate()
    }

    void "buildAuthorizationUri sends the browser to the provider with state, nonce and a PKCE challenge"() {
        given:
        useTestProvider()
        URI callback = new URI("https://openboxes.example.org/openboxes/oidc/callback")

        when:
        URI uri = service.buildAuthorizationUri(callback, new State("s1"), new Nonce("n1"), new CodeVerifier())
        Map<String, List<String>> query = URLUtils.parseParameters(uri.rawQuery)

        then:
        uri.toString().startsWith("${ISSUER}/protocol/openid-connect/auth?")
        query.response_type == ["code"]
        query.client_id == [CLIENT_ID]
        query.redirect_uri == [callback.toString()]
        query.scope == ["openid email profile"]  // scope is blank in the test config, so the default is used
        query.state == ["s1"]
        query.nonce == ["n1"]
        query.code_challenge_method == ["S256"]
        query.code_challenge
    }

    void "exchangeCode posts the code and verifier to the token endpoint and returns the validated ID token claims"() {
        given:
        useTestProvider()
        useValidatorWithKey(signingKey)
        config.openboxes.security.oidc.clientSecret = "s3cret"
        Nonce nonce = new Nonce()
        CodeVerifier verifier = new CodeVerifier()
        URI callback = new URI("https://openboxes.example.org/oidc/callback")
        HTTPRequest sentRequest = null
        service.metaClass.send = { HTTPRequest request ->
            sentRequest = request
            HTTPResponse response = new HTTPResponse(200)
            response.setEntityContentType(ContentType.APPLICATION_JSON)
            response.content = """{"access_token": "at", "token_type": "Bearer", "expires_in": 300,
                                   "id_token": "${idToken(nonce: nonce.value).serialize()}"}"""
            return response
        }

        when:
        OidcIdentity identity = service.exchangeCode(new AuthorizationCode("the-code"), callback, verifier, nonce)
        Map<String, List<String>> form = URLUtils.parseParameters(sentRequest.body)

        then:
        identity.claims.email == "ada@example.org"
        identity.claims.sub == "user-123"
        identity.idToken

        and:
        sentRequest.URI.toString() == "${ISSUER}/protocol/openid-connect/token"
        sentRequest.authorization.startsWith("Basic ")
        form.grant_type == ["authorization_code"]
        form.code == ["the-code"]
        form.code_verifier == [verifier.value]
        form.redirect_uri == [callback.toString()]

        cleanup:
        config.openboxes.security.oidc.clientSecret = ""
    }

    void "exchangeCode reports a code the provider rejects as a failed login"() {
        given:
        useTestProvider()
        service.metaClass.send = { HTTPRequest request ->
            HTTPResponse response = new HTTPResponse(400)
            response.setEntityContentType(ContentType.APPLICATION_JSON)
            response.content = '{"error": "invalid_grant", "error_description": "Code not valid"}'
            return response
        }

        when:
        service.exchangeCode(new AuthorizationCode("stale"), new URI("https://x/cb"), new CodeVerifier(), new Nonce())

        then:
        OidcLoginException e = thrown()
        e.messageCode == "auth.oidc.failed.message"
    }

    void "buildLogoutUri sends the browser to the provider's end session endpoint"() {
        given:
        useTestProvider()
        service.providerMetadata.endSessionEndpointURI = new URI("${ISSUER}/protocol/openid-connect/logout")
        String idToken = idToken(nonce: "n").serialize()

        when:
        URI uri = service.buildLogoutUri(idToken, new URI("https://openboxes.example.org/auth/login"))
        Map<String, List<String>> query = URLUtils.parseParameters(uri.rawQuery)

        then:
        uri.toString().startsWith("${ISSUER}/protocol/openid-connect/logout?")
        query.id_token_hint == [idToken]
        query.client_id == [CLIENT_ID]
        query.post_logout_redirect_uri == ["https://openboxes.example.org/auth/login"]
    }

    void "buildLogoutUri returns null when #reason"() {
        given:
        useTestProvider()
        if (endpoint) {
            service.providerMetadata.endSessionEndpointURI = new URI("${ISSUER}/protocol/openid-connect/logout")
        }
        config.openboxes.security.oidc.logoutAtProvider = logoutAtProvider

        expect:
        service.buildLogoutUri(hasIdToken ? idToken(nonce: "n").serialize() : null, new URI("https://x/auth/login")) == null

        where:
        reason                                       | endpoint | logoutAtProvider | hasIdToken
        "the user did not sign in with SSO"          | true     | true             | false
        "logging out at the provider is turned off"  | true     | false            | true
        "the provider has no end session endpoint"   | false    | true             | true
    }

    private void useTestProvider() {
        OIDCProviderMetadata metadata = new OIDCProviderMetadata(
                new Issuer(ISSUER), [SubjectType.PUBLIC], new URI("${ISSUER}/protocol/openid-connect/certs"))
        metadata.authorizationEndpointURI = new URI("${ISSUER}/protocol/openid-connect/auth")
        metadata.tokenEndpointURI = new URI("${ISSUER}/protocol/openid-connect/token")
        service.providerMetadata = metadata
    }

    private void useValidatorWithKey(RSAKey key) {
        service.idTokenValidator = new IDTokenValidator(
                new Issuer(ISSUER), new ClientID(CLIENT_ID), JWSAlgorithm.RS256, new JWKSet(key.toPublicJWK()))
    }

    private SignedJWT idToken(Map overrides, RSAKey key = signingKey) {
        Map values = [
                issuer    : ISSUER,
                audience  : CLIENT_ID,
                nonce     : null,
                expiration: new Date(System.currentTimeMillis() + 300_000L),
        ] + overrides
        JWTClaimsSet claims = new JWTClaimsSet.Builder()
                .issuer(values.issuer as String)
                .subject("user-123")
                .audience(values.audience as String)
                .issueTime(new Date())
                .expirationTime(values.expiration as Date)
                .claim("nonce", values.nonce)
                .claim("email", "ada@example.org")
                .build()
        SignedJWT jwt = new SignedJWT(new JWSHeader.Builder(JWSAlgorithm.RS256).keyID(key.keyID).build(), claims)
        jwt.sign(new RSASSASigner(key))
        return jwt
    }
}
