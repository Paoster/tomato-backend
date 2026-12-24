# Tomato: Technical Requirements Document (TRD)

Related: [PRD.md](PRD.md), [DATABASE_SCHEMA.md](DATABASE_SCHEMA.md)

## 1. Stack

| Part | Choice |
|---|---|
| Language | Java 21 |
| Framework | Spring Boot 4.1.x, embedded Tomcat |
| Build | Maven |
| Database | PostgreSQL |
| Cache, locations, queue | Redis (6.2 or newer, for GEOSEARCH) |
| Migrations | Flyway |
| AI | Spring AI with one chat model provider |
| API docs | springdoc-openapi at `/docs` |
| Tests | JUnit, Testcontainers |
| Packaging | Docker |

## 2. Architecture

```mermaid
flowchart LR
    C[Customer] --> API
    R[Restaurant] --> API
    D[Rider] --> API
    P[Payment provider] --> API
    subgraph App[Spring Boot application]
      API[REST API]
      W[Dispatch worker]
      T[SSE gateway]
    end
    API --> PG[(PostgreSQL)]
    API --> RD[(Redis)]
    W --> PG
    W --> RD
    T --> C
    API --> LLM[AI model]
```

One deployable application, one instance. PostgreSQL is the source of truth. Data in Redis can be rebuilt.

### Modules

```
com.tomato
  auth/       registration, login, JWT, role checks
  orders/     creation, state machine, order events
  payments/   webhook
  riders/     location, offers, accept
  dispatch/   job queue, worker, sweeper
  tracking/   SSE connections, ETA
  support/    AI tools, delay classifier
  evalhooks/  test actors
  common/     errors, config, geo utilities
```

Modules call each other through services, never through another module's repository.

## 3. API specification

All bodies are JSON with snake_case names. Send `Authorization: Bearer <token>` except where noted. Money is a whole number of paise.

### 3.1 Errors

```json
{ "error": { "code": "OFFER_EXPIRED", "message": "This offer is no longer available" } }
```

| Status | Example codes |
|---|---|
| 400 | VALIDATION_FAILED, BAD_SIGNATURE, MISSING_IDEMPOTENCY_KEY |
| 401 | UNAUTHENTICATED |
| 403 | FORBIDDEN |
| 404 | NOT_FOUND |
| 409 | ILLEGAL_TRANSITION, ORDER_UNPAID, OFFER_EXPIRED, RIDER_AT_CAPACITY, ORDER_ALREADY_ASSIGNED |
| 422 | IDEMPOTENCY_KEY_REUSED |
| 429 | RATE_LIMITED |

### 3.2 Auth (no token)

`POST /api/auth/register`: `{ "name", "email", "password", "role", "lat", "lng" }`. Role is CUSTOMER, RESTAURANT or RIDER. `lat` and `lng` are required for restaurants.

`POST /api/auth/login`: `{ "email", "password" }` returns `{ "token", "id", "role" }`.

### 3.3 Create order

`POST /api/orders` (customer). Header `Idempotency-Key` (max 255 characters; missing or over-length returns 400).

```json
{ "restaurant_id": 5,
  "items": [ { "name": "Biryani", "quantity": 2, "price": 25000 } ],
  "delivery": { "lat": 19.22, "lng": 72.98 } }
```

Returns 201 with the standard order response (used by all order endpoints):

```json
{
  "id": 42,
  "status": "PLACED",
  "total": 50000,
  "payment_status": "PENDING",
  "rider_id": null,
  "restaurant_id": 5,
  "customer_id": 201,
  "items": [ { "name": "Biryani", "quantity": 2, "price": 25000 } ],
  "delivery": { "lat": 19.22, "lng": 72.98 },
  "created_at": "2026-12-23T12:00:00Z",
  "accepted_at": null,
  "ready_at": null,
  "picked_up_at": null,
  "delivered_at": null,
  "cancelled_at": null
}
```

A repeat with the same key and body returns the same order (200). A different body gives 422. Compute `request_hash` as SHA-256 of canonical JSON serialized from the validated request object with sorted property names (preserving item array order), not raw request text. Item prices come from the request because the brief defines no menu. Delivery distance has no strict cap by default (optional configurable limit, e.g. 25 km, off or generous so test runs are not blocked).

### 3.4 Read, list and update

