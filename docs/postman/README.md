# TenantGuard Postman requests

These artifacts describe the HTTP routes present in the current Auth, Tenant, and
Order service source code:

- `tenantguard-business-api.postman_collection.json`
- `tenantguard-local.postman_environment.json`

Import both into Postman and select **TenantGuard local**. The environment
contains placeholders only. Replace the internal service-token values with the
matching values from your local configuration; do not export or share an
environment after adding tokens.

## Local prerequisites

Start the services using the repository's normal local setup and satisfy its
required configuration variables. The Compose ports are Auth `8081`, Tenant
`8082`, and Order `8083`. Mailpit is optional and is enabled using the
`local-mail` Compose profile; its UI/API is at `http://localhost:8025`. To route
application email to Mailpit, configure the services' SMTP settings for the
Compose service host `mailpit`, port `1025`, with SMTP auth and STARTTLS disabled
(or use `localhost:1025` when the service runs outside Compose).

The Postman requests call the host-mapped service ports. They do not start
containers or reset databases/volumes. Registration, tenant creation,
invitations, and manual provisioning do write application data; use a local
development database and test identities you control. No real credentials are
included. Check each service's configured Actuator health endpoint separately
before running requests.

## Recommended workflow

1. **Register and verify.** Run Auth Service → Register identity. Registration
   intentionally returns a generic `202 Accepted`; it does not return the
   challenge code. Use a new test email address you control for each fresh
   identity. Retrieve the email from your configured inbox (Mailpit when
   configured as described above), copy the 64-character hexadecimal code to
   `verificationCode`, then run Verify email. A successful verification is
   `204 No Content`. Six-digit codes are not valid for this implementation.
   Email verification verifies the global identity; tenant membership is
   created separately by tenant creation or invitation acceptance.
2. **Log in.** Run Login with the same verified email and password. Its test
   saves `accessToken` as `userAccessToken` in the selected environment.
3. **Create and inspect a tenant.** List published subscription plans and use a
   returned plan code in `subscriptionPlanCode` if `FREE` is not available.
   Create tenant generates a unique slug and saves the returned `id` as
   `tenantId`. Use the saved variables for the tenant, subscription,
   provisioning, and membership requests. Provisioning is asynchronous; poll
   Get tenant provisioning state rather than assuming it is immediately ready.
4. **Invite a member (optional).** Set `inviteeEmail` to an address you control,
   create the invitation, and retrieve the invitation token from that user's
   email (invitations expire after seven days). The invitation API response
   deliberately does not include the token. Register/verify that invited user
   with `testEmail` set to their email, set `loginAsInvitee` to `true`, then log
   in; the Login test saves their token to `inviteeAccessToken` without
   overwriting the owner's `userAccessToken`. Paste the emailed token in
   `invitationToken`, then run Accept invitation. The authenticated user's
   email must match the invited email. Set `loginAsInvitee` back to `false`
   before the owner's next login. To test revocation, revoke a still-pending
   invitation instead of accepting it; use a separate invitation if testing
   both flows.
5. **Use internal requests only for local diagnostics.** Tenant access decisions
   require both the end-user JWT and `X-Service-Token`. Order schema provisioning
   uses a separate internal Bearer secret and changes database schema state.
   Normally provisioning is triggered by Tenant Service via its
   outbox/RabbitMQ flow. Only call the manual Order provisioning request for a
   tenant that actually exists in your local environment.

The safe negative checks intentionally exercise malformed verification input
and missing authentication. Other authorization outcomes depend on current
tenant membership, plan state, and provisioning state.

## Implemented route coverage and current product scope

### Auth Service

| Method | Path | Purpose |
|---|---|---|
| POST | `/api/auth/register` | Start challenge-based identity registration |
| POST | `/api/auth/verify-email` | Verify an email challenge |
| POST | `/api/auth/login` | Issue a global-user Bearer access token |
| POST | `/api/auth/external-identities/google` | Link a Google provider subject for the authenticated user |
| GET | `/.well-known/jwks.json` | Publish public signing keys |

