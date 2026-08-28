# Smart E-Commerce System

A Spring Boot 4 backend for an e-commerce catalogue, exposing the same business logic
over **REST** and **GraphQL**, backed by **PostgreSQL** for transactional data and
**MongoDB** for reviews and access logs.

Phase 1 was a JavaFX desktop application over raw JDBC. Phase 2 replaced it entirely —
the DAOs, the manual connection handling and the UI layer are gone, and the business
rules now live behind Spring Data repositories, a service layer and two API surfaces.

---

## Quick start

You need Java 21, PostgreSQL and MongoDB running locally.

```bash
createdb -U postgres smart_ecommerce_db
```

```bash
./mvnw spring-boot:run
```

That is the whole setup. The app creates its schema (`ddl-auto=update` in `dev`) and
seeds sample data on first start: 4 users, 5 categories, 12 products with stock,
2 orders and 4 reviews.

### Signing in

The seeder guarantees one administrator account exists and **prints its
credentials once, in the startup log**:

```
==========================================================
 Bootstrap administrator account created
   email    : admin@smartecommerce.rw
   password : <generated for this run>
 Change this before exposing the service to anyone else.
 Disable with app.seed.enabled=false
==========================================================
```

No password is published in this repository, and that is deliberate. A default
written into the README is a password every deployment shares, guessable exactly
because it is documented — and convenient enough that nobody changes it. So:

- **Leave `app.seed.admin-password` unset** and a fresh one is generated from
  `SecureRandom` for that run and printed as above.
- **Set it** and that value is used and *never* logged, on the assumption that a
  password you chose may be one you use elsewhere.

The same applies to `app.seed.sample-password` for the demo customer accounts
(`k.mugisha@example.com`, `j.doe@example.com`, `a.ingabire@example.com`).

Authentication is **HTTP Basic**. The username field accepts **either the e-mail
address or the username** — `admin@smartecommerce.rw` and `admin` both work, since
both columns are unique.

```bash
curl -u 'admin@smartecommerce.rw:<the password from your log>' http://localhost:8080/api/v1/users
```

The bootstrap check never modifies an account that already exists, so a password
you have changed yourself is safe. Turn seeding off entirely with
`app.seed.enabled=false`.

**In Swagger UI**, click the **Authorize** button at the top of the page and enter the
same e-mail and password. Do not use the browser's own popup — the API deliberately does
not send a `WWW-Authenticate` challenge, precisely so that popup never appears.

### Where things are

| | |
|---|---|
| Sign in | http://localhost:8080/login |
| Dashboard (roles, MFA, live probes) | http://localhost:8080/dashboard |
| Catalogue search over HTTP `QUERY` | http://localhost:8080/catalog |
| Swagger UI | http://localhost:8080/swagger-ui.html |
| OpenAPI document | http://localhost:8080/v3/api-docs |
| GraphiQL | http://localhost:8080/graphiql |
| GraphQL endpoint | http://localhost:8080/graphql |
| Health | http://localhost:8080/actuator/health |

### Upgrading an existing database

Run once each, **before** starting the app:

```bash
psql -U postgres -d smart_ecommerce_db -f docs/sql/migration-phase2.sql
```

```bash
psql -U postgres -d smart_ecommerce_db -f docs/sql/migration-password-encoding.sql
```

```bash
psql -U postgres -d smart_ecommerce_db -f docs/sql/migration-phase3.sql
```

The first adds `users.role` and moves `OrderItems` to `order_items`; `ddl-auto` can do
neither. The second tags existing SHA-256 hashes `{sha256}` so those accounts keep
working — each one silently re-hashes to BCrypt on its owner's next successful login.

The third adds the `checkout_shortfalls` audit table and the indexes the Phase 3
reporting queries need. `ddl-auto=update` will create the table for you in dev but will
not create a single index, and `prod` runs `validate` — so this file is the authority for
both. It also applies two recommendations the Phase 1 index study left open with
measurements attached: the composite `(category_id, LOWER(name))` and the `pg_trgm` GIN
index for the catalogue's substring search.

---

## Project structure

```
src/main/java/rw/smart/ecommerce/
├── EcommerceApplication.java
├── config/                    -- application wiring
│   ├── CacheConfig            -- Caffeine caches, sized per staleness tolerance
│   ├── AsyncConfig            -- the three bounded executors, sized on the connection budget
│   ├── MongoConfig            -- hand-wired mongodb-driver-sync client
│   ├── MongoSettings          -- app.mongo.* binding
│   ├── OpenApiConfig          -- document metadata + basicAuth scheme
│   └── DataSeeder             -- sample data + bootstrap admin (non-prod only)
├── security/                  -- one concern, one package
│   ├── SecurityConfig         -- API + CSRF-demo chains, method security, PasswordEncoder,
│   │                             the request firewall (QUERY is allow-listed there)
│   ├── WebUiSecurityConfig    -- the session-backed browser chain, @EnableMultiFactorAuthentication
│   ├── AppUserDetailsService  -- users table -> Spring Security, + hash upgrade
│   ├── AppUserPrincipal       -- carries the account id, so ownership needs no lookup
│   ├── CorsSettings           -- app.cors.* binding
│   ├── LegacySha256PasswordEncoder
│   ├── RestAuthenticationEntryPoint   -- 401 as JSON, no browser popup
│   ├── RestAccessDeniedHandler        -- 403 as JSON
│   ├── jwt/                   -- JwtTokenProvider, JwtAuthenticationFilter,
│   │                             TokenBlacklistService (jti -> expiry), JwtProperties
│   ├── abac/                  -- SecurityService (the @PreAuthorize target) + AbacProperties
│   ├── oauth2/                -- CustomOAuth2UserService, success/failure handlers,
│   │                             OAuth2SecurityConfig (conditional chain)
│   ├── mfa/                   -- @EnableMultiFactorAuthentication + the config it imports,
│   │                             MfaAuthenticationFilter, MfaService (TOTP), MfaSessionState
│   ├── ratelimit/             -- RateLimitFilter (registered AHEAD of every security chain),
│   │                             RateLimitRegistry (bucket map + LongAdder counters),
│   │                             RateLimitTier, RateLimitProperties, RateLimitConfig
│   └── audit/                 -- SecurityEvent + Mongo repository, publisher, writer,
│                                 listener, ADMIN read endpoint
├── core/event/                -- the order lifecycle as events, not as steps
│   ├── OrderCreatedEvent, OrderStatusChangedEvent, ProductStockLowEvent
│   │                          -- immutable records of scalars; never a JPA entity,
│   │                             because listeners run after the session has closed
│   └── listener/              -- notification, audit, analytics: all @Async and all
│                                 @TransactionalEventListener(AFTER_COMMIT)
├── core/analytics/            -- SalesAnalyticsService (ConcurrentHashMap + LongAdder),
│                                 SalesSnapshot, admin-only controller
├── core/<feature>/            -- auth, ui, user, category, product, inventory, order,
│                                 review, log, audit, report
│   ├── model/                 -- JPA entities (or Mongo documents for review/log)
│   ├── enums/                 -- plain constant lists
│   ├── dao/                   -- Spring Data repositories (+ Mongo repositories)
│   │   └── projection/        -- closed interface projections for the aggregates
│   ├── dto/                   -- validated requests, response projections
│   ├── service/ + service/impl
│   └── controller/            -- one REST controller + one GraphQL controller
└── utils/                     -- genuinely shared helpers
    ├── response/              -- StandardResponse, PageResponse
    ├── exceptions/            -- domain exceptions + handler/
    ├── pagination/            -- PaginationSupport (sort whitelist)
    ├── aspect/                -- ExecutionTimeAspect (how long) +
    │                             MethodLoggingAspect (what) + LogSanitizer
    └── BsonValues

src/main/java/rw/smart/ecommerce/config/http/
    @HttpQuery + HttpQueryRequestCondition + the WebMvcRegistrations hook
    -- what makes the HTTP QUERY verb mappable at all

src/main/resources/templates/
    layout.html (shared shell and the only stylesheet), login, mfa-setup,
    mfa-verify, dashboard, catalog-search
```

Each feature owns its whole vertical slice. There is **one controller per feature**, not
one for admins and one for customers — the resource is the same either way, and only the
permission differs.

---

## API design

### Personas are separated by role, not by URL

```java
@GetMapping                                                       // public
public ... browse(...) { }

@PreAuthorize("isAuthenticated() and @securityService.isOperator(authentication)")
@PostMapping                                                      // admin or staff
public ... create(@Valid @RequestBody ProductRequest request) { }

@PreAuthorize("isAuthenticated() and @securityService.canViewOrder(#id, authentication)")
@GetMapping("/{id}")                                              // owner, or an operator
public ... findById(@PathVariable Long id) { }
```

