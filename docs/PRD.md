# Tomato: Product Requirements Document (PRD)

Related: [TRD.md](TRD.md) (how it is built), [DATABASE_SCHEMA.md](DATABASE_SCHEMA.md) (how data is stored)

Items marked **(decision)** are our own choices where the brief says nothing.

## 1. Overview

Tomato is the backend of a food delivery service handling 50,000 orders a day in one city. When food is ready, the nearest free rider must be assigned within seconds. Customers watch the rider live and see an ETA. The API is what gets tested; a frontend is optional.

## 2. Goals

1. Never assign one order to two riders.
2. Never give a rider more orders than his capacity.
3. Assign ready orders to nearby riders quickly and automatically.
4. Show customers live status, rider location and ETA.
5. Accept orders only after verified payment.
6. Answer "where is my order?" and "why is it late?" from real data only.

## 3. Non-goals

- Real payments and refunds
- Frontend app (optional)
- Road routing and traffic data
- Menus and restaurant browsing (optional, see section 9)
- AI ordering agent (future scope)
- More than one city

## 4. Users

| User | Needs |
|---|---|
| Customer | Order, pay, track, ask for help |
| Restaurant | Accept orders and mark them ready |
| Rider | Report location, receive offers, deliver |
| Admin / ops | See all orders and why some are late |
| Test robot | Create test actors and drive the APIs |

## 5. User journey

1. Customer creates an order (status PLACED, payment PENDING).
2. Payment provider sends a signed webhook (payment PAID).
3. Restaurant accepts (ACCEPTED).
4. Restaurant marks the food ready (READY).
5. System offers the order to the nearest available rider.
6. Rider accepts within 30 seconds; otherwise the next rider is offered.
7. Rider picks up (PICKED_UP) while the customer tracks him.
8. Rider delivers (DELIVERED).

## 6. Functional requirements

### FR1: Authentication and roles (M1, mandatory)
- Roles: CUSTOMER, RESTAURANT, RIDER, ADMIN, using JWT.
- Users can only act on their own data. Admin can act on all.
- Invalid input is rejected. All errors share one format.

**Accepted when:** a missing token gives 401, a wrong role or someone else's data gives 403, and bad input gives 400.

### FR2: Orders and state machine (M2, mandatory)
- States: PLACED, ACCEPTED, READY, PICKED_UP, DELIVERED, CANCELLED.
- Only legal transitions are allowed.
- Order creation requires an `Idempotency-Key` header.
- The server calculates the total.
- **(decision)** Unpaid orders left in PLACED for over 30 minutes (configurable) are auto-cancelled by the sweeper with reason `PAYMENT_TIMEOUT`.

| Cancel from | Who may cancel **(decision)** |
|---|---|
| PLACED | Customer, restaurant, admin |
| ACCEPTED | Restaurant, admin |
| READY | Admin |
| PICKED_UP, DELIVERED | Nobody |

**Accepted when:** repeating a request with the same key creates one order, and every illegal transition gives 409.

### FR3: Rider locations (M3, mandatory)
- Riders send a location every 5 seconds.
- A rider silent for 60 seconds is offline.

**Accepted when:** nearby search returns only online riders, nearest first.

### FR4: Dispatch (M4, mandatory)
- Starts when an order becomes READY, outside the HTTP request.
- Offers go to one rider at a time, nearest first, within a radius.
- An offer expires after 30 seconds.
- If no rider is available, the system keeps retrying.

**Accepted when:** 100 riders and 300 orders in 2 minutes produce zero double assignments, capacity is never exceeded, and a late accept is refused.

### FR5: Live tracking (M5, mandatory)
- The customer receives status, rider location and ETA over SSE.
- A reconnecting customer immediately receives the current state.

**Accepted when:** each status change and rider ping reaches the subscriber, and the ETA changes as the rider moves.

### FR6: Payments (M6, mandatory)
- A mock provider sends a signed webhook.
- The signature is verified and each event is processed once.
- The restaurant cannot accept an unpaid order.
- **(decision)** `payment.failed` marks payment as FAILED (a later `payment.succeeded` can still mark it PAID); unknown event types are verified, recorded, and ignored with 200.

**Accepted when:** forged and old events are rejected and a repeated event changes nothing.

### FR7: AI support (M7, mandatory)
- `POST /api/support/ask` answers from order data through tool calls.
- Delays are classified for ops: NOT_LATE, PAYMENT_PENDING, RESTAURANT_SLOW, NO_RIDER_AVAILABLE, RIDER_DELAYED, UNKNOWN.
- **(decision)** Ops/admin can list orders and filter late ones (with `delay_reason`) via `GET /api/admin/orders`. Restaurants and riders can list their own orders.

**Accepted when:** the stated status matches the database, and a customer cannot ask about another's order.

### FR8: Test hooks (mandatory)
- `POST /api/eval/actors`, enabled by an environment flag.
- `GET /api/riders/:id/offers`.
- Webhook secret `whsec_aiopen_r2_test`.
- Order JSON includes `id`, `status`, `total`.

### FR9: Good to have
- G1: integration tests for dispatch races.
- G2: simulator creating 200 orders and 100 moving riders.

### FR10: Bonuses
- Rate limiting.
- Batching two orders on one route to one rider.
- Surge-aware assignment.

## 7. Non-functional requirements

Targets are **(decision)** unless the brief states them.

| Area | Target |
|---|---|
| Volume | 50,000 orders a day (about 0.6 a second on average; plan for much higher peaks) |
| Test load | 100 riders, 300 orders in 2 minutes |
| Location writes | 20 a second for 100 riders |
| First offer | Within 2 seconds of READY when a rider is free |
| Tracking delay | Under 2 seconds from ping to customer |
| API latency | 95% under 300 ms, excluding AI support |
| Recovery | No order stays stuck after a restart |
| Security | Secrets in environment variables; hashed passwords |

## 8. Deliverables

- Public GitHub repository created after the brief unlocks
- Deployed backend with `EVAL_HOOKS` enabled for grading
- API documentation at `/docs`
- README, tests and simulator

## 9. Optional: menus and browsing

Restaurants add dishes; customers list nearby restaurants and their menus. Build only after all mandatory features work. Orders must still be accepted without a menu, because test restaurants have none.

## 10. Scoring priorities

| Area | Points |
|---|---|
| Dispatch under concurrency | 20 |
| State machine and idempotency | 15 |
| Realtime tracking and ETA | 15 |
| API design and auth | 10 |
| Location store | 10 |
| Payment webhook | 10 |
| AI support | 10 |
| Engineering | 10 |
| Bonus | up to 30 |

## 11. Milestones

1. Setup, schema, auth, errors, test hooks
2. Orders, state machine, idempotency
3. Payment webhook
4. Rider locations
5. Dispatch and race tests
6. Tracking and ETA
7. AI support
8. Docs and deployment
9. Simulator and bonuses

## 12. Risks

| Risk | Mitigation |
|---|---|
| Request format differs from the test robot's | Confirm with organisers early |
| Double assignment under load | Row locks, conditional updates, database constraints, race tests |
| Host sleeps or cuts SSE | Deploy a small version early and check |
| AI provider fails or rate limits | Template answer built from the same facts |

## 13. Open questions

1. Exact body for creating an order and changing status.
2. Units of `total` and `amount` (we assume paise).
3. Expected response to a repeated webhook (we return 200 and change nothing).
4. How the test robot authenticates the SSE stream.
5. Exact body for support questions.
6. Deadline and submission method.
