OpenBoxes can let users sign in with an OpenID Connect (OIDC) provider, such as
Keycloak, Microsoft Entra ID, Google Workspace, Okta or Authentik. When it is
enabled, the login page shows a single sign-on button above the username and
password form. Password login keeps working as a fallback.

[TOC]

## How it works

1. The user clicks the single sign-on button and is sent to the provider to sign in.
2. The provider sends them back to `/oidc/callback` with an authorization code,
   which OpenBoxes exchanges for an ID token (authorization code flow with PKCE).
3. OpenBoxes checks the ID token's signature, issuer, audience, expiry and nonce,
   then looks for the user whose **email address** matches the token's `email` claim
   (ignoring case).
4. If exactly one active user matches, they are logged in, just as with a password.

Login is refused when:

* the provider does not send an `email` claim, or (by default) has not verified it (`email_verified`),
* no user has that email address and auto-provisioning is off,
* more than one user has that email address,
* the user is inactive.

OpenBoxes only signs users in. Roles and locations are still managed in OpenBoxes.

## Configuration

Add the following to your [external configuration file](overrides.md):

```yaml title="/opt/tomcat/.grails/openboxes.yml"
openboxes:
  security:
    oidc:
      enabled: true
      issuer: https://keycloak.example.org/realms/openboxes
      clientId: openboxes
      clientSecret: changeme
```

OpenBoxes reads the provider's endpoints and signing keys from
`{issuer}/.well-known/openid-configuration` the first time someone signs in.
Restart OpenBoxes after changing these settings.

| Property | Default | Description |
| --- | --- | --- |
| `enabled` | `false` | Show the single sign-on button and accept logins from the provider. |
| `issuer` | | The provider's issuer URL. It must match the `issuer` in its discovery document exactly. |
| `clientId` | | The client ID registered at the provider. |
| `clientSecret` | | The client secret. Leave empty for a public client, which relies on PKCE alone. |
| `scope` | `openid email profile` | Scopes to request. `openid` and `email` are required. |
| `redirectUri` | `{grails.serverURL}/oidc/callback` | The callback URL registered at the provider. Set it if `grails.serverURL` is not the address users see, e.g. behind a reverse proxy. |
| `buttonLabel` | `Sign in with single sign-on` | Label of the login button, e.g. `Sign in with Keycloak`. |
| `requireVerifiedEmail` | `true` | Refuse logins when the provider has not verified the user's email address. Only turn this off if your provider never sends `email_verified` and you trust every email address it issues. |
| `idTokenSigningAlgorithm` | `RS256` | The algorithm the provider signs ID tokens with. |
| `connectTimeout`, `readTimeout` | `5000` | Timeouts in milliseconds for requests to the provider. |
| `autoProvision.enabled` | `false` | Create an account on first login when no user has the provider's email address. |
| `autoProvision.defaultRoles` | | Comma-separated roles given to new accounts, e.g. `ROLE_BROWSER`. Without roles, new accounts stay inactive until an administrator activates them, like self-service signups. |

!!! note
    Users are matched by email address, so make sure the email addresses in OpenBoxes
    are correct and unique before enabling single sign-on. Anyone who controls an
    email address at your provider can sign in as the OpenBoxes user with that address.

## Keycloak

1. In your realm, go to **Clients > Create client**.
2. Choose **OpenID Connect**, enter a client ID (e.g. `openboxes`) and click **Next**.
3. Turn on **Client authentication** and keep only **Standard flow** checked. Click **Next**.
4. Set **Valid redirect URIs** to your callback URL, e.g.
   `https://openboxes.example.org/openboxes/oidc/callback`, and click **Save**.
5. Under **Advanced > Advanced settings**, set **Proof Key for Code Exchange Code Challenge Method** to `S256` (optional, but recommended).
6. Copy the secret from the **Credentials** tab into `clientSecret`.

The issuer is `https://{keycloak-host}/realms/{realm}`. Users need an email address,
and **Email verified** must be on unless you set `requireVerifiedEmail: false`.

### Trying it out locally

Start a throwaway Keycloak in development mode:

```shell
docker run --rm -p 8180:8080 \
  -e KC_BOOTSTRAP_ADMIN_USERNAME=admin -e KC_BOOTSTRAP_ADMIN_PASSWORD=admin \
  quay.io/keycloak/keycloak:26.0 start-dev
```

Sign in to <http://localhost:8180> as `admin`/`admin`, create a realm called `openboxes`,
set up a client as above with the redirect URI `http://localhost:8080/openboxes/oidc/callback`,
and create a user with the same email address as an OpenBoxes user (with **Email verified** on).
Then configure:

```yaml
openboxes:
  security:
    oidc:
      enabled: true
      issuer: http://localhost:8180/realms/openboxes
      clientId: openboxes
      clientSecret: <from the Credentials tab>
      buttonLabel: Sign in with Keycloak
```

## Other providers

| Provider | Issuer |
| --- | --- |
| Microsoft Entra ID | `https://login.microsoftonline.com/{tenant-id}/v2.0` |
| Google | `https://accounts.google.com` |
| Okta | `https://{your-domain}.okta.com` (or a custom authorization server) |
| Authentik | `https://{authentik-host}/application/o/{application-slug}/` |

Register `{grails.serverURL}/oidc/callback` as the redirect URI in each case.

!!! note
    Microsoft Entra ID only sends the `email` claim if you add it as an optional claim
    to the ID token, and it never sends `email_verified`. Set `requireVerifiedEmail: false`
    only if users cannot change their own email address in your tenant and it is
    single-tenant, so that nobody outside your organization can sign in.