Catalogue reads are public. Everything else requires authentication; management
operations require a role, and anything scoped to a person additionally requires that it
be *their* resource. Unauthenticated requests get **401**, authenticated ones that fail
the rule get **403** — both in the standard envelope. See [Security](#security) for the
full matrix and the reasoning behind the attribute checks.

### Every REST response uses one envelope

```json
{ "status": 200, "message": "12 product(s) found", "data": { } }
```

Errors use the same shape, so a client parses one structure and branches on `status`.
Validation failures put the field errors in `data`:

```json
{
  "status": 400,
  "message": "Validation failed for 2 field(s)",
  "data": { "price": "Price cannot be negative", "name": "Product name is required" }
}
```

### Catalogue query

```
GET /api/v1/products?keyword=mouse&categoryId=3&minPrice=10&maxPrice=80
                    &sortBy=price&direction=DESC&page=0&size=20
```

All parameters optional. `sortBy` is checked against a whitelist, so a bad value returns
400 instead of leaking a Spring Data `PropertyReferenceException` as a 500.

### Endpoints added in Phase 3

| | |
|---|---|
| `GET /api/v1/products/low-stock` | reorder report, lowest stock first (admin) |
| `GET /api/v1/products/{id}/related` | "customers also bought", from order history (public) |
| `GET /api/v1/categories/search` | paginated, keyword-filtered category listing (admin) |
| `GET /api/v1/orders/history` | paginated order history, optionally by status |
| `GET /api/v1/reports/sales/daily` | order count, revenue and average order value per day |
| `GET /api/v1/reports/sales/revenue` | total revenue over a window |
| `GET /api/v1/reports/orders/by-status` | counts and value grouped by status |
| `GET /api/v1/reports/products/top-selling` | ranked by units sold |
| `GET /api/v1/reports/products/missed-demand` | checkouts refused for want of stock |
| `GET /api/v1/reports/categories/revenue` | revenue per category |
| `GET /api/v1/reports/categories/summary` | product count and price range per category |
| `GET /api/v1/reports/categories/{id}/stock-distribution` | how a category's stock is spread |
| `GET /api/v1/reports/customers/top` | highest-spending customers |
| `GET /api/v1/reports/customers/lapsed` | bought before, not since a date |

The same ground is covered by GraphQL — `orderHistory`, `orders`, `searchUsers`,
`searchCategories`, `salesReport`, `catalogueReport`, `me`, `userByOrder`,
`patchUser`, `updateMyProfile`, `categoriesByTag`, `Category.tags` and
`Product.relatedProducts`. See
[Reporting is where GraphQL earns its place](#reporting-is-where-graphql-earns-its-place)
for why the report queries are not merely a mirror of these.

Everything under `/reports` is `ADMIN`, declared once on the controller class rather than
per method — every one of them aggregates across all customers, and repeating the
annotation is what eventually leaves one of them public.

Report windows are optional and half-open: `from` inclusive, `to` inclusive at day
granularity because the service adds a day before querying. Writing the predicate as
`BETWEEN from AND to` instead would silently drop everything that happened on the last
day after midnight, which is most of it.

Ranked reports do **not** accept a sort parameter. The ordering is what makes the page
mean something; re-sorting it would not reorder the rows on the page, it would change
which rows are on the page.


### Account self-service and partial updates

| | |
|---|---|
| `GET /api/v1/users/me` | the caller's own account — the only read on `UserController` that is not `ADMIN` |
| `PATCH /api/v1/users/me` | the caller editing themselves |
| `PATCH /api/v1/users/{id}` | partial update (admin) |
| `GET /api/v1/users/by-order/{orderId}` | the customer who placed an order (admin) |

`PATCH` exists because `PUT` demands the whole account back. A client changing one
phone number had to read the user, resend six fields, and hope nothing changed in
between — a read-modify-write that silently reverts a concurrent edit.

Null means "leave alone". It cannot also mean "clear", because a record cannot
distinguish an absent JSON field from an explicit `null`, and the alternatives are a
wrapper type per field or a raw `Map` with no validation at all. So `phone`, the only
nullable column, is cleared by sending `""`:

```bash
curl -X PATCH -u 'you@example.com:...' -H 'Content-Type: application/json' \
  -d '{"fullName":"New Name","phone":""}' http://localhost:8080/api/v1/users/me
```

**Self-service cannot grant a role.** `/me` takes `ProfileUpdateRequest`, which is the
admin's patch record *minus* the `role` field. Checking "may this caller set role?" in
the service would work right until someone adds a second self-service path and forgets;
a field absent from the type cannot be set through any path, so escalation is a compile
error rather than a review comment.

The two `/me` endpoints override the controller's class-level `ADMIN` rule with their
own `@PreAuthorize`. Spring resolves the most specific annotation and does not combine
the two — which is what makes this work, and what would be dangerous if it ever resolved
the other way. `UserEndpointAuthorizationTest` drives real HTTP with real credentials and
asserts both directions rather than trusting the comment.

### Category tags — sub-categorisation with no schema change

| | |
|---|---|
| `GET /api/v1/categories/{id}/tags` | tags on one category |
| `GET /api/v1/categories/tags` | every tag in use, for a filter menu |
| `GET /api/v1/categories/by-tag/{tag}` | categories carrying a tag |
| `PUT` / `POST` / `DELETE .../{id}/tags` | replace, add, remove (admin) |

Tags live in **MongoDB**, not in a relational column, which is what lets this ship
without touching the schema. That is not a workaround — it is the split the project has
followed since Phase 2: PostgreSQL owns anything transactional, MongoDB owns anything
open-ended. A tag list is a few short strings per category, read constantly, written a
handful of times a year, never part of a transaction. The same description as a review
summary.

The relational alternatives were a join table — two tables and a migration for data
nothing joins on — or a `parent_id` column, which buys one strict hierarchy where tags
give overlapping ones. A category can be both `seasonal` and `clearance`; it cannot have
two parents.

Reads degrade to "no tags" when the document store is unreachable, so a catalogue
listing never fails over an optional dependency. Writes do not degrade: an administrator
told their tags saved has to be able to believe it. The read on the *write* path does not
degrade either — treating an unreachable store as "no tags here" would turn an add into a
replace and delete the lot.

Tags are trimmed, lower-cased and de-duplicated on the way in, because "Audio", "audio"
and " audio" are three sub-categories that look like one, and the reverse lookup would
find one of them.

### SKUs are generated, never supplied

Format `CAT-YYMM-NNNNN` — `PER-2608-00042` is Peripherals, August 2026, product 42.

The tail is the primary key, so the SKU is unique by construction: no uniqueness query,
no counter table, no retry on collision. It is assigned once and never regenerated —
moving a product to another category keeps the original prefix, because the SKU is on
labels and on historical order lines.

---

## GraphQL

Same services, same repositories, different transport:

```
GraphQL -> @Controller + @QueryMapping/@MutationMapping -> @Service -> @Repository -> DB
```

The repositories carry plain `@Repository`. `@GraphQlRepository` — which auto-exposes a
repository as a data fetcher — is deliberately **not** used, because it would let GraphQL
reach the database without passing through the service layer, skipping `@Transactional`,
`@PreAuthorize`, caching, the monitoring aspect and DTO mapping. Two transports, one set
of rules.

### Batched field resolution (DataLoader)

`Product.reviewSummary` is resolved by `@BatchMapping`, Spring for GraphQL's DataLoader
wrapper:

```graphql
{
  products(filter: { size: 20 }) {
    content { id name reviewSummary { averageRating reviewCount } }
  }
}
```

Resolved per product, that is 20 MongoDB aggregations for one screen. Batched, it is
**one** `$match: { productId: { $in: [...] } }`. Measured: 12 products → 1 aggregation,
and **0** when the field is not selected, since GraphQL only resolves what was asked for.

`category` and `stockQuantity` are *not* batch-resolved, and do not need to be — the
service already fetch-joins the category and loads stock for a whole page in one query,
so a DataLoader there would add machinery for no gain.

### Reporting is where GraphQL earns its place

Phase 3 gave the two transports the same coverage, but the reporting endpoints are not
just a mirror of the REST ones.

`salesReport` and `catalogueReport` are types whose **every field is a resolver**:

```graphql
query {
  salesReport(from: "2026-07-01", to: "2026-07-31") {
    totalRevenue
    daily { day revenue }
    byStatus { status orderCount }
    topProducts(limit: 5) { productName unitsSold }
  }
}
```

That is four dashboard panels in one request. Over REST it is four calls, each paying
authentication again — which [§6.5](docs/performance-report.md) measured at ~95 ms
apiece.

The second half matters more. A dashboard that renders only the revenue headline asks
only for `totalRevenue`, and the `date_trunc` group-by behind `daily` **never runs**.
REST cannot offer that: `/reports/sales/daily` computes the series whether the caller
draws it or not. A test asserts it with Hibernate's statement counter rather than by eye.

`relatedProducts` is a field on `Product` for the same reason `reviewSummary` is — it
belongs to a product, and costs nothing when unselected. Unlike `reviewSummary` it is
**not** batched: a catalogue page selecting it for twenty products would run twenty
self-joins, so it is meant for a detail view. Batching it would mean rewriting the
bought-together query to group over a set of anchor products, which is worth doing once
something actually asks for it that way.

Dates are ISO-8601 strings, not a custom scalar. Timestamps have been plain strings since
Phase 2, and adding a scalar now would change the wire format of every existing field for
the sake of four arguments. The cost is that a malformed date arrives as a valid `String`,
so `GraphQlDates` rejects it as a `BAD_REQUEST` naming the argument.

### Authorization lives on the methods

`/graphql` is a single POST endpoint, so URL rules cannot distinguish a public catalogue
query from a private one. Every non-public query and mutation carries its own
`@PreAuthorize`. There is no path rule underneath acting as a safety net, which *is* true
for REST — a difference that already caused one real defect (see the performance report,
§6.6).

The report field resolvers are the one place `@PreAuthorize` is deliberately **absent**,
and the reasoning is worth stating because it looks like the same omission. A
`@SchemaMapping` is only ever invoked with a source object of its parent type; nothing but
the `ADMIN`-gated root query returns a `SalesReport` or a `CatalogueReport`; so there is no
path to those fields that has not already been refused.

Phase 3 also fixed a second defect of the §6.6 family, found while testing the above.
Method security throws `AccessDeniedException` when a signed-in caller lacks the role, but
`AuthenticationCredentialsNotFoundException` when there is **no principal at all**.
`GraphQlExceptionResolver` classified only the first, so an unauthenticated call to any
admin query or mutation came back as `INTERNAL_ERROR` — "you need to sign in" reaching the
client as "we crashed", indistinguishable from a genuine fault and impossible to act on.
It now answers `UNAUTHORIZED`, matching what `GlobalExceptionHandler` had always done on
the REST side. Both paths have a test.

---

## Cross-cutting concerns

Two aspects and one Lombok setting carry what would otherwise be repeated in every class.

### Logging is an aspect, not a field in every class

`MethodLoggingAspect` logs entry with named arguments, exit with the shape of the result,
and failures at `WARN`, for the whole service layer. It replaced the `@Slf4j` field and
the hand-written `log.debug("Deleted category {}", id)` that had accumulated in five
services — lines that all said the same thing in slightly different words, each one a
chance to forget or to log something that should not be logged.

It sits alongside `ExecutionTimeAspect` on the same pointcut and answers a different
question: that one measures **how long** and writes the access-log document, this one
records **what was asked for**. `@Order` makes the logging outer, so the timing stays a
measurement of the service rather than of the logging around it.

The logger is resolved per advised class rather than being the aspect's own. A single
logger would file every line under `MethodLoggingAspect` and make `logging.level`
all-or-nothing.

**`LogSanitizer` is why this is not four lines.** `UserRequest` is a record, and a
record's generated `toString` prints every component — so the naive version of this
aspect writes `password=hunter2` into a file that outlives the process. Arguments named
like credentials are replaced; records carrying such a component are replaced *whole*
rather than field by field, because redacting per-component means reimplementing
`toString` and getting it wrong the day someone adds a field; collections are logged by
size; everything else is truncated. It errs towards redacting — a missing value is an
inconvenience, a logged password is an incident.

Nine classes keep `@Slf4j`, deliberately. Six are swallowed-exception warnings, the only
record that something failed silently — which an aspect cannot produce, because no
exception propagates. Three are business events at `INFO` (order placed, order cancelled,
stock shortfall) that would vanish in production, where this package runs at `INFO` and
the aspect writes at `DEBUG`.

Controllers are not advised. They are thin by design, so advising them doubles every line
for no new information.

### Constructors are generated

26 classes use `@RequiredArgsConstructor`; 101 lines of "declare the field, repeat it as a
parameter, assign it" are gone.

`lombok.config` carries `@Value` and `@Qualifier` onto the generated parameters. Without
that setting Lombok silently drops the annotation, which is worse than a compile error:
`PaginationSupport` would start with zeros in its page-size fields and fail at the first
request that omitted `size`, not at startup. `PaginationSupportInjectionTest` asserts the
injected defaults arrive as 20 and 100, because nothing else in the suite exercises the
defaults rather than passing sizes explicitly.

Four classes keep hand-written constructors, each for a reason a generated one cannot
cover: `ReviewRepository` and `AccessLogRepository` *derive* a field from a parameter
rather than assigning it; `DataSeeder.Seeder` is constructed positionally by a `@Bean`
method and Lombok orders parameters by field declaration, which differs — and two of its
arguments are both `SeedPassword`, so a wrong reordering would compile and be wrong;
`SeedPassword` is a value object with a private constructor and a factory.

---

## Security

| | |
|---|---|
| Authentication | JWT bearer tokens (HS256), HTTP Basic, and Google OAuth2 |
| Authorization | RBAC (`ADMIN`, `STAFF`, `CUSTOMER`) + ABAC via `@PreAuthorize` |
| Password hashing | BCrypt via `DelegatingPasswordEncoder` |
| Legacy hashes | `{sha256}` read-only, auto-upgraded to `{bcrypt}` on next login |
| Sessions | none on the API; one short-lived session on the OAuth2 and CSRF-demo chains |
| Revocation | in-memory `ConcurrentHashMap` keyed by `jti`, swept on a timer |
| Audit | authentication and authorization events to MongoDB, 90-day TTL |

Stored hashes carry their algorithm as a `{prefix}`, which is what makes the next
algorithm change a one-line edit instead of a migration.

### Signing in

```bash
curl -s -X POST http://localhost:8080/api/v1/auth/login \
  -H 'Content-Type: application/json' \
  -d '{"login":"admin@smartecommerce.rw","password":"<the seeded password>"}'
```

Returns an access token (15 min) and a refresh token (7 days). Send the access token
as `Authorization: Bearer <token>`. HTTP Basic still works everywhere the token does —
it is what Swagger UI's **Authorize** dialog speaks, and dropping it would have broken
the existing test suite to gain nothing.

| Endpoint | Auth | Purpose |
|---|---|---|
| `POST /api/v1/auth/login` | none | e-mail or username + password → token pair |
| `POST /api/v1/auth/refresh` | none | refresh token → new pair; the old refresh token is retired |
| `POST /api/v1/auth/logout` | bearer | revokes the presented token |
| `GET /oauth2/authorization/google` | none | starts the Google handshake |

**Known cost:** a Basic-authenticated call verifies the password on *every* request, and
BCrypt is deliberately slow — ~95 ms per call. A bearer token skips that entirely: the
signature check is microseconds and the filter performs no database read. See the
performance report §6.5.

### Four filter chains, because CSRF is not a global setting

CSRF protection defends against exactly one thing: a credential the browser attaches to a
cross-site request *by itself*. This application has both kinds of surface, so it has one
chain for each rather than an argument in a comment.

| Order | Matches | Session | CSRF | Why |
|---|---|---|---|---|
| 1 | `/api/v1/session/**` | yes | **on** | Cookie-authenticated. A forged cross-site POST would arrive authenticated; the token is the defence. |
| 2 | `/oauth2/**`, `/login/**` | yes | **on** | The handshake must remember the `state` it sent across a redirect, and that comparison is only meaningful if the session holding it is not forgeable. |
| 3 | the Thymeleaf pages | yes | **on** | Every form here is a state-changing POST authenticated by a cookie. This is also the only chain that can carry the MFA filter, because "this session presented a code" needs a session. |
| last | everything else | no | **off** | Credentials travel in an `Authorization` header no browser attaches on its own. Nothing for a forged request to ride on. |

Chain 1 is a demonstration surface and nothing else routes through it. `GET
/api/v1/session/csrf` hands out the token and plants the `XSRF-TOKEN` cookie — that side
effect is the reason it exists, because since Spring Security 6 the token is resolved
lazily and a client that never asks for it gets no cookie. `POST /api/v1/session/whoami`
then returns 403 without the `X-XSRF-TOKEN` header despite a perfectly valid session,
which is the forged request being stopped.

Chain 2 only exists when Google is configured — see below.

The order is declared on each `@Bean`, not on the `@Configuration` class. `@Order` on a
configuration sequences the class and says nothing about where its `SecurityFilterChain`
lands; getting that wrong makes the API's catch-all swallow every UI path, and Spring
Security refuses to start rather than let it happen silently.

### The browser pages

Server-rendered Thymeleaf, at `/login`, `/dashboard`, `/catalog`, `/mfa-setup` and
`/mfa-verify`. They exist to make the security model *executable* rather than described:
every claim on this page is a button that calls the real endpoint and prints the status
code it got back.

| Page | Shows |
|---|---|
| `/login` | credentials form, and **Sign in with Google** |
| `/mfa-setup` | QR code and typeable secret for enrolment |
| `/mfa-verify` | six-digit challenge |
| `/dashboard` | principal id, role badge, auth provider, authorities, and probe buttons |
| `/catalog` | interactive console for the HTTP `QUERY` search |

The dashboard deliberately includes probes **expected to be refused**. `sec:authorize`
hides what a caller cannot use, but hiding is presentation — those buttons call the
endpoints anyway, so a 403 comes from the server and is visible as a 403.

**The probes send a bearer token, not the session cookie**, and that is forced rather than
stylistic. The API chain is stateless, which means Spring Security installs a
`NullSecurityContextRepository` there and never reads the session — a page that sent only
its cookie would be refused by every endpoint it offered. Teaching that chain to read
sessions would be the shorter fix and the wrong one: it has CSRF disabled precisely
because it carries no ambient credential, so accepting a cookie would let any origin drive
a signed-in user's browser against it.

So `/dashboard` mints a short-lived token for each render and the page uses that, with
`credentials: 'omit'` so the cookie is demonstrably not what authenticates the call. The
token is minted in a handler that sits *behind* the MFA filter, so a session that has not
cleared its second factor never receives one, and it carries the caller's own role — a
`CUSTOMER` holding it still gets 403 from `/api/v1/users`.

No CDN. One stylesheet in the layout fragment: pulling script and style from a
third-party origin onto a page that renders an authenticated session is the wrong lesson
to sit beside a CSRF discussion, and it keeps the pages working with no network. Search
results are written with `textContent`, never `innerHTML` — product names are
operator-supplied data, and building markup out of them is how a catalogue entry becomes
stored XSS.

### Multi-factor authentication

```java
@Configuration
@EnableMultiFactorAuthentication(
        protectedPaths     = {"/dashboard/**", "/catalog/**"},
        mandatoryForRoles  = {UserRole.ADMIN, UserRole.STAFF})
public class WebUiSecurityConfig { … }
```

Shaped after `@EnableWebSecurity`: it *imports* the infrastructure, so deleting the
annotation deletes the feature and leaves nothing half-wired. Which paths are sensitive
and which roles must carry a factor are attributes because both are business decisions,
not implementation details.

**TOTP, never a code sent somewhere.** A code that travels can be read at a mail provider
or by whoever completes a SIM swap. A TOTP secret is exchanged once, at enrolment, and
every code after that is computed on the device — there is nothing in transit to
intercept.

```
sign in ──▶ MfaAuthenticationFilter
            ├─ not a protected path              ──▶ through (or the challenge loops)
            ├─ not authenticated                 ──▶ through; sign in comes first
            ├─ session already verified          ──▶ through
            ├─ not enrolled, role does not require it ──▶ through
            ├─ not enrolled, role requires it    ──▶ 302 /mfa-setup
            └─ enrolled                          ──▶ 302 /mfa-verify
```

Mandatory for `ADMIN` and `STAFF`; optional for `CUSTOMER`. Forcing a shopper to own an
authenticator app before they can read their own order history would lock people out of a
shop to protect what they are already looking at.

Three details that each prevent a specific lockout or bypass:

- **The secret is held in the session until its first code confirms it.** Saving it at
  generation time locks out anyone whose scan failed — they would need a factor they
  cannot produce in order to sign in and fix it.
- **Revisiting `/mfa-setup` re-offers the held secret** rather than minting a new one,
  or the authenticator ends up holding one the server has already forgotten.
- **Signing out invalidates the session**, not just the authentication. The verified flag
  lives there, so otherwise the next person at the same browser inherits a satisfied
  second factor.

The flag is a server-side session attribute, never a cookie. A client-held "MFA complete"
value is one the client can set for itself.

**Scope, stated rather than implied:** this guards the session-backed surface only. A
bearer token from `POST /api/v1/auth/login` is unaffected, because there is no session to
record the second factor in. Closing that means an `mfa` claim written at issue time and
required by the authorization rules; it is not done, and it is listed under known gaps.

### Catalogue search over HTTP QUERY

```
QUERY /api/v1/products/search
Content-Type: application/json

{"keyword":"headphones","categoryTags":["audio"],"maxPrice":250.00,
 "stockStatus":"IN_STOCK","sort":{"field":"price","direction":"ASC"}}
```

| | `GET` | `POST` | `QUERY` |
|---|---|---|---|
| Body | undefined; may be dropped | ✅ | ✅ |
| Safe / idempotent | ✅ | ❌ | ✅ |
| Cacheable | ✅ | practically no | ✅ |
| Length limit | ~2–8 KB of URL | none | none |

`GET` is semantically right and structurally wrong — this filter has no bounded size, and
exceeding a server's URL limit gives a 414 at best and a silent truncation at worst.
`POST` is structurally right and semantically wrong: it tells every intermediary the
request may change state, forfeiting caching and making a retry after a timeout unsafe.

**`RequestMethod.QUERY` does not exist** in Spring Framework 7 — the enum is closed at
eight constants — so this is mapped through `getCustomMethodCondition`, the extension
point `RequestMethodsRequestCondition` would occupy if the constant existed. It works
because Spring 7's `FrameworkServlet.service()` sends an unrecognised verb straight to
the dispatcher instead of to `HttpServlet`, which would have answered `501`.

Two things had to be widened deliberately:

- **`StrictHttpFirewall`** rejects unknown methods *before* the chain runs, which showed
  up as a bare 400 that looks like a mapping bug. The allow-list gains exactly one entry;
  `setUnsafeAllowAnyHttpMethod()` is named for what it is, and `TRACE` stays out.
- **The security matcher.** The catalogue rule is `GET`-only, so without an explicit
  `QUERY` matcher the endpoint would quietly have demanded credentials to browse a shop.

A wrong verb answers **405 with `Allow: QUERY`**. A custom-condition mismatch would
otherwise surface as a 404 and send someone off checking a URL for a resource that exists.

**The honest caveat:** `QUERY` is an IETF draft, not a published RFC. Intermediaries are
not obliged to know it and some will refuse it outright — sound behind a known ingress,
risky at an untested public edge. `GET /api/v1/products` remains for the simple case.

### CORS

One `CorsConfigurationSource` shared by every chain, bound from `app.cors.*`.

| | dev | prod |
|---|---|---|
| Origins | `localhost:3000`, `:5173`, `:8080` | `${CORS_ALLOWED_ORIGINS}`, no default |
| Methods | `GET POST PUT PATCH DELETE OPTIONS` | same |
| Headers | `Authorization`, `Content-Type`, `Accept`, `X-Requested-With`, `X-XSRF-TOKEN` | same |
| Exposed | `Authorization`, `Content-Disposition` | same |
| Credentials | `true` | `true` |

Origins are enumerated, never `*`. With `allowCredentials(true)` a wildcard is rejected by
the specification anyway, and silently permitting every origin in front of the
cookie-bearing chain is precisely what makes a CSRF token pointless. Prod has no default,
so a deployment that forgets to declare its front end fails closed.

### JWT lifecycle

Claims: `sub` (e-mail), `uid` (account id), `role`, `typ`, `jti`, `iss`, `iat`, `exp`.

`uid` is what lets an ownership rule be answered without a database round trip per
authorization decision. The cost is staleness — a role changed after issue is not seen
until the token expires — which is why the access window is 15 minutes rather than a day.

`typ` separates `ACCESS` from `REFRESH`. Without it, presenting a refresh token as an
access token would turn a credential meant to buy fifteen minutes into a week of access.

```
login ──▶ access (15m) + refresh (7d)

every request ──▶ JwtAuthenticationFilter
                  ├─ no Bearer header  ──▶ chain continues; Basic may still apply
                  ├─ bad signature / expired / typ ≠ ACCESS / jti revoked
                  │                    ──▶ context left empty, SecurityEvent(TOKEN_REJECTED)
                  └─ valid             ──▶ AppUserPrincipal into the SecurityContext

refresh ──▶ validates, revokes the presented token, mints a new pair
logout  ──▶ blacklist.revoke(jti, exp)
```

The filter never rejects a request by itself. A bad token leaves the context empty and the
chain continues — so public catalogue endpoints still serve a caller carrying a stale
token, Basic still gets its turn, and every 401 comes from the entry point that gives the
API its consistent error shape.

Refresh **rotates**: the presented token is revoked as the new pair is minted. A refresh
token stays valid for days, so leaving it usable would let a stolen copy keep working
alongside the legitimate one.

#### Revocation (the DSA piece)

`ConcurrentHashMap<String jti, Instant expiry>`. `revoke` and `isRevoked` are both O(1),
and the second runs on every authenticated request — anything with a scan in it would be
paid for on the hot path. The stored expiry is not needed to answer the question; it is
what makes the map *bounded*, swept every 10 minutes. So it is sized by *tokens revoked
while still valid*, not by tokens ever issued.

Only the `jti` is stored, never the token: a blacklist holding signatures would be a
second credential store.

**Stated limitation:** this is per-instance. A token revoked on one replica stays valid on
another until it expires by itself. The 15-minute access TTL, not the blacklist, is the
real upper bound. Cluster-wide revocation needs shared state, which is outside this
project's dependency set.

### Google OAuth2

Only `client-id` and `client-secret` are needed — the registration id `google` matches
Spring Security's built-in `CommonOAuth2Provider`, which supplies the scopes, redirect URI
and endpoints.

```bash
export SPRING_SECURITY_OAUTH2_CLIENT_REGISTRATION_GOOGLE_CLIENT_ID=...
export SPRING_SECURITY_OAUTH2_CLIENT_REGISTRATION_GOOGLE_CLIENT_SECRET=...
```

Register `http://localhost:8080/login/oauth2/code/google` in the Google Cloud console; a
mismatch there is the most common cause of a failed handshake.

Leave them unset and the OAuth2 chain is not registered at all — the application starts and
behaves exactly as it did without social sign-in. Nothing else may be set under
`registration.google.*` either: Spring Boot builds a registration for any id it finds a key
under, and one with an empty client id fails validation at startup.

On callback, `CustomOAuth2UserService` resolves the Google identity to a `users` row:

| Case | Outcome |
|---|---|
| E-mail unknown | new account, always `CUSTOMER` |
| E-mail known, already Google | reused |
| E-mail known, local password account | **linked**, password kept |

Linking rather than refusing matters. Refusing would tell the caller the address is
registered — the account enumeration the login form is careful to avoid — and creating a
second row would split one person's history across two accounts. It is safe only because
the address is verified, which is checked before any of this is reached.

A Google account still carries a `password_hash` because the column is `NOT NULL`, but it
is 32 random bytes hashed and discarded, so no input produces it. A fixed placeholder
would give every OAuth2 account in the system the same password.

The tokens come back **in the response body, never in a redirect URL**. A token in a URL
ends up in browser history, in the `Referer` sent to the next site, and in every proxy log
along the way — none of them a place a credential can be recalled from. A redirect target
is deliberately not offered as an option.

### RBAC

| Capability | ADMIN | STAFF | CUSTOMER |
|---|:--:|:--:|:--:|
| Browse catalogue | ✅ | ✅ | ✅ |
| Create / update product, category, stock | ✅ | ✅ | ❌ |
| **Delete** product / category | ✅ | ❌ | ❌ |
| Place an order | ✅ | ✅ | ✅ own id only |
| Read an order | ✅ | ✅ | ✅ own only |
| Advance order status | ✅ | ✅ | ❌ |
| Cancel a **paid** order | ✅ | ⚠️ under the limit | ❌ |
| Read / edit own profile | ✅ | ✅ | ✅ |
| Manage accounts, assign roles | ✅ | ❌ | ❌ |
| Reports | ✅ | ✅ | ❌ |
| Access logs, security events | ✅ | ❌ | ❌ |
| Delete a review | ✅ | ✅ | ✅ own only |

Staff get the operational half of the catalogue but not the destructive verbs: every other
write can be undone by a second write, while a delete removes the entry outright.

Security events are ADMIN-only and deliberately not shared with staff — the collection
records who signed in from where and what they were refused, which is exactly the
reconnaissance material an insider would want.

### ABAC

Roles answer *who is asking*. They cannot answer *whose order is this*, *has it shipped*,
or *how much money does cancelling it move* — and those are what separate a customer
reading their own history from one walking the id space of everybody else's.

The rules live in `SecurityService` as ordinary methods, called as
`@PreAuthorize("isAuthenticated() and @securityService.canViewOrder(#id, authentication)")`.
Written inline they would be duplicated across REST and GraphQL, unreachable from a test,
and a typo would fail at runtime as an expression that quietly evaluates truthy.

| Rule | Attribute | Guards |
|---|---|---|
| `isSelf` | principal id == path id | `GET /users/{id}` |
| `canActAs` | principal id == body `userId` | `POST /orders`, `POST /reviews` |
| `canViewOrder` | ownership **or** operator | `GET /orders/{id}`, `order(id)` |
| `canReadHistoryOf` | ownership **or** operator | `/orders`, `/orders/history` |
| `canCancelOwnOrder` | ownership **and** `status == PENDING` | customer self-cancel |
| `canTransitionOrder` | role × target status × order value | `PATCH /orders/{id}/status` |
| `canDeleteReview` | authorship **or** operator | `DELETE /reviews/{id}` |
| `isActive` | account row, not the token | composed into writes |

Three of these are worth spelling out.

**`canActAs`** — `POST /api/v1/orders` and `POST /api/v1/reviews` name their author in the
request body. Without this rule any authenticated caller could place an order in somebody
else's name: stock reserved, total on their history, and nothing in the request invalid.

**`canTransitionOrder`** — a staff member advancing an order through fulfilment is routine.
Cancelling one already paid for reverses a payment, and above
`app.security.abac.staff-cancellation-limit` (500.00 by default) that becomes an
administrator's decision. This is the rule a role check cannot express: *the same person,
the same operation, permitted or refused on a property of the resource.*

**`isActive`** reads the account row rather than the token. A token is a statement about
the past; disabling an account has to take effect immediately, not whenever the holder's
token happens to lapse.

Two implementation notes that look like noise and are not:

- Role predicates read **granted authorities**, not the principal's field. Only ownership
  needs the account id, and tying a role check to one principal type makes it deny silently
  under any other authentication mechanism.
- Every annotation is prefixed `isAuthenticated() and …`. With no principal, reaching the
  authentication through a root *method* propagates the exception as a 401, while reading it
  as a SpEL *property* — which passing it to `@securityService` requires — wraps it and
  reports a 500. `and` short-circuits, so the property is never read in that case.

Ownership lookups read one scalar (`SELECT o.user.id FROM Order o WHERE o.id = :id`), not
the aggregate. An authorization check running before every guarded handler must not cost
more than the query it protects.

### Audit trail

Every sign-in, refusal, token issue and revocation is recorded to the
`security_events` collection: type, principal, role, path, client IP, user agent and a
one-sentence reason. Readable at `GET /api/v1/security/events` (ADMIN).

Recording is done by **listening** to the events Spring Security already publishes, not by
instrumenting call sites — authentication succeeds or fails through four different
mechanisms, and a denial can come from a filter rule or any of the `@PreAuthorize`
annotations across a dozen controllers.

Authorization denials are the exception: Spring publishes nothing for them without a
`SpringAuthorizationEventPublisher` bean. `SecurityAuditConfig` registers it — without that
one line the listener would compile, read correctly, and never fire for a 403.

Writes are asynchronous on the same bounded, discard-on-full executor the access log uses,
and cannot fail a request. When Mongo is unreachable the whole event is re-emitted to the
application log, so the record survives even when the store does not. A TTL index prunes at
90 days.

**Nothing records a password, a token string, or an `Authorization` header.** An audit trail
holding the credential is a second copy of the credential, in the one place designed to be
kept for 90 days and read by administrators.

### Setting it up

```properties
# dev and test declare a throwaway key; prod reads JWT_SECRET from the environment
app.jwt.secret=<base64, at least 32 bytes decoded>
```

There is no default and no fallback. A signing secret with a fallback value is a secret
every deployment of this project shares, which means anyone who has read this repository
could mint a token for any account — the same reasoning that removed the seeded admin
password in Phase 3. Startup fails loudly if it is missing or too short.

Existing databases need `docs/sql/migration-phase4.sql`, which adds `auth_provider`,
`provider_id` and `enabled` to `users`, and `docs/sql/migration-phase5.sql`, which adds
`mfa_secret` and `mfa_enabled`. Dev (`ddl-auto=update`) adds them by itself; prod runs
`validate` and will refuse to start without them.

`mfa_secret` is stored in plain text, and that is not an oversight: unlike a password it
has to be readable to verify a code, so hashing it would make it useless. The consequence
is worth being explicit about — anyone who can read that column can mint valid codes for
that account, so it deserves the same protection as `password_hash`.

Google sign-in stays optional. Leave the client credentials unset and the OAuth2 chain is
not registered, and the login page says so in place of the button rather than offering one
that leads nowhere.

That mattered more than it looks. With the chain absent, `/oauth2/authorization/google`
fell through to the stateless API's catch-all and came back as *"Authentication required.
Send your account e-mail and password using HTTP Basic authentication"* — a reply with
nothing to do with what was clicked. Those paths are now explicitly permitted on that
chain so an unconfigured deployment answers a plain **404**, which is the truth.

#### OIDC and OAuth2 are different extension points

The `google` registration requests the `openid` scope, which makes the flow **OpenID
Connect**. Spring Security then consults `oidcUserService` and ignores `userService`
entirely — they are not interchangeable, and assuming they were is what broke Google
sign-in outright: the default `OidcUserService` ran, no local account was ever resolved,
and the success handler was handed a `DefaultOidcUser` it could do nothing with.

Both are now registered, and both end at `OAuth2AccountMapper`, so there is one definition
of what linking an account means regardless of which flow arrives.

The failure was worse than a failed login. `AbstractAuthenticationProcessingFilter` writes
the authentication to the session *before* the success handler runs, so a rejected
principal left the browser signed in as something no page could read — `@AuthenticationPrincipal
AppUserPrincipal` resolved to `null` and every protected page threw. Two guards now close
that:

- The success handler **clears the session** when it cannot resolve a local account, rather
  than leaving a half-signed-in browser behind.
- `MfaAuthenticationFilter` **refuses** an authenticated request whose principal it does not
  recognise, instead of falling through. That fall-through was a hole with two mouths: the
  second factor was skipped entirely, *and* the page then failed with a stack trace.

### The error page

`templates/error.html` replaces the Whitelabel page for anything that accepts HTML. JSON
clients are untouched — they keep the `StandardResponse` envelope from
`GlobalExceptionHandler`, which is what they can parse.

`/error` **must be permitted** in the security config. Since Spring Security 6 the filter
chain runs on ERROR dispatches too, so a 404 raised for a browser is re-dispatched to
`/error` and authorised again; left out, it matched `anyRequest().authenticated()` and every
error a signed-out visitor could produce came back as a Basic-auth 401 instead of a page.

No stack trace is rendered. An error page is shown to whoever triggered it, including
someone probing, and a trace names internal classes, library versions and query shapes. The
trace goes to the log.

A failed Google handshake now redirects a browser to `/login?oauth2_error=<code>`, where the
code is translated into something actionable — `authorization_request_not_found` becomes
"the session was lost in between; the application restarted, the browser blocked the cookie,
or the callback was opened again after the fact". The code is URL-encoded on the way in and
rendered with `th:text` on the way out, because it is provider-supplied text.

---

## Data model

PostgreSQL owns anything that must be transactional; MongoDB owns anything whose shape
varies or that is written far more often than it is read.

```mermaid
erDiagram
  USERS {
    bigint user_id PK
    string username
    string email
    string password_hash
    string full_name
    string phone
    string role
    timestamp created_at
  }
  CATEGORIES {
    bigint category_id PK
    string name
    string description
  }
  PRODUCTS {
    bigint product_id PK
    string name
    string description
    decimal price
    string sku
    bigint category_id FK
    timestamp created_at
  }
  INVENTORY {
    bigint inventory_id PK
    bigint product_id FK
    int quantity
    timestamp last_updated
  }
  ORDERS {
    bigint order_id PK
    bigint user_id FK
    timestamp order_date
    string status
    decimal total_amount
  }
  ORDER_ITEMS {
    bigint order_item_id PK
    bigint order_id FK
    bigint product_id FK
    int quantity
    decimal unit_price
  }

  USERS ||--o{ ORDERS : places
  ORDERS ||--|{ ORDER_ITEMS : contains
  PRODUCTS ||--o{ ORDER_ITEMS : referenced_in
  CATEGORIES ||--o{ PRODUCTS : groups
  PRODUCTS ||--o| INVENTORY : has_stock_row
```

**MongoDB collections** (no foreign keys — the link is by value):

- `reviews` — rating, comment, tags, photos, helpful votes. Variable shape: some reviews
  have photos, most do not. Relationally that is a wide table of nullable columns.
- `access_logs` — one document per service-method invocation, written by the monitoring
  aspect. Append-only, never joined, read by time range.

Why the split matters in practice: placing an order writes an order, N items and N stock
decrements, and either all of it happens or none does. That is what `@Transactional` and
foreign keys give you, and it is not something to hand-roll.

`Inventory` is 1:1 with `Product` rather than a column on it, because stock changes far
more often than product metadata.

---

## How correctness is enforced

**Order placement** is the one operation that genuinely needs ACID. Stock is reserved
with a conditional update:

```sql
UPDATE inventory SET quantity = quantity - :amount
WHERE product_id = :productId AND quantity >= :amount
```

Zero rows updated means insufficient stock — check and decrement in one statement, with
no read-then-write race. If any line fails, the whole order rolls back: no partial order,
no stock reserved against an order that was never created.

The transaction attributes are declared rather than inherited:

```java
@Transactional(propagation = Propagation.REQUIRED,
        isolation = Isolation.READ_COMMITTED,
        timeout = 15,
        rollbackFor = Exception.class)
```

`READ_COMMITTED` is PostgreSQL's default and is stated so the assumption is visible
rather than inherited from a server setting somebody could change. Nothing here needs
more: the conditional update already makes check-and-take atomic, so there is no
read-then-write window for a stronger level to protect. `REPEATABLE_READ` would not make
this safer — it would make two customers buying the same product abort each other with
serialization failures instead of queueing. The timeout exists because a stalled checkout
holds inventory row locks that every other buyer of that product is waiting behind.

**Repeated basket lines are merged.** Left unmerged, two decrements of 3 against 5 units
take 3 and then fail — rolling back a checkout that a single line of 6 would also have
failed, but reporting the wrong requested quantity, and only after moving stock.

**A failed checkout still leaves a record.** `CheckoutAuditServiceImpl` writes the
shortfall on a `REQUIRES_NEW` transaction, one statement before the checkout rolls back.
Under the default `REQUIRED` the insert would join that transaction and be rolled back
with it — the record of the failure destroyed by the failure it records. That table is
what `/api/v1/reports/products/missed-demand` reads: sales the catalogue could not make,
which are invisible in the orders table because the order was never written.

It carries no foreign keys to `users` or `products`, deliberately. An audit row states
what was true at a moment in time; it must not block a product from being deleted later,
and it must not vanish when one is.

**Order status** follows an explicit state machine — `PENDING → PAID → SHIPPED →
DELIVERED`, with `CANCELLED` reachable from `PENDING` or `PAID`, and `DELIVERED` /
`CANCELLED` final. Cancelling returns the reserved stock.

**Deletes are guarded**: a product that appears in an order and a category still holding
products both return 409 rather than surfacing a foreign-key violation.

All of the above is asserted by `OrderTransactionRollbackTest` against a real database —
see [Build and test](#build-and-test).


---

## Concurrency and throttling

Phase 5. Three things: work the customer no longer waits for, a pool sized on purpose,
and a ceiling on how fast anyone can ask.

### Side effects are events, not steps in the checkout

Placing an order used to mean the request thread did four things: write the order, write
an audit record, send a confirmation, update a counter. Only the first is what the
customer is waiting for, and only the first has any business being inside the checkout
transaction — an unreachable MongoDB should not be able to fail an order.

`OrderServiceImpl` now publishes three immutable events and returns:

| Event | Published from | Listeners |
|---|---|---|
| `OrderCreatedEvent` | `placeOrder`, after `save` | notification, audit, analytics |
| `OrderStatusChangedEvent` | `updateStatus` | notification, audit, analytics |
| `ProductStockLowEvent` | `placeOrder`, one batched query per basket | audit, analytics |

Every listener is `@Async(EVENT_EXECUTOR)` **and**
`@TransactionalEventListener(phase = AFTER_COMMIT)`, and both halves are load bearing:

- **`AFTER_COMMIT` buys correctness.** A plain `@EventListener` fires synchronously
  *inside* the publisher's transaction, so a confirmation would be sent for an order that
  a constraint violation at flush, a later line failing its reservation, or the 15-second
  checkout timeout then rolls back. `AFTER_COMMIT` fires only if the commit succeeded.
- **`@Async` buys the latency.** `AFTER_COMMIT` alone still runs on the request thread,
  after commit but before the response is written, so the customer still waits.

Two consequences of that pairing are handled rather than discovered. The listeners run
with **no transaction and no session** — the async hand-off leaves the transactional
context entirely — which is why every event is an immutable record of scalars rather than
a JPA entity; a lazy association touched on another thread after the session closed
throws, and does so non-deterministically. And an exception has **nowhere to propagate**,
because the request returned before the listener ran, so each listener catches its own
and `AsyncConfig` registers an `AsyncUncaughtExceptionHandler` as the backstop.

Delivery is **at-most-once and in-process**. A JVM that dies between commit and listener
loses the side effect. Acceptable for a confirmation, a counter and a lifecycle log; not
acceptable for anything that moves money, which would need a transactional outbox or a
broker.

### Three thread pools, separated by rejection policy

Not by thread count — by what should happen when the queue fills.

| Pool | Core | Max | Queue | On overflow | Work |
|---|---:|---:|---:|---|---|
| `accessLogExecutor` | 2 | 4 | 500 | **discard** | monitoring writes to MongoDB |
| `eventExecutor` | 4 | 8 | 1 000 | **CallerRuns** | order notification, audit, analytics |
| `reportExecutor` | 4 | 8 | 50 | **CallerRuns** | parallel report fan-out |

Discarding is right for a log line — if monitoring cannot keep up, lose observations, not
orders. It is wrong for an audit record, so the event pool applies back-pressure instead:
the submitting thread runs the task itself, which slows intake and lets the pool drain.
Because these events fire after commit, that costs one response some latency and puts no
order at risk.

The sizes come from the **connection budget**, not from `availableProcessors()`:

| Consumer | Max JDBC connections |
|---|---:|
| `reportExecutor` | 8 |
| `eventExecutor` — listeners touch MongoDB and heap only | 0 |
| `accessLogExecutor` — MongoDB only | 0 |
| **left for Tomcat workers** (prod pool of 20) | **12** |

"Listeners take no JDBC connection" is a design constraint, not an observation. It is why
the low-stock check runs as one batched query inside the checkout transaction rather than
in the listener, and any future listener that needs the database has to redo this
arithmetic first.

Every queue is finite. `ThreadPoolTaskExecutor` defaults to `Integer.MAX_VALUE`, which
means the pool never grows past core size, `maxPoolSize` is dead configuration, and the
rejection policy is unreachable. `AsyncConfig.getAsyncExecutor()` returns `null` on
purpose: naming a default would let an un-qualified `@Async` silently work, and silently
work is how a task lands on the wrong pool.

### The dashboard is one call, six concurrent queries

```
GET /api/v1/reports/dashboard?from=2026-07-01&to=2026-07-31
```

Six independent aggregates that an operator previously fetched with six sequential HTTP
calls. `CompletableFuture.supplyAsync` on `reportExecutor`, joined with `allOf`.

Never `ForkJoinPool.commonPool()`, which is what `supplyAsync` uses with no executor: it
is sized `availableProcessors() - 1`, shared with every parallel stream in the JVM, and
built for non-blocking CPU work. Parking six threads there on blocking JDBC starves
everything else in the process.

A panel whose query failed comes back empty with `partial: true` rather than failing the
whole call — a fan-out has six ways to fail instead of one, and refusing the page because
one panel timed out would make it worse than the six calls it replaces.

Measured at **1.4–2.4× faster on a cold cache**, and on a warm cache somewhere between
1.5× faster and *slower* — see
[§12.6](docs/performance-report.md#126-d-and-e--the-dashboard-fan-out-including-where-it-loses)
for the run where the fan-out lost, and why that bounds the optimisation rather than
undermining it.

Parallel streams are deliberately **not** used anywhere. The candidate sites are DTO
mapping loops over at most a few hundred elements, where the fork and merge cost more
than the mapping — and they would run on the same common pool this design keeps clear.

### Rate limiting

Bucket4j token buckets in a servlet filter registered at
`SecurityFilterProperties.DEFAULT_FILTER_ORDER - 10` — **ahead of all four security filter
chains**. A limiter that authenticates before deciding has already spent the resource it
protects: a login flood would cost one BCrypt verification per attempt, which is the
denial of service the limit exists to prevent. At ~320–380 ns per permitted request
against a ~95 ms authentication, that trade is not close.

| Tier | Paths | Limit | Refill |
|---|---|---:|---|
| `AUTHENTICATION` | `/api/v1/auth/login`, `/refresh`, `/api/v1/session/login`, `/login`, `/mfa/**` | 5 / min | intervally |
| `PUBLIC_READ` | `GET`/`QUERY` on `/products/**`, `/categories/**`, `/reviews/**` | 100 / min | greedy |
| `REPORTING` | `/api/v1/reports/**`, `/api/v1/analytics/**` | 30 / min | greedy |
| `MUTATION` | everything else under `/api/**` | 60 / min | greedy |
| *exempt* | `/actuator/health/**`, `/error`, `/swagger-ui/**`, `/v3/api-docs/**`, `/graphiql/**` | — | — |

**Intervally for authentication, greedy for the rest.** Greedy refill drips one token
every twelve seconds, which a patient attacker rides indefinitely with no visible
boundary; intervally releases the batch on the minute, which gives a discrete window and
makes `Retry-After` an honest number. For ordinary browsing greedy is the kinder choice —
a client that empties its bucket at second five resumes at second six rather than
stalling until the top of the minute.

Health probes are exempt, and that entry is load bearing: rate-limiting a liveness probe
gets the pod restarted under exactly the load the limiter was protecting it from.

Refusals return **429** in the same envelope as every other endpoint, with `Retry-After`
rounded up and floored at one. `X-RateLimit-Limit` and `X-RateLimit-Remaining` are on
*every* response, allowed or refused, so a client can pace itself instead of discovering
the limit by hitting it.

```json
{
  "status": 429,
  "message": "Rate limit exceeded for this endpoint. Retry in 47 second(s).",
  "data": null
}
```

**Two limitations, stated rather than hidden.**

Running before authentication means there is no `SecurityContext`, so the key is the
**source address and never the principal**. Reading the bearer token's `sub` claim without
verifying its signature was considered and rejected — the claim is attacker-controlled, so
rotating it mints unlimited buckets. The consequence is that everyone behind one corporate
NAT or a mobile carrier's CGNAT shares a bucket, which is why public reads get 100/min
rather than the 20 one person needs. `X-Forwarded-For` is honoured only when
`app.ratelimit.trust-forwarded-for=true`, default off, because it is a header the client
sets.

And the limiter is **per-instance**. Behind three replicas a client gets three times its
configured allowance. Cluster-wide enforcement needs shared state; Bucket4j has Redis and
Hazelcast back-ends for it, and neither is in this project's dependency set.

### Thread-safe structures, chosen per field

| Where | Structure | Why this one |
|---|---|---|
| `SalesAnalyticsService` — units and revenue per product | `ConcurrentHashMap<Long, LongAdder>` | `computeIfAbsent` is an atomic get-or-create; a get-then-put race would let two threads each build an adder and one overwrite the other |
| — order and revenue totals | `LongAdder` | written per order, read per dashboard: **11× faster than `AtomicLong`** under 16 threads ([§12.3](docs/performance-report.md#123-a-and-b--the-counter-and-why-it-is-not-an-atomiclong)) |
| — revenue amounts | cents in a `long` | `BigDecimal` is immutable and can only be accumulated through a CAS retry loop that degenerates under contention |
| — low-stock gauge | `AtomicInteger` | read about as often as written, so a single word beats striping and summing |
| `RateLimitRegistry` — buckets | `ConcurrentHashMap` + scheduled sweep | O(1) on every request; bounded twice, over time by the sweep and at any instant by a client ceiling |
| — permit/reject counters | `LongAdder` | same write-heavy, read-rare profile |
| `TokenBlacklistService` — revoked jti | `ConcurrentHashMap` + scheduled sweep | Phase 4; the pattern the limiter reuses |

A `ReentrantReadWriteLock` around a plain `HashMap` was considered for both maps and
rejected in both: readers would take a lock they do not need, and every
first-request-from-a-new-key would serialise behind one exclusive writer. A read-write
lock earns its place when the guarded structure has *no* concurrent variant.

The bucket registry is bounded twice on purpose. The sweep bounds it over time; the
`max-tracked-clients` ceiling bounds it at any instant, for the case where addresses
arrive faster than the sweep runs — an unbounded version is a memory-exhaustion bug with
an attacker-controlled growth rate, since rotating source addresses is free. On reaching
the ceiling the filter **fails closed**: a limiter that stops limiting exactly when it is
under attack is not a limiter.

### Live counters

```
GET    /api/v1/analytics                 # orders, revenue, top products, since a timestamp
GET    /api/v1/analytics/rate-limits     # permitted/rejected per tier, registry occupancy
DELETE /api/v1/analytics                 # start a new measurement window
```

Admin only, and deliberately **not** under `/api/v1/reports`. Those numbers are read from
the order history and are authoritative; these are in-heap, per-instance and lost on
restart. Serving both under one path would invite a reader to treat them as
interchangeable.

---

## Load testing and profiling

The measurements in [§12](docs/performance-report.md#12-phase-5--concurrency-connection-pooling-and-throttling)
come from an in-process harness, which by construction cannot produce a throughput figure
or a latency percentile. This is the procedure for those.

### Run the server with a flight recording

```bash
./mvnw -o spring-boot:run -Dspring-boot.run.jvmArguments="-XX:StartFlightRecording=duration=300s,filename=phase5.jfr,settings=profile"
```

JFR costs about 1 % and can stay on for the whole run, which is the only reason a
profiler's numbers are worth anything under load — a sampling profiler heavy enough to
change the timing is measuring itself.

Open `phase5.jfr` in JDK Mission Control. Four views carry the weight:

| View | What it should show |
|---|---|
| Hot Threads | `event-` and `report-` threads doing the work; Tomcat workers idle between requests |
| Java Monitor Blocked | nothing on the counter paths — that is the `LongAdder` claim, falsified if contention appears |
| Allocation profile | the bucket registry flat, not growing with request count |
| Heap after full GC | the memory footprint before against after |

VisualVM attaches live for the interactive pass: the Threads tab shows pool size tracking
queue depth, and the MBeans tab reads Hikari's pool gauges directly.

### Generate load

Three concurrent groups, so the tiers are exercised against each other rather than one at
a time: catalogue browsers on `GET /api/v1/products`, checkout users on
`POST /api/v1/orders`, and operators on `GET /api/v1/reports/dashboard`.

Warm up for **60 seconds before recording anything**, and discard it. C2 compilation and
the connection pool filling both happen in that window, and a run that includes them
measures the JVM starting rather than the application serving — the single most common way
an optimisation appears as a regression.

### Read the metrics

Enable them in `application-dev.properties` (already set — see *Phase 5 connection pool
and thread pools*), then:

```bash
curl -s localhost:8080/actuator/metrics/hikaricp.connections.pending
```

| Metric | Reads as |
|---|---|
| `hikaricp.connections.pending` | threads queued for a connection; a non-zero peak means the pool is the bottleneck |
| `hikaricp.connections.acquire` | how long borrowing takes; approaching `connection-timeout` means saturation |
| `executor.queued` | event-pool backlog; sustained growth means `CallerRunsPolicy` is about to bite |
| `executor.active` | how much of each pool is in use |

And for the application's own view, `GET /api/v1/analytics/rate-limits` gives permitted
and rejected counts per tier, plus how close the bucket registry is to its ceiling.
`DELETE /api/v1/analytics` resets both those and the sales counters, which is how a
benchmark window is started cleanly.

### Compare against a baseline

There is no `baseline` profile that switches Phase 5 off wholesale, and one would be
misleading if there were — `AFTER_COMMIT` is a correctness property, not a toggle. What
can be turned off individually, for an A/B run:

```properties
app.ratelimit.enabled=false
app.async.event.core-size=1
app.async.event.max-size=1
```

Comparing against a pre-Phase-5 build means checking out the merge commit before
`feature/async-events` and running the same load against it.

---

## Performance

| Optimization | Where | Effect |
|---|---|---|
| Batch fetching | `default_batch_fetch_size=25` | paginated order list: **52 JDBC statements → 5** |
| Aggregates in SQL | `OrderRepository.summarizeByStatus` and friends | status breakdown reads **5 rows instead of 400** |
| `existsByUserId` | `UserServiceImpl.delete` | answered by an index instead of loading 400 orders, 1 200 lines and their products |
| Caffeine caches | `CacheConfig` | product detail 10.5 ms → 0.14 ms; daily sales report 11.7 ms → 0.17 ms |
| `@CachePut` on update | `ProductServiceImpl`, `UserServiceImpl` | the entry is replaced with the new value, not dropped |
| Interface projections | reports, reorder page | selects the columns the report renders, not whole entities |
| Batched stock lookup | `ProductServiceImpl.browse` | one query per page, not per row |
| Fetch-joined category | `ProductSpecifications` | no lazy load per row |
| `@BatchMapping` | `Product.reviewSummary` | 12 aggregations → 1 |
| Async access logging | `AccessLogServiceImpl` | MongoDB write off the request thread |
| Connection pooling | HikariCP | removed the ~96 ms per-call connect cost measured in Phase 1 |
| Response compression | `server.compression` | JSON catalogue pages |
| Async event listeners | `core/event/listener/*` | order side effects off the request thread: **24–50 µs → 4–8 µs** on localhost, and one network round trip fewer wherever the stores are remote |
| Fixed-size pool | `minimum-idle = maximum-pool-size` | a cold connect is **49–71 ms**; from a warm pool it is **15–26 µs** |
| `reWriteBatchedInserts` | pgjdbc datasource property | completes `hibernate.jdbc.batch_size`: a 25-line basket goes from 25 driver round trips to 1 |
| Parallel report fan-out | `ReportServiceImpl.dashboard` | six aggregates, cold cache: **1.4–2.4× faster** (and slower once on a warm cache — see §12.6) |
| `LongAdder` counters | `SalesAnalyticsService`, `RateLimitRegistry` | **11× faster than `AtomicLong`**, 41–48× faster than a monitor, under 16 threads |
| Bucket4j throttling | `RateLimitFilter`, ahead of the security chain | **320–380 ns** per permitted request, against a ~95 ms authentication it can now cap at 5/min |

Catalogue caches are correct **by eviction** — every path that moves stock evicts the
product cache, since a cached product carries a stock figure. Sales reports are correct
**by expiry**, deliberately: every checkout changes a revenue figure, so an eviction rule
would keep that cache permanently cold. A revenue figure is a snapshot with a
five-minute staleness bound, and it says so.

`@CachePut` is only safe because the cache manager is wrapped in a
`TransactionAwareCacheManagerProxy`, which defers every put and evict until the
transaction commits. Without it the cache is written before commit, and a constraint
violation at flush would leave a value cached that the database rejected.

Full measurements — including the negative results and one measurement that had to be
discarded for being invalid — are in
[docs/performance-report.md](docs/performance-report.md), sections 11 (persistence and
caching) and 12 (concurrency, pooling and throttling).

Two things the Phase 5 figures above are **not**. They are not throughput or percentile
numbers: every one comes from an in-process JUnit harness, and the procedure for the
load-test figures is under [Load testing and profiling](#load-testing-and-profiling).
And the async and fan-out wins are measured against localhost PostgreSQL and MongoDB,
which is the best case for the *unoptimised* side — a managed store in another
availability zone makes both saving far larger, not smaller.

---

## Configuration

Four `.properties` files, no YAML:

| Profile | Schema | Notes |
|---|---|---|
| `application.properties` | — | shared settings, `dev` active by default |
| `dev` | `update` | local credentials, SQL logging, all actuator endpoints |
| `test` | `create-drop` | separate database, **seeding disabled** so tests own their fixtures |
| `prod` | `validate` | every secret from `${ENV}`, Swagger UI off, schema changes ship as reviewed migrations |

`spring.jpa.open-in-view=false` throughout, so lazy loading cannot leak into
serialization — services map to DTOs inside the transaction.

There is no embedded database on the classpath, so the `test` profile points at a real
PostgreSQL database:

```bash
createdb -U postgres smart_ecommerce_test_db
```

### Phase 3 profiling settings

The four files are **git-ignored** — they carry database credentials — so the settings
added in Phase 3 are recorded here as the reviewable copy. Apply them to your local
files.

`application.properties` (shared, all profiles):

```properties
spring.jpa.properties.hibernate.generate_statistics=false
spring.jpa.properties.hibernate.session.events.log.LOG_QUERIES_SLOWER_THAN_MS=0
spring.jpa.properties.hibernate.default_batch_fetch_size=25
spring.jpa.properties.hibernate.query.fail_on_pagination_over_collection_fetch=true
spring.jpa.properties.hibernate.query.plan_cache_max_size=512
```

`default_batch_fetch_size` is the one that matters. The paginated order list reads a
page of orders and then needs each order's lines; without batching that is one statement
per order. Fetch-joining the collection instead is not an option — a join fetch combined
with `LIMIT` returns the wrong page, and Hibernate's fallback is to read every matching
row and page in heap. `fail_on_pagination_over_collection_fetch` turns that fallback
into an exception at development time instead of a table scan in production.

`application-dev.properties` — everything on, because this is where an accidental N+1 is
meant to be noticed:

```properties
spring.jpa.properties.hibernate.generate_statistics=true
spring.jpa.properties.hibernate.session.events.log.LOG_QUERIES_SLOWER_THAN_MS=50
logging.level.org.hibernate.stat=DEBUG
logging.level.org.hibernate.SQL_SLOW=INFO
logging.level.org.springframework.cache=TRACE
logging.level.org.springframework.transaction.interceptor=TRACE
```

`logging.level.org.springframework.cache=TRACE` prints every hit, miss and eviction,
which is the only practical way to confirm an eviction rule fires on the write path it
was written for.

`application-test.properties` — statistics are asserted on by the query-count tests, so
they are collected here regardless of what dev is set to:

```properties
spring.jpa.properties.hibernate.generate_statistics=true
logging.level.org.springframework.transaction.interceptor=DEBUG
```

`application-prod.properties` — statistics off, slow-query log on. The slow-query log
costs nothing until a statement is actually slow, and it is the first thing anyone asks
for when the service is reported slow:

```properties
spring.jpa.properties.hibernate.generate_statistics=false
spring.jpa.properties.hibernate.session.events.log.LOG_QUERIES_SLOWER_THAN_MS=500
logging.level.org.hibernate.SQL_SLOW=WARN
```

### Phase 5 connection pool and thread pools

Same convention as above: the files are git-ignored, so this is the reviewable copy.

`application.properties` (shared) — the pool becomes **fixed-size** and the acquisition
timeout comes down:

```properties
spring.datasource.hikari.pool-name=ecommerce-pool
spring.datasource.hikari.maximum-pool-size=10
spring.datasource.hikari.minimum-idle=10
spring.datasource.hikari.connection-timeout=3000
spring.datasource.hikari.max-lifetime=1800000
spring.datasource.hikari.keepalive-time=300000
spring.datasource.hikari.validation-timeout=2000
spring.datasource.hikari.leak-detection-threshold=30000
spring.datasource.hikari.data-source-properties.reWriteBatchedInserts=true
```

**`maximum-pool-size`.** The PostgreSQL formula is
`((core_count × 2) + effective_spindle_count)`, and the `core_count` in it is the
**database server's**, not the application's — the pool exists to keep the database
optimally busy, not to hand every request thread a connection. A two-core managed
instance on SSD gives `(2×2)+1 = 5`; an eight-core one gives `(8×2)+1 = 17`. Ten is the
middle of that range and right for a local server; prod overrides it.

**`minimum-idle` equal to `maximum-pool-size`.** A variable pool is a pessimisation
under bursty load: it shrinks during a lull and re-pays a TCP handshake plus a
PostgreSQL backend fork — measured at ~96 ms per connect in this project's Phase 1
report — on the first request of the next burst. A fixed pool pays it once at startup.
The consequence is that `idle-timeout` becomes inert whenever the two are equal, which
is why it appears only in the `test` profile.

**`connection-timeout=3000`, down from 20 000. A bug fix, not a preference.**
`OrderServiceImpl` declares `timeout = 15` seconds on the checkout transaction, so at
20 000 a starved checkout could spend its entire transaction budget waiting for a
connection it never received. And Tomcat's 200 default worker threads against a
10-connection pool means most of them can be parked in that queue at once — saturation
presented to users as a twenty-second stall across the whole application instead of a
fast failure. Handing out an already-open pooled connection is sub-millisecond work;
three seconds is three orders of magnitude of headroom, and anything slower means the
pool is saturated, where shedding load is the correct response.

**`max-lifetime` and `keepalive-time`** are the two halves of the same problem: a
connection the pool believes is good that something in the middle has already closed.
`max-lifetime` must be *shorter* than any connection reaper between here and the
database — pgbouncer's `server_lifetime`, a load balancer's idle TCP reap, a firewall's
NAT entry — so 30 minutes sits under the common 60-minute reaper with margin.
`keepalive-time` covers the idle case, where a fixed pool holds ten connections open
overnight and a NAT device silently drops the flows.

**`leak-detection-threshold=30000`** is deliberately *longer* than the longest
legitimate operation. Set below the 15-second checkout or a slow report it produces a
false-positive stack trace on every one of them and gets ignored, which is worse than
not having it.

**`reWriteBatchedInserts`** is a pgjdbc setting, not a pool one, and it completes work
Phase 3 left half done. `hibernate.jdbc.batch_size=25` batches at the JDBC API level,
but the driver still transmits 25 separate `INSERT` messages unless this rewrites them
into one multi-row statement. A 25-line basket goes from 25 round trips to one.

Thread pools, also shared — the reasoning for every number is in `AsyncConfig`:

```properties
app.async.access-log.core-size=2
app.async.access-log.max-size=4
app.async.access-log.queue-capacity=500
app.async.event.core-size=4
app.async.event.max-size=8
app.async.event.queue-capacity=1000
app.async.event.shutdown-await-seconds=20
app.async.report.core-size=4
app.async.report.max-size=8
app.async.report.queue-capacity=50
app.inventory.low-stock-threshold=10
app.analytics.top-product-limit=10
```

`application-prod.properties` — the pool stays fixed-size through one variable, so
raising the maximum cannot silently leave the minimum behind:

```properties
spring.datasource.hikari.maximum-pool-size=${DB_POOL_SIZE:20}
spring.datasource.hikari.minimum-idle=${DB_POOL_SIZE:20}
spring.datasource.hikari.leak-detection-threshold=30000
```

The **connection budget** those twenty connections are expected to satisfy, written out
so it can be re-checked whenever a pool size changes:

| Consumer | Max connections |
|---|---|
| `reportExecutor` (the only background consumer) | 8 |
| `eventExecutor` — listeners touch MongoDB and heap only | 0 |
| `accessLogExecutor` — MongoDB only | 0 |
| **left for Tomcat workers** | **12** |

That "listeners take no JDBC connection" row is a design constraint, not an
observation. It is why the low-stock check runs inside the checkout transaction rather
than in the listener, and any future listener that needs the database has to redo this
arithmetic first.

`application-test.properties` — the one profile with a genuinely variable pool, because
a test run is a long idle period punctuated by short bursts:

```properties
spring.datasource.hikari.maximum-pool-size=5
spring.datasource.hikari.minimum-idle=1
spring.datasource.hikari.idle-timeout=30000
spring.datasource.hikari.connection-timeout=2000
spring.datasource.hikari.validation-timeout=1000
spring.datasource.hikari.leak-detection-threshold=0
app.async.event.core-size=1
app.async.event.max-size=2
app.async.event.queue-capacity=100
app.async.report.core-size=2
app.async.report.max-size=2
app.async.report.queue-capacity=20
```

Leak detection is **off** here: a debugger paused on a breakpoint inside a transaction
trips it every time, and the resulting stack trace is noise. Pools are small and
deterministic because the tests assert on what a listener did, not how fast.

`application-dev.properties` — the pool is the shared one; only the observability
differs:

```properties
logging.level.com.zaxxer.hikari.pool.HikariPool=DEBUG
logging.level.com.zaxxer.hikari.HikariConfig=DEBUG
management.metrics.enable.hikaricp=true
management.metrics.enable.executor=true
```

`HikariPool` at `DEBUG` prints the pool census every thirty seconds — total, active,
idle, waiting — which is the fastest way to see a leak or a starved pool while
developing.


---

## Build and test

```bash
./mvnw clean test
```

```bash
./mvnw spring-boot:run -Dspring-boot.run.profiles=prod
```

### What the suite covers

142 tests. All but the `SeedPassword` and `LogSanitizer` ones need a real PostgreSQL
database, and `CategoryTagTest` also needs MongoDB — there is no embedded anything on the
classpath. Create the database once:

```bash
createdb -U postgres smart_ecommerce_test_db
```

| Suite | Tests | What it proves |
|---|---:|---|
| `LogSanitizerTest` | 17 | Arguments named or shaped like credentials never reach a log line |
| `ReportQueryIntegrationTest` | 14 | Every JPQL **and native** query executes and binds to its projection |
| `CategoryTagTest` | 11 | Tags group categories, and the groups overlap the way a parent column cannot |
| `UserSelfServiceTest` | 11 | A patch touches only what was sent, and self-service cannot grant a role |
| `AbacRuleTest` | 11 | Ownership, resource state and the staff cancellation ceiling, against real rows |
| `MfaFlowTest` | 9 | Who is challenged, that a secret is saved only once confirmed, and that signing out clears the flag |
| `OidcPrincipalMappingTest` | 7 | Google's OIDC flow maps to a local account, and a principal this app cannot read is refused rather than waved past MFA |
| `ProductQueryMethodTest` | 8 | A real `QUERY` request routes, filters combine, and a wrong verb is 405 |
| `ReportGraphQLTest` | 8 | The GraphQL surface resolves, unselected panels cost nothing, both authorization paths refuse correctly |
| `SeedPasswordTest` | 7 | No default password ships; a configured one is never logged |
| `UserEndpointAuthorizationTest` | 7 | The `/me` override opens exactly two endpoints and nothing else, over real HTTP |
| `OrderTransactionRollbackTest` | 6 | Checkout commits and rolls back as a unit; the shortfall audit survives the rollback |
| `UserSearchQueryByExampleTest` | 6 | The Example probe matches on three fields, OR'd not AND'd |
| `ProductCacheBehaviourTest` | 5 | `@Cacheable`, `@CachePut` and `@CacheEvict` do what they claim |
| `WebUiApiAccessTest` | 3 | A session cookie alone stays refused by the API, and the dashboard's bearer token works without escalating the caller |
| `MethodLoggingAspectTest` | 3 | The aspect advises the service layer, and a real password reaches no log line |
| `PaginationSupportInjectionTest` | 3 | `@Value` survives Lombok's generated constructor |
| `DataSeederCredentialsTest` | 2 | Seeding an empty database creates the admin with the configured password, hashed |
| `EcommerceApplicationTests` | 1 | The whole context wires up |

Several of these exist because of a specific way the code could fail quietly.

`OrderTransactionRollbackTest` is deliberately **not** `@Transactional`. That is the
standard way to write a JPA test, and here it would make every assertion meaningless: the
service would join the test's transaction, its rollback would become a rollback of the
test, and the suite would pass whether or not `placeOrder` were transactional at all.

`ReportQueryIntegrationTest` exists because JPQL is parsed when the context starts — a
typo fails the application at boot and is impossible to miss — while **native SQL is not
checked until something runs it**. A malformed native query would sit in the repository
looking healthy until an administrator opened a monthly report.

`UserEndpointAuthorizationTest` drives real HTTP because the self-service endpoints work
by *overriding* a class-level `@PreAuthorize`. If Spring ever resolved that the other way
round, every admin endpoint on the controller would silently open to any signed-in
customer.

`ProductQueryMethodTest` dispatches an actual `QUERY` request rather than calling the
service. The mapping is assembled from three separate pieces — a composed annotation, a
custom `RequestCondition` and a `WebMvcRegistrations` hook — and any one of them being
wrong produces a 404 at request time rather than a failure at startup. It also caught the
`StrictHttpFirewall` rejection, which nothing short of a real request would have shown.

`MfaFlowTest` checks the cases where getting it wrong means somebody cannot get in: a
mandatory role that is never challenged, an optional user locked out of their own account,
a secret persisted before it was confirmed, and a verified flag surviving a sign-out.

`PaginationSupportInjectionTest` guards a failure with no compile error and no startup
error: a lost `@Value` gives a page size of zero, which only surfaces at the first request
that omits `size`.

### Benchmarks

The measurements in the performance report come from committed harnesses, skipped unless
you ask for them. Section 11:

```bash
./mvnw -o test -Dtest=Phase3BenchmarkTest,OrderPage*BenchmarkTest -Dbenchmark=true
```

Section 12:

```bash
./mvnw -o test -Dtest=Phase5BenchmarkTest -Dbenchmark=true
```

Each seeds its own rows, prints a markdown table, and deletes what it created. They are
gated on `-Dbenchmark=true` rather than `@Disabled` because a disabled test cannot be run
at all, and a benchmark nobody can re-run is a benchmark nobody should believe.

`Phase5BenchmarkTest` needs **both** PostgreSQL and MongoDB reachable — the audit
listener writes to the document store, and with it absent the side-effect measurement
would be timing a connection failure.

---

## Documentation

| | |
|---|---|
| [docs/project-implementation.md](docs/project-implementation.md) | how the code works and why, in plain language |
| [docs/performance-report.md](docs/performance-report.md) | indexing study, application-layer measurements, REST vs GraphQL, the Phase 3 persistence measurements, and the Phase 5 concurrency measurements |
| [docs/sql/schema.sql](docs/sql/schema.sql) | Phase 1 DDL, still the reference for column shapes |
| [docs/sql/migration-phase2.sql](docs/sql/migration-phase2.sql) | Phase 1 → Phase 2 schema migration |
| [docs/sql/migration-phase3.sql](docs/sql/migration-phase3.sql) | Phase 2 → Phase 3: shortfall audit table and reporting indexes |
| [docs/sql/migration-password-encoding.sql](docs/sql/migration-password-encoding.sql) | password hash format migration |
| [docs/nosql/](docs/nosql/) | document schemas for reviews and logs |

---

## Known gaps

Recorded rather than hidden:

1. **MFA does not cover the API.** The second factor is a session attribute, and the API
   is stateless, so a bearer token from `POST /api/v1/auth/login` reaches every endpoint
   without one — including for an `ADMIN`, for whom the browser flow makes it compulsory.
   The token path is therefore the weaker of the two, which is the opposite of what the
   annotation's name suggests. Closing it means writing an `mfa` claim at issue time and
   requiring it in the ABAC rules.
2. **TOTP codes can be replayed within their window.** There is no record of the last
   consumed time step, so the same six digits are accepted twice inside the same 30
   seconds. The exposure is bounded by that window — the same one an attacker would have
   had to shoulder-surf the code in — but it is a real gap.
3. **Token revocation is per-instance.** The blacklist is an in-memory map, so a token
   revoked on one replica stays valid on another until it expires by itself. The 15-minute
   access TTL is the real upper bound, not the logout call. Fixing it properly means shared
   state — Redis, or a revocation column read per request — which is outside the agreed
   dependency set.
4. **Self-service password changes still take no "current password" field.** That was
   sound while Basic auth carried and verified the password on the same request. A bearer
   token does not, so a stolen access token can now change the account's password within
   its 15-minute window. The field should be added; it has not been.
5. **No GraphQL depth or complexity limit**, and the report types made this worse rather
   than better: one document can now ask for every panel at once. Restricting it to
   operators bounds who can do it, not what it costs.
6. **`Product.relatedProducts` is not batched.** Selecting it across a catalogue page runs
   one self-join per product. `Category.tags` *is* batched; this one is documented as a
   detail-view field instead, because batching it means rewriting the bought-together
   query to group over a set of anchor products.
7. **The Phase 3 indexes are unmeasured.** `migration-phase3.sql` adds eight, chosen from
   what the new queries filter and group on, but they have not been through the
   before/after protocol the Phase 1 study used.
8. **The stock decrement still has no concurrency test.** Phase 5 added concurrent tests
   for the two structures it introduced — `SalesAnalyticsServiceTest` runs sixteen threads
   at the counters and `RateLimitFilterTest` does the same to the bucket registry — but
   the checkout path is untouched by them. The conditional decrement is still argued to be
   race-free because check and take are one statement, and there is still a pessimistic
   lock behind it, and neither claim is exercised under actual concurrent load.
9. **Dev and test database passwords still live in the git-ignored `.properties` files.**
   Nothing in the repository is a credential any more, but that is enforced by the ignore
   rule rather than by the files being safe. `prod` already reads `${DB_PASSWORD}` from the
   environment; giving `dev` and `test` the same treatment would make the files committable.
10. **Category tags have no referential integrity.** They are document-store rows keyed by
   a category id with no foreign key, so deletion is cleaned up explicitly and best effort.
   A tag document orphaned by a failed cleanup is invisible rather than harmful — the
   reverse lookup reads categories from PostgreSQL and simply finds nothing for that id —
   but nothing sweeps them up either.
11. **The ABAC rules are tested directly, the endpoints guarding with them are not.**
   `AbacRuleTest` covers ownership, resource state and the cancellation ceiling against
   real rows, which is where a wrongly-permissive rule would otherwise hide. What is not
   covered is the wiring: no test asserts that `GET /api/v1/orders/{id}` actually answers
   403 to a stranger. A correct rule attached to the wrong method would pass everything
   here.
12. ~~**No login rate limiting.**~~ **Closed in Phase 5.** `RateLimitFilter` caps
    `POST /api/v1/auth/login` at five attempts a minute per source address, ahead of the
    security chain so a refused attempt costs no BCrypt verification. Two residual
    weaknesses replace it, both documented under
    [Rate limiting](#rate-limiting): the key is the source address rather than the
    principal, so a shared NAT shares a bucket; and the buckets are per-instance, so
    behind *n* replicas the effective allowance is *n* × 5 a minute.
13. **`MethodLoggingAspectTest` is intermittently flaky.** It streams over Logback
    `ListAppender`'s plain `ArrayList` while the async access-log and security-event
    threads are still appending to it, so a full-suite run occasionally fails with a
    `ConcurrentModificationException` raised inside the test's own assertion helper — not
    in the aspect. It passes in isolation and on re-run. The fix is to copy the list
    under a lock before asserting on it.
14. **Order side effects are at-most-once.** The `AFTER_COMMIT` listeners run in-process,
    so a JVM that dies between commit and listener loses the confirmation, the audit line
    and the counter update, with nothing to recover them from. That is acceptable for what
    they currently do and would not be for anything that moves money. At-least-once needs a
    transactional outbox drained by a poller, or a broker.
15. **The event pool has never been saturated.** `CallerRunsPolicy` and the 1 000-deep
    queue are sized by the argument in `AsyncConfig`, not by observation. What actually
    happens when MongoDB is slow and the queue fills — how much back-pressure reaches the
    request threads, and how quickly — is untested.
16. **No load-test figures exist yet.** Section 12 of the performance report measures what
    an in-process harness can measure, and says so. Throughput, p95/p99 latency, CPU and
    heap under concurrent load are documented as a *procedure* under
    [Load testing and profiling](#load-testing-and-profiling) and have not been run.
17. **`reWriteBatchedInserts` is unmeasured.** The mechanism is documented by the pgjdbc
    driver and the reasoning is sound, but no before/after was taken — and the benchmark's
    own baskets are three lines, which is too small to show it.
18. **Live analytics are per-instance and lost on restart.** `SalesAnalyticsService` is an
    operational view, not an accounting record, and `/api/v1/analytics` says so in its own
    description. Behind several replicas each reports only its own share. The authoritative
    figures are the `/api/v1/reports` aggregates, which read the order history.