Auth also has Spring Security OAuth2 browser routes (`/oauth2/**` and
`/login/oauth2/**`) when Google OAuth client configuration is present. They use
an interactive browser redirect/callback flow, not a JSON business endpoint,
so they are not represented as a Postman JSON request. Do not treat the
external-identity linking request as Google authentication; only use it with a
provider subject established by the trusted OIDC flow.

### Tenant Service

| Method | Path | Purpose |
|---|---|---|
| POST | `/api/v1/tenants` | Create tenant, owner membership, subscription, and (for active subscriptions) provisioning request |
| GET | `/api/v1/tenants` | List the authenticated user's tenants |
| GET | `/api/v1/tenants/{tenantId}` | Read tenant |
| PATCH | `/api/v1/tenants/{tenantId}` | Update tenant name |
| GET | `/api/v1/tenants/{tenantId}/provisioning` | Read provisioning state |
| GET | `/api/v1/tenants/{tenantId}/subscription` | Read subscription and entitlement snapshot |
| GET | `/api/v1/memberships` | List the authenticated user's active memberships |
| GET | `/api/v1/tenants/{tenantId}/memberships` | List tenant memberships |
| GET | `/api/v1/tenants/{tenantId}/memberships/me` | Read current user's membership and permissions |
| POST | `/api/v1/tenants/{tenantId}/invitations` | Create and email an invitation |
| GET | `/api/v1/tenants/{tenantId}/invitations` | List invitations |
| DELETE | `/api/v1/tenants/{tenantId}/invitations/{invitationId}` | Revoke a pending invitation |
| POST | `/api/v1/invitations/accept` | Accept an invitation as the invited authenticated user |
| GET | `/api/v1/subscription-plans/plans` | List available published plans |
| POST | `/internal/v1/tenants/{tenantId}/access-decisions` | Internal permission/entitlement/readiness decision |

Tenant public APIs require an Auth Service JWT. The internal access-decision
route requires both that JWT and the configured `X-Service-Token`.

### Order Service

| Method | Path | Purpose |
|---|---|---|
| POST | `/internal/provisioning/tenants` | Provision a tenant-specific Order schema |
| GET | `/internal/provisioning/tenants/{tenantId}` | Read Order schema provisioning status |

These are internal provisioning/operations APIs. **There are no implemented
customer-facing Product, Inventory, Order, or Sales CRUD endpoints in the
current Order Service controllers.** Permission enum values such as
`PRODUCT_CREATE` and `ORDER_CREATE` do not mean those product/sales endpoints
exist. This collection intentionally does not invent routes for them.

## Existing E2E helper caveat

[`scripts/test-e2e-workflow.ps1`](../../scripts/test-e2e-workflow.ps1) does not
match current APIs and should not be used as evidence that the full business
flow passed:

- It extracts a six-digit verification code, while the current request requires
  64 hexadecimal characters.
- It calls `/api/tenants`, but tenant creation is `/api/v1/tenants`.
- If login/tenant creation fails, it generates a random tenant ID and still
  calls Order provisioning, then prints an all-services success banner if that
  separate operation succeeds. That can produce a false-positive end-to-end
  result and create an orphan provisioning record/schema.
- Its hardcoded internal Order secret may not match the local configured secret.

Use the ordered requests in this collection and confirm each response instead.

## Validation status

The route names, request DTOs, response shapes, authentication requirements,
and response codes documented above were checked against the service
controllers/configuration. Runtime smoke tests were not run in this environment:
the shell sandbox could not start because local-proxy/network access is
disabled, and VS Code test discovery found no matching Java test items. No live
service calls or database operations were attempted. Import the JSON in
Postman and execute it against your own running local stack to verify
environment-specific SMTP, JWT, plan seed, and RabbitMQ configuration.
