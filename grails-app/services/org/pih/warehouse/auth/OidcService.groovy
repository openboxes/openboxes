/**
 * Copyright (c) 2012 Partners In Health.  All rights reserved.
 * The use and distribution terms for this software are covered by the
 * Eclipse Public License 1.0 (http://opensource.org/licenses/eclipse-1.0.php)
 * which can be found in the file epl-v10.html at the root of this distribution.
 * By using this software in any fashion, you are agreeing to be bound by
 * the terms of this license.
 * You must not remove this notice, or any other, from this software.
 **/
package org.pih.warehouse.auth

import com.nimbusds.jose.JWSAlgorithm
import com.nimbusds.jwt.JWT
import com.nimbusds.oauth2.sdk.AuthorizationCode
import com.nimbusds.oauth2.sdk.AuthorizationCodeGrant
import com.nimbusds.oauth2.sdk.ResponseType
import com.nimbusds.oauth2.sdk.Scope
import com.nimbusds.oauth2.sdk.TokenRequest
import com.nimbusds.oauth2.sdk.TokenResponse
import com.nimbusds.oauth2.sdk.auth.ClientAuthenticationMethod
import com.nimbusds.oauth2.sdk.auth.ClientSecretBasic
import com.nimbusds.oauth2.sdk.auth.ClientSecretPost
import com.nimbusds.oauth2.sdk.auth.Secret
import com.nimbusds.oauth2.sdk.http.HTTPRequest
import com.nimbusds.oauth2.sdk.http.HTTPResponse
import com.nimbusds.oauth2.sdk.id.ClientID
import com.nimbusds.oauth2.sdk.id.Issuer
import com.nimbusds.oauth2.sdk.id.State
import com.nimbusds.oauth2.sdk.pkce.CodeChallengeMethod
import com.nimbusds.oauth2.sdk.pkce.CodeVerifier
import com.nimbusds.openid.connect.sdk.AuthenticationRequest
import com.nimbusds.openid.connect.sdk.Nonce
import com.nimbusds.openid.connect.sdk.OIDCTokenResponse
import com.nimbusds.openid.connect.sdk.OIDCTokenResponseParser
import com.nimbusds.openid.connect.sdk.claims.IDTokenClaimsSet
import com.nimbusds.openid.connect.sdk.op.OIDCProviderMetadata
import com.nimbusds.openid.connect.sdk.validators.IDTokenValidator
import grails.core.GrailsApplication
import grails.gorm.transactions.Transactional
import org.pih.warehouse.PasswordCodec
import org.pih.warehouse.core.Role
import org.pih.warehouse.core.RoleType
import org.pih.warehouse.core.User

import java.security.SecureRandom

/**
 * Signs users in with an OpenID Connect (OIDC) provider such as Keycloak,
 * Microsoft Entra ID, Google or Okta, using the authorization code flow with PKCE.
 *
 * Configured under openboxes.security.oidc (see application.yml and
 * docs/admin-guide/configuration/single-sign-on.md).
 *
 * The provider's endpoints and signing keys are discovered from
 * {issuer}/.well-known/openid-configuration on first use and then cached.
 */
class OidcService {

    static final String CONFIG_PREFIX = "openboxes.security.oidc"

    GrailsApplication grailsApplication

    private volatile OIDCProviderMetadata providerMetadata
    private volatile IDTokenValidator idTokenValidator

    private final SecureRandom secureRandom = new SecureRandom()

    boolean isEnabled() {
        return config("enabled", Boolean, false) && issuer && clientId
    }

    String getIssuer() {
        return config("issuer", String, "")?.trim()
    }

    String getClientId() {
        return config("clientId", String, "")?.trim()
    }

    String getClientSecret() {
        return config("clientSecret", String, "")?.trim()
    }

    String getScope() {
        return config("scope", String, "openid email profile")
    }

    /**
     * @return the configured redirect URI, or null to let the caller derive it from the server URL
     */
    String getRedirectUri() {
        return config("redirectUri", String, "")?.trim() ?: null
    }

    /**
     * @return the configured label for the login button, or null to use the default message
     */
    String getButtonLabel() {
        return config("buttonLabel", String, "")?.trim() ?: null
    }

    boolean isRequireVerifiedEmail() {
        return config("requireVerifiedEmail", Boolean, true)
    }