- `GET /api/orders/{id}`: the order's customer, restaurant, assigned rider or admin.
- `POST /api/orders/{id}/status`: `{ "status": "ACCEPTED" }`. Returns the updated order.
- `GET /api/restaurants/{id}/orders?status=`: orders for that restaurant (restaurant or admin).
- `GET /api/riders/{id}/orders`: active assigned orders (`READY`, `PICKED_UP`) for that rider (that rider or admin). Riders detect cancellations by polling this.
- `GET /api/admin/orders?status=&late=true&limit=`: admin-only ops view returning orders with computed `delay_reason` (using the same classifier as AI support).

### 3.5 Riders

`POST /api/riders/{id}/location`: `{ "lat", "lng" }`, returns 204.

`GET /api/riders/{id}/offers`: pending, unexpired offers. Includes restaurant and delivery coordinates alongside the required `offer_id` and `order_id`.

```json
{
  "offers": [
    {
      "offer_id": 9,
      "order_id": 42,
      "restaurant": { "lat": 19.21, "lng": 72.97 },
      "delivery": { "lat": 19.22, "lng": 72.98 }
    }
  ]
}
```

`POST /api/riders/{id}/offers/{offerId}/accept`: returns 200 with the order, or 409. Repeating a successful accept by the same rider returns 200 without changing state.

### 3.6 Tracking

`GET /api/orders/{id}/track`, `text/event-stream`, for the order's customer or admin.

```
event: snapshot
data: {"status":"READY","rider":{"id":7,"lat":19.215,"lng":72.975,"last_seen":"2026-12-23T12:05:00Z"},"eta_minutes":12}

event: status
data: {"status":"PICKED_UP","eta_minutes":8}

event: location
data: {"lat":19.215,"lng":72.975,"eta_minutes":6,"rider_last_seen":"2026-12-23T12:06:00Z"}
```

In `snapshot`, `rider` is `null` if no rider is assigned or no position has been recorded yet. A comment line is sent every 15 seconds as a heartbeat.

### 3.7 Payment webhook (no token)

`POST /api/payments/webhook`, header `X-Signature: t=<unix seconds>,v1=<hex>`.

```json
{ "id": "evt_1", "type": "payment.succeeded", "data": { "order_id": 42, "amount": 50000 } }
```

### 3.8 Support

`POST /api/support/ask` (customer): `{ "order_id": 42, "question": "Why is it late?" }`

```json
{ "answer": "...", "status": "READY", "delay_reason": "NO_RIDER_AVAILABLE" }
```

### 3.9 Test hook

`POST /api/eval/actors`, only when `EVAL_HOOKS=true`, otherwise 404. No token.

```json
{ "riders": 100, "restaurants": 10, "customers": 20,
  "near": { "lat": 19.21, "lng": 72.97 }, "rider_capacity": 2 }
```

```json
{ "riders": [ { "id": 1, "token": "...", "capacity": 2 } ],
  "restaurants": [ { "id": 101, "token": "..." } ],
  "customers": [ { "id": 201, "token": "..." } ] }
```

## 4. State machine

```mermaid
stateDiagram-v2
    [*] --> PLACED
    PLACED --> ACCEPTED: restaurant, paid
    ACCEPTED --> READY: restaurant
    READY --> PICKED_UP: assigned rider
    PICKED_UP --> DELIVERED: assigned rider
    PLACED --> CANCELLED
    ACCEPTED --> CANCELLED
    READY --> CANCELLED
    DELIVERED --> [*]
    CANCELLED --> [*]
```

Each transition locks the order, checks the current state and role, updates, and writes an order event, all in one transaction. Notifications and dispatch jobs are sent **after commit**.

## 5. Concurrency rules

1. **Global lock order** across accept, cancel, deliver, EXPIRE and sweeper: always lock `orders` first (`SELECT ... FOR UPDATE`), then `offers`, then `riders`. Never acquire locks in another order.
2. Capacity changes use a conditional update (`active_orders < capacity`).
3. Unique indexes allow one pending and one accepted offer per order.
4. Never call the AI, Redis or an SSE client while holding a database lock.

## 6. Dispatch

### 6.1 Queue

Redis sorted set `dispatch:jobs`. Member: `DISPATCH:<orderId>` or `EXPIRE:<offerId>`. Score: time to run, in milliseconds. A worker polls every 200 ms and runs a due job only if its `ZREM` returns 1.

### 6.2 DISPATCH

