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
role changes take effect immediately.

## Configuration

```yaml
app:
  auth:
    backends: [local, keycloak]  # order in which backends are tried; empty = all, local first
    token-ttl: 1h
    local:
      enabled: true              # the built-in YAML user file (app.users.path)
```
