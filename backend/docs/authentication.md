# Authentication backends

Dicoogle Next authenticates users through pluggable **authentication backends**. The contract
lives in the SDK, package `org.dicoogle.sdk.auth`.

## Writing a backend

Implement `AuthenticationBackend` (metadata type `auth`) plus the capabilities it supports:

| Interface | Used for |
|---|---|
| `PasswordAuthenticator` | `POST /login` and HTTP Basic: user name + password → user |
| `BearerTokenAuthenticator` | `Authorization: Bearer <token>` with tokens issued elsewhere (e.g. Keycloak JWTs) |
| `UserDirectory` | `GET/POST/DELETE /user`: managing users through the Dicoogle API |

Each method returns `Optional.empty()` when the backend does not recognise the credentials, so the
next backend is tried. Throw `AuthenticationBackendException` when the backend cannot decide (e.g.
its server is down); it is logged and the next backend is tried.

`loginMethod()` tells clients how to sign in (`PASSWORD`, `OIDC` or `NONE`); the list is served,
without authentication, at `GET /auth/methods`.

Roles are lower-case names; `admin` grants administrative access (Spring role `ROLE_ADMIN`).
Backends map their own roles or groups onto it.

Register the backend as a Spring bean, typically from a `@Configuration` in the plugin jar,
conditional on its `enabled` property.

## Sessions

`POST /login` returns an opaque session token, valid for `app.auth.token-ttl`. On every request
with that token, Dicoogle calls the issuing backend's `refresh(user)` so that disabled users and
role changes take effect immediately. A backend returns empty from `refresh` only when the session
must end; if it cannot decide right now (e.g. its provider is unreachable) it throws
`AuthenticationBackendException`, and the request is refused but the session is kept.

`POST /logout` revokes the session token and calls the backend's `logout(user)`, so it can end the
session at its provider. Tokens issued by an external provider are not held by Dicoogle: they stay
valid until they expire, and the client ends the session at the provider.

## Configuration

```yaml
app:
  auth:
    backends: [local, keycloak]  # order in which backends are tried; empty = all, local first
    token-ttl: 1h
    local:
      enabled: true              # the built-in YAML user file (app.users.path)
```

## Keycloak (OpenID Connect)

The `dicoogle-next-auth-oidc` plugin works with any OpenID Connect provider; its defaults suit
Keycloak.

1. In your realm, create a client `dicoogle` (OpenID Connect, public, standard flow with PKCE).
   Enable **Direct access grants** too if you want the built-in login form to sign in with
   Keycloak users.
2. Create a realm role (or a `dicoogle` client role) `dicoogle-admin` and assign it to
   administrators.
3. Configure Dicoogle:

```yaml
app:
  auth:
    backends: [local, keycloak]   # or [keycloak] to disable local users
    oidc:
      enabled: true
      id: keycloak
      label: Sign in with Keycloak
      issuer-uri: https://sso.example.org/realms/dicoogle
      client-id: dicoogle
      password-grant-enabled: true  # POST /login forwards to Keycloak
      admin-roles: [dicoogle-admin]
      # required-roles: [dicoogle-user]  # only users with one of these roles may sign in
      # client-secret: ...               # only for a confidential client
      # audiences: [dicoogle]            # default: aud or azp must be the client id
      # username-claim: preferred_username
      # role-claims: [realm_access.roles, resource_access.{clientId}.roles]
```

Clients may then call the API with a Keycloak access token (`Authorization: Bearer <jwt>`). The
token's signature, issuer, expiry and audience are checked against the realm's published keys,
which are fetched on first use, so Dicoogle starts even when Keycloak is down.

Users of this backend are managed in Keycloak; `GET/POST/DELETE /user` keep managing local users.