1. Lock the order. Stop unless it is READY, has no rider and has no pending offer.
2. In one run, `GEOSEARCH` around the restaurant with radius 3 km, then 5 km, then 8 km (nearest first, stopping at the first radius that yields an eligible rider). Do not store radius state in Redis or PostgreSQL.
3. Exclude riders who are offline, already tried in `dispatch_round`, or have `active_orders + pending offers >= capacity`.
4. If an eligible rider remains, insert an offer expiring in 30 s and schedule EXPIRE.
5. Otherwise:
   - If online riders with free capacity were found within 8 km but all were already tried in this round, increment `dispatch_round` and requeue `DISPATCH:<orderId>` in 5 s.
   - If no free online riders exist at all, requeue `DISPATCH:<orderId>` in 5 s keeping the same `dispatch_round`.

### 6.3 EXPIRE

Lock the order. Mark the offer EXPIRED only if it is still PENDING and past `expires_at`. If changed, enqueue DISPATCH.

### 6.4 Accept

1. Lock the order (`SELECT ... FOR UPDATE`).
2. **Idempotent repeat check:** if this offer is already `ACCEPTED` for this `rider_id` and `orders.rider_id = rider_id`, return 200 with the order and change nothing.
3. Otherwise require `status = 'READY'` and `rider_id IS NULL`.
4. Set the offer `ACCEPTED` if it belongs to this rider, is `PENDING` and `expires_at > now()`.
5. Increment the rider's `active_orders` if below capacity.
6. Set the order's `rider_id`.

Any failed step in 3–6 rolls back and returns 409.

### 6.5 Sweeper (every 10 s)

- Expire overdue pending offers and enqueue `DISPATCH` for those orders.
- Enqueue `READY` orders with no rider and no pending offer (recovers lost jobs).
- Auto-cancel `PLACED` orders with `payment_status != 'PAID'` older than 30 minutes (configurable) and log an order event with reason `PAYMENT_TIMEOUT`.

### 6.6 Bonuses

- **Batching:** allow a second offer to a rider heading to the same restaurant when drop-offs are within 1.5 km.
- **Surge:** when waiting orders outnumber free riders, dispatch oldest first and prefer empty riders.

## 7. Rider locations

```
GEOADD riders:geo       <lng> <lat> <riderId>
ZADD   riders:last_seen <serverTimeMillis> <riderId>
HSET   riders:pos       <riderId> '{"lat":...,"lng":...,"last_seen":...}'
```

- `riders:geo` holds online riders only (used for dispatch). A rider is online if seen within 60 s; a job every 10 s removes stale riders from `riders:geo` and `riders:last_seen`.
- `riders:pos` holds the last known position for tracking and is never pruned by the offline cleanup job.
- Pings are not stored in PostgreSQL.
- On each ping, find the rider's active orders (`READY`, `PICKED_UP`) via a PostgreSQL query (`idx_orders_rider`) behind a small service method so it can later be swapped to a Redis set (`rider:<id>:orders`) if load grows.

## 8. ETA

Distance uses the Haversine formula. Speed is 20 km/h and cooking time 15 minutes from acceptance.

| Situation | ETA |
|---|---|
| Not ready or ready, no rider | cooking left + restaurant to customer |
| Rider assigned, not picked up | max(rider to restaurant, cooking left) + restaurant to customer |
| Picked up | rider to customer |
| Delivered or cancelled | null |

Cooking left is 0 once READY. Recalculate on each ping and status change. If an assigned rider has stopped pinging, calculate ETA from their last known position in `riders:pos` and include `rider_last_seen` in the tracking payload; if no position has ever been recorded, fall back to the "no rider" formula.

## 9. SSE gateway

- Keep `SseEmitter` objects in a concurrent map by order id.
- Send a snapshot on connect.
- Remove emitters on completion, timeout or error.
- Close the stream after a final state.
- With more than one instance, publish events through Redis Pub/Sub.

## 10. Payments

1. Read the raw body.
2. Verify `HMAC-SHA256(secret, t + "." + rawBody)` with a constant-time comparison (400 `BAD_SIGNATURE` on mismatch).
3. Reject timestamps more than 300 s from now (400).
4. In one transaction:
   - Lock the order (`SELECT ... FOR UPDATE`). If it does not exist, return 404 `ORDER_NOT_FOUND`.
   - Insert `event_id` into `payment_events` (`ON CONFLICT DO NOTHING`). If already present, return 200 with `{"duplicate": true}`.
   - Handle by event `type`:
     - `payment.succeeded`: check `amount == order.total` (400 and roll back on mismatch). If order is `CANCELLED`, keep order cancelled (event recorded). Otherwise set `payment_status = 'PAID'` (allowed from `PENDING` or `FAILED`).
     - `payment.failed`: record order event and set `payment_status = 'FAILED'` (if still `PENDING`).
     - Unknown type: keep the recorded event and return 200 with `{"ignored": true}`.

