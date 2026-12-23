/**
 * Copyright (c) 2012 Partners In Health.  All rights reserved.
 * The use and distribution terms for this software are covered by the
 * Eclipse Public License 1.0 (http://opensource.org/licenses/eclipse-1.0.php)
 * which can be found in the file epl-v10.html at the root of this distribution.
 * By using this software in any fashion, you are agreeing to be bound by
 * the terms of this license.
 * You must not remove this notice, or any other, from this software.
 **/
package org.pih.warehouse.user

import com.nimbusds.oauth2.sdk.AuthorizationCode
import com.nimbusds.oauth2.sdk.id.State
import com.nimbusds.oauth2.sdk.pkce.CodeVerifier
import com.nimbusds.openid.connect.sdk.Nonce
import org.pih.warehouse.auth.OidcIdentity
import org.pih.warehouse.auth.OidcLoginException
import org.pih.warehouse.auth.OidcService
import org.pih.warehouse.core.User
import org.pih.warehouse.core.localization.MessageLocalizer

/**
 * Single sign-on with an OpenID Connect provider.
 *
 * /oidc/login sends the browser to the provider; the provider sends it back
 * to /oidc/callback with an authorization code, which we exchange for an ID token
 * and turn into the same session a password login creates.
 */
class OidcController {

    /** Session key of the logins started but not yet completed, keyed by their state */
    static final String PENDING_LOGINS_SESSION_KEY = "oidcPendingLogins"

    /** Session key of the ID token of the current user, used to log out at the provider */
    static final String ID_TOKEN_SESSION_KEY = "oidcIdToken"

    /** How long a user may take to sign in at the provider */
    static final long PENDING_LOGIN_TIMEOUT_MILLIS = 10 * 60 * 1000L

    /** At most this many logins may be pending in one session (e.g. several tabs) */
    static final int MAX_PENDING_LOGINS = 5

    static allowedMethods = [login: "GET", callback: "GET"]

    OidcService oidcService
    MessageLocalizer messageLocalizer

    def login() {
        if (!oidcService.enabled) {
            response.sendError(404)
            return
        }
        if (session.user) {
            redirect(controller: "dashboard", action: "index")
            return
        }

        State state = new State()
        Nonce nonce = new Nonce()
        CodeVerifier codeVerifier = new CodeVerifier()

        try {
            URI authorizationUri = oidcService.buildAuthorizationUri(callbackUri, state, nonce, codeVerifier)
            addPendingLogin(state.value, [
                    nonce          : nonce.value,
                    codeVerifier   : codeVerifier.value,
                    browserTimezone: params.browserTimezone,
                    startedAt      : System.currentTimeMillis(),
            ])
            redirect(url: authorizationUri.toString())
        } catch (Exception e) {
            log.error("Unable to start OIDC login with issuer ${oidcService.issuer}: ${e.message}", e)
            failLogin("auth.oidc.unavailable.message")
        }
    }

    def callback() {
        if (!oidcService.enabled) {
            response.sendError(404)
            return
        }

        // Each login can be completed only once. Other pending logins (e.g. in other tabs) stay valid.
        Map pendingLogin = removePendingLogin(params.state as String)
        if (!pendingLogin) {
            log.warn "OIDC callback refused: unknown, expired or already used state"
            failLogin("auth.oidc.failed.message")
            return
        }
        // Someone already logged in to this session (e.g. with a password in another tab)
        if (session.user) {
            redirect(controller: "dashboard", action: "index")
            return
        }
        if (params.error) {
            log.warn "OIDC provider returned an error: ${params.error} ${params.error_description ?: ''}"
            failLogin("auth.oidc.failed.message")
            return
        }
        if (!params.code) {
            log.warn "OIDC callback refused: no authorization code"
            failLogin("auth.oidc.failed.message")
            return
        }

        OidcIdentity identity
        User user
        try {
            identity = oidcService.exchangeCode(
                    new AuthorizationCode(params.code as String),
                    callbackUri,
                    new CodeVerifier(pendingLogin.codeVerifier as String),
                    new Nonce(pendingLogin.nonce as String))
            user = oidcService.findOrProvisionUser(identity.claims)
        } catch (OidcLoginException e) {
            failLogin(e.messageCode, e.messageArgs)
            return
        } catch (Exception e) {
            log.error("OIDC login failed: ${e.message}", e)
            failLogin("auth.oidc.failed.message")
            return
        }

        // Issue a new session id now that the user is authenticated, to prevent session fixation
        request.changeSessionId()

        String timezone = user.timezone ?: pendingLogin.browserTimezone ?: "America/New_York"
        session.timezone = TimeZone.getTimeZone(timezone)
        session.user = user
        session.userName = user.username
        session[ID_TOKEN_SESSION_KEY] = identity.idToken
        if (user.warehouse && user.rememberLastLocation) {
            session.warehouse = user.warehouse
        }

        if (session.targetUri) {
            String targetUri = session.targetUri
            session.targetUri = null
            redirect(uri: targetUri)
            return
        }
        redirect(controller: "dashboard", action: "index")
    }

    private void addPendingLogin(String state, Map pendingLogin) {
        Map<String, Map> pendingLogins = currentPendingLogins()
        pendingLogins[state] = pendingLogin
        // Forget the oldest logins if someone keeps clicking the button
        while (pendingLogins.size() > MAX_PENDING_LOGINS) {
            pendingLogins.remove(pendingLogins.keySet().first())
        }
        session[PENDING_LOGINS_SESSION_KEY] = pendingLogins
    }

    private Map removePendingLogin(String state) {
        Map<String, Map> pendingLogins = currentPendingLogins()
        Map pendingLogin = state ? pendingLogins.remove(state) : null
        session[PENDING_LOGINS_SESSION_KEY] = pendingLogins
        return pendingLogin
    }

    /**
     * @return the pending logins of this session that have not expired, oldest first
     */
    private Map<String, Map> currentPendingLogins() {
        long now = System.currentTimeMillis()
        Map<String, Map> pendingLogins = new LinkedHashMap<String, Map>((session[PENDING_LOGINS_SESSION_KEY] ?: [:]) as Map)
        pendingLogins.values().removeIf { Map pendingLogin -> now - (pendingLogin.startedAt as long) > PENDING_LOGIN_TIMEOUT_MILLIS }
        return pendingLogins
    }

    private URI getCallbackUri() {
        return new URI(oidcService.redirectUri ?: createLink(controller: "oidc", action: "callback", absolute: true).toString())
    }

    private void failLogin(String messageCode, List args = []) {
        flash.message = messageLocalizer.localize(messageCode, args)
        redirect(controller: "auth", action: "login")
    }
}