    boolean isAutoProvisionEnabled() {
        return config("autoProvision.enabled", Boolean, false)
    }

    List<String> getAutoProvisionDefaultRoles() {
        String roles = config("autoProvision.defaultRoles", String, "")
        return roles?.split(",")?.collect { it.trim() }?.findAll { it } ?: []
    }

    int getConnectTimeout() {
        return config("connectTimeout", Integer, 5000)
    }

    int getReadTimeout() {
        return config("readTimeout", Integer, 5000)
    }

    /**
     * Builds the URI of the provider's authorization endpoint that the browser should be sent to.
     */
    URI buildAuthorizationUri(URI redirectUri, State state, Nonce nonce, CodeVerifier codeVerifier) {
        AuthenticationRequest request = new AuthenticationRequest.Builder(
                new ResponseType(ResponseType.Value.CODE),
                Scope.parse(scope),
                new ClientID(clientId),
                redirectUri)
                .endpointURI(getProviderMetadata().authorizationEndpointURI)
                .state(state)
                .nonce(nonce)
                .codeChallenge(codeVerifier, CodeChallengeMethod.S256)
                .build()
        return request.toURI()
    }

    /**
     * Exchanges an authorization code for tokens at the provider's token endpoint
     * and returns the claims of the validated ID token.
     *
     * @throws OidcLoginException if the provider rejects the code
     * @throws com.nimbusds.jose.proc.BadJOSEException if the ID token is invalid (signature, issuer, audience, expiry or nonce)
     */
    Map<String, Object> exchangeCode(AuthorizationCode code, URI redirectUri, CodeVerifier codeVerifier, Nonce expectedNonce) {
        OIDCProviderMetadata metadata = getProviderMetadata()
        AuthorizationCodeGrant grant = new AuthorizationCodeGrant(code, redirectUri, codeVerifier)

        TokenRequest tokenRequest
        if (clientSecret) {
            ClientID id = new ClientID(clientId)
            Secret secret = new Secret(clientSecret)
            List<ClientAuthenticationMethod> methods = metadata.tokenEndpointAuthMethods
            boolean postOnly = methods && !methods.contains(ClientAuthenticationMethod.CLIENT_SECRET_BASIC) &&
                    methods.contains(ClientAuthenticationMethod.CLIENT_SECRET_POST)
            def clientAuth = postOnly ? new ClientSecretPost(id, secret) : new ClientSecretBasic(id, secret)
            tokenRequest = new TokenRequest(metadata.tokenEndpointURI, clientAuth, grant)
        } else {
            // Public client: PKCE protects the code exchange
            tokenRequest = new TokenRequest(metadata.tokenEndpointURI, new ClientID(clientId), grant)
        }

        TokenResponse tokenResponse = OIDCTokenResponseParser.parse(send(tokenRequest.toHTTPRequest()))

        if (!tokenResponse.indicatesSuccess()) {
            def error = tokenResponse.toErrorResponse().errorObject
            log.warn "OIDC token request failed: ${error?.code} ${error?.description ?: ''}"
            throw new OidcLoginException("auth.oidc.failed.message")
        }

        JWT idToken = ((OIDCTokenResponse) tokenResponse.toSuccessResponse()).OIDCTokens.IDToken
        return validateIdToken(idToken, expectedNonce).toJSONObject()
    }

    /**
     * Sends a request to the provider (a separate method so that tests can replace it).
     */
    HTTPResponse send(HTTPRequest httpRequest) {
        httpRequest.connectTimeout = connectTimeout
        httpRequest.readTimeout = readTimeout
        return httpRequest.send()
    }

    /**
     * Verifies the ID token's signature, issuer, audience, expiry and nonce.
     */
    IDTokenClaimsSet validateIdToken(JWT idToken, Nonce expectedNonce) {
        return getIdTokenValidator().validate(idToken, expectedNonce)
    }