## 11. AI support

- Tools: `getOrder`, `getOrderTimeline`, `getEta`. Order and customer ids come from the verified request, not from the model.
- Ownership is checked before the model is called.
- `status` and `delay_reason` in the response come from code.
- Timeout 10 s; on failure return a template answer.

| Delay reason | Rule, first match wins |
|---|---|
| NOT_LATE | Cancelled, or delivered/open within 45 minutes of creation |
| PAYMENT_PENDING | Unpaid |
| RESTAURANT_SLOW | Not accepted in 5 minutes, or not ready 20 minutes after acceptance |
| NO_RIDER_AVAILABLE | Ready for over 3 minutes with no rider |
| RIDER_DELAYED | Rider assigned |
| UNKNOWN | Anything else |

## 12. Security

- BCrypt for passwords; signed JWT carrying user id and role, valid 24 hours.
- Role and ownership checks on every endpoint.
- Admin account is seeded on startup via an `ApplicationRunner` from `ADMIN_EMAIL` and `ADMIN_PASSWORD` if it does not already exist. Registration never allows `ADMIN`.
- Public paths (no JWT required): `/api/auth/**`, `/api/payments/webhook`, `/api/eval/**`, `/docs/**`, `/swagger-ui/**`, `/v3/api-docs/**`, `/actuator/health`. Everything else requires a valid JWT.
- The eval controller is registered only when `EVAL_HOOKS=true` (`@ConditionalOnProperty`). Because `/api/eval/**` is public, a disabled hook returns 404 instead of 401.
- The webhook is protected by its signature.
- **Bonus (build after core works):** rate limit login (keyed by IP + email) and support (keyed by user id) using Redis `INCR` and `EXPIRE`.
- No secrets in the repository.

## 13. Configuration

| Variable | Purpose |
|---|---|
| DATABASE_URL, DATABASE_USER, DATABASE_PASSWORD | PostgreSQL |
| REDIS_URL | Redis |
| JWT_SECRET | Token signing, at least 32 bytes |
| ADMIN_EMAIL, ADMIN_PASSWORD | Seeded admin account on startup |
| PAYMENT_WEBHOOK_SECRET | whsec_aiopen_r2_test |
| EVAL_HOOKS | Enables the test hook |
| LLM_API_KEY | AI provider |
| UNPAID_ORDER_TIMEOUT_MINUTES | Auto-cancel timeout for unpaid PLACED orders (default 30) |

```properties
spring.datasource.url=${DATABASE_URL}
spring.datasource.username=${DATABASE_USER}
spring.datasource.password=${DATABASE_PASSWORD}
spring.data.redis.url=${REDIS_URL}
spring.jpa.open-in-view=false
spring.jpa.hibernate.ddl-auto=validate
spring.threads.virtual.enabled=true
spring.jackson.property-naming-strategy=SNAKE_CASE
springdoc.swagger-ui.path=/docs
```

`DATABASE_URL` must be in JDBC form (`jdbc:postgresql://...`).

## 14. Testing

| Test | Expected |
|---|---|
| 20 parallel accepts for one order | At most 1 success |
| Rider of capacity 2, 5 parallel accepts | Exactly 2 succeed (disable worker via `dispatch.worker.enabled=false`, create 5 `READY` orders and insert 5 `PENDING` offers via `JdbcTemplate`, fire 5 concurrent accepts with a `CountDownLatch`, assert 2×200, 3×409, `active_orders = 2`) |
| Accept after expiry | 409, next rider offered |
| Accept and cancel together | Consistent final state |
| 10 parallel creates with one key | 1 order |
| Forged, old, repeated webhooks | No change |
| Every illegal transition | 409 |
| Another customer's order | 403 |

**Simulator:** 100 riders pinging every 5 s and accepting offers, 200 orders (and a 300 orders in 2 minutes run), then check for double assignment and capacity violations.

## 15. Deployment

Docker Compose locally. In production, host the app, PostgreSQL and Redis; check the plan keeps the app awake and allows long SSE connections. Flyway runs migrations on startup. Use `/actuator/health` for health checks.