    /**
     * Finds the OpenBoxes user that matches the verified email address in the ID token claims,
     * creating one if auto-provisioning is enabled.
     *
     * @throws OidcLoginException if no single active user can be matched or created
     */
    @Transactional
    User findOrProvisionUser(Map<String, Object> claims) {
        String claimedEmail = (claims.email as String)?.trim()
        if (!claimedEmail) {
            throw new OidcLoginException("auth.oidc.emailMissing.message")
        }
        if (requireVerifiedEmail && !isTrue(claims.email_verified)) {
            throw new OidcLoginException("auth.oidc.emailNotVerified.message", [claimedEmail])
        }

        String normalizedEmail = claimedEmail.toLowerCase()
        List<User> users = User.where { lower(email) == normalizedEmail }.list()

        if (users.size() > 1) {
            log.warn "OIDC login refused: ${users.size()} users share the email address ${claimedEmail}"
            throw new OidcLoginException("auth.oidc.ambiguousUser.message", [claimedEmail])
        }

        User user = users ? users.first() : null
        if (!user) {
            if (!autoProvisionEnabled) {
                throw new OidcLoginException("auth.oidc.userNotFound.message", [claimedEmail])
            }
            user = provisionUser(claimedEmail, claims)
        }

        if (!user.active) {
            throw new OidcLoginException("auth.accountRequestUnderReview.message")
        }
        return user
    }

    /**
     * Creates a user from the ID token claims. Like self-signup, the account is active
     * only if default roles are configured; otherwise it waits for an administrator.
     */
    private User provisionUser(String email, Map<String, Object> claims) {
        if (User.findByUsername(email)) {
            log.warn "OIDC auto-provisioning refused: username ${email} is taken by a user with a different email"
            throw new OidcLoginException("auth.oidc.provisioningFailed.message", [email])
        }

        String localPart = email.split("@")[0]
        List<String> nameParts = (claims.name as String)?.trim()?.split(/\s+/)?.toList() ?: []
        String firstName = (claims.given_name as String)?.trim() ?: (nameParts ? nameParts.first() : localPart)
        String lastName = (claims.family_name as String)?.trim() ?:
                (nameParts.size() > 1 ? nameParts.drop(1).join(" ") : localPart)

        // The user signs in through the provider. A random password they never learn
        // keeps the password form from working for this account.
        String password = PasswordCodec.encode(randomPassword())

        User user = new User(
                username: email,
                email: email,
                firstName: firstName,
                lastName: lastName,
                password: password,
                passwordConfirm: password,
                active: false,
        )

        autoProvisionDefaultRoles.each { String roleName ->
            RoleType roleType = RoleType.values().find { it.name() == roleName }
            Role role = roleType ? Role.findByRoleType(roleType) : null
            if (role) {
                user.addToRoles(role)
            } else {
                log.warn "OIDC auto-provisioning: ignoring unknown role ${roleName}"
            }
        }
        user.active = user.roles as Boolean

        if (!user.save(flush: true)) {
            log.warn "OIDC auto-provisioning failed for ${email}: ${user.errors}"
            throw new OidcLoginException("auth.oidc.provisioningFailed.message", [email])
        }
        log.info "OIDC auto-provisioned user ${email} (active: ${user.active})"
        return user
    }

    OIDCProviderMetadata getProviderMetadata() {
        if (!providerMetadata) {
            synchronized (this) {
                if (!providerMetadata) {
                    // resolve() also checks that the discovered issuer matches the configured one
                    providerMetadata = OIDCProviderMetadata.resolve(new Issuer(issuer), connectTimeout, readTimeout)
                }
            }
        }
        return providerMetadata
    }

    IDTokenValidator getIdTokenValidator() {
        if (!idTokenValidator) {
            synchronized (this) {
                if (!idTokenValidator) {
                    OIDCProviderMetadata metadata = getProviderMetadata()
                    JWSAlgorithm algorithm = JWSAlgorithm.parse(config("idTokenSigningAlgorithm", String, "RS256"))
                    idTokenValidator = new IDTokenValidator(
                            metadata.issuer, new ClientID(clientId), algorithm, metadata.JWKSetURI.toURL())
                }
            }
        }
        return idTokenValidator
    }

    /**
     * Forgets the discovered provider configuration, so that it is fetched again on the next login.
     */
    void reset() {
        synchronized (this) {
            providerMetadata = null
            idTokenValidator = null
        }
    }

    private <T> T config(String key, Class<T> type, T defaultValue) {
        return grailsApplication.config.getProperty("${CONFIG_PREFIX}.${key}", type, defaultValue)
    }

    private static boolean isTrue(Object value) {
        return value instanceof Boolean ? value : "true".equalsIgnoreCase(value?.toString())
    }

    private String randomPassword() {
        byte[] bytes = new byte[32]
        secureRandom.nextBytes(bytes)
        return bytes.encodeHex().toString()
    }
}
