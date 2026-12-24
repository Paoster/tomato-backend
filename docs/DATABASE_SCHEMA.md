# Tomato: Database Schema

Related: [PRD.md](PRD.md), [TRD.md](TRD.md)

PostgreSQL holds permanent data. Redis holds locations and the job queue.

## 1. Conventions

- IDs are `BIGINT` identity columns, shared across the whole system.
- Money is stored in paise as whole numbers.
- Times are `TIMESTAMPTZ`.
- Status values are `TEXT` with `CHECK` constraints.
- A rider's or restaurant's ID is its user ID.

## 2. Relationships

```mermaid
erDiagram
    users ||--o| restaurants : "is"
    users ||--o| riders : "is"
    users ||--o{ orders : "places"
    restaurants ||--o{ orders : "receives"
    riders |o--o{ orders : "delivers"
    orders ||--|{ order_items : "contains"
    orders ||--o{ offers : "has"
    riders ||--o{ offers : "receives"
    orders ||--o{ order_events : "logs"
    orders ||--o{ payment_events : "paid by"
```

## 3. Tables

### users
All accounts. `email` and `password_hash` are empty for test actors.

| Column | Type | Notes |
|---|---|---|
| id | BIGINT | Primary key |
| role | TEXT | CUSTOMER, RESTAURANT, RIDER, ADMIN |
| name | TEXT | Required |
| email | TEXT | Unique |
| password_hash | TEXT | BCrypt |
| created_at | TIMESTAMPTZ | |

### restaurants
| Column | Type | Notes |
|---|---|---|
| user_id | BIGINT | Primary key, references users |
| lat, lng | DOUBLE PRECISION | Pickup point |

### riders
| Column | Type | Notes |
|---|---|---|
| user_id | BIGINT | Primary key, references users |
| capacity | INT | Default 2 |
| active_orders | INT | Between 0 and capacity |

### orders
| Column | Type | Notes |
|---|---|---|
| id | BIGINT | Primary key |
| customer_id | BIGINT | References users |
| restaurant_id | BIGINT | References restaurants |
| rider_id | BIGINT | Empty until accepted |
| status | TEXT | State machine |
| payment_status | TEXT | PENDING, PAID or FAILED |
| total | BIGINT | Paise |
| delivery_lat, delivery_lng | DOUBLE PRECISION | |
| idempotency_key | TEXT | Unique per customer |
| request_hash | TEXT | Detects a reused key |
| dispatch_round | INT | Which pass over riders |
| created_at, accepted_at, ready_at, picked_up_at, delivered_at, cancelled_at | TIMESTAMPTZ | Timeline |

### order_items
One row per dish in an order: name, quantity, price at the time of ordering.

### offers
One row each time an order is offered to a rider.

| Status | Meaning |
|---|---|
| PENDING | Waiting for an answer |
| ACCEPTED | Rider got the order |
| EXPIRED | No answer in 30 s |
| CANCELLED | Order was cancelled |

### order_events
History of every order: status changes, offers, payment. Used by AI support and debugging.

### payment_events
Webhook event IDs already processed. The primary key stops replays.

## 4. SQL migration

Save as `src/main/resources/db/migration/V1__init.sql`.

```sql
CREATE TABLE users (
    id            BIGINT GENERATED ALWAYS AS IDENTITY PRIMARY KEY,
    role          TEXT NOT NULL
                  CHECK (role IN ('CUSTOMER','RESTAURANT','RIDER','ADMIN')),
    name          TEXT NOT NULL,
    email         TEXT UNIQUE,
    password_hash TEXT,
    created_at    TIMESTAMPTZ NOT NULL DEFAULT now()
);

CREATE TABLE restaurants (
    user_id BIGINT PRIMARY KEY REFERENCES users(id),
    lat     DOUBLE PRECISION NOT NULL CHECK (lat BETWEEN -90 AND 90),
    lng     DOUBLE PRECISION NOT NULL CHECK (lng BETWEEN -180 AND 180)
);

CREATE TABLE riders (
    user_id       BIGINT PRIMARY KEY REFERENCES users(id),
    capacity      INT NOT NULL DEFAULT 2 CHECK (capacity > 0),
    active_orders INT NOT NULL DEFAULT 0,
    CONSTRAINT within_capacity
        CHECK (active_orders >= 0 AND active_orders <= capacity)
);

CREATE TABLE orders (
    id              BIGINT GENERATED ALWAYS AS IDENTITY PRIMARY KEY,
    customer_id     BIGINT NOT NULL REFERENCES users(id),
    restaurant_id   BIGINT NOT NULL REFERENCES restaurants(user_id),
    rider_id        BIGINT REFERENCES riders(user_id),
    status          TEXT NOT NULL DEFAULT 'PLACED'
                    CHECK (status IN ('PLACED','ACCEPTED','READY',
                                      'PICKED_UP','DELIVERED','CANCELLED')),
    payment_status  TEXT NOT NULL DEFAULT 'PENDING'
                    CHECK (payment_status IN ('PENDING','PAID','FAILED')),
    total           BIGINT NOT NULL CHECK (total > 0),
    delivery_lat    DOUBLE PRECISION NOT NULL CHECK (delivery_lat BETWEEN -90 AND 90),
    delivery_lng    DOUBLE PRECISION NOT NULL CHECK (delivery_lng BETWEEN -180 AND 180),
    idempotency_key TEXT NOT NULL,
    request_hash    TEXT NOT NULL,
    dispatch_round  INT NOT NULL DEFAULT 1,
    created_at      TIMESTAMPTZ NOT NULL DEFAULT now(),
    accepted_at     TIMESTAMPTZ,
    ready_at        TIMESTAMPTZ,
    picked_up_at    TIMESTAMPTZ,
    delivered_at    TIMESTAMPTZ,
    cancelled_at    TIMESTAMPTZ,
    CONSTRAINT one_order_per_key UNIQUE (customer_id, idempotency_key),
    CONSTRAINT rider_needed
        CHECK (status NOT IN ('PICKED_UP','DELIVERED') OR rider_id IS NOT NULL)
);

CREATE INDEX idx_orders_customer ON orders(customer_id);
CREATE INDEX idx_orders_restaurant ON orders(restaurant_id);
CREATE INDEX idx_orders_rider ON orders(rider_id);
CREATE INDEX idx_orders_waiting ON orders(ready_at)
    WHERE status = 'READY' AND rider_id IS NULL;

CREATE TABLE order_items (
    id       BIGINT GENERATED ALWAYS AS IDENTITY PRIMARY KEY,
    order_id BIGINT NOT NULL REFERENCES orders(id),
    name     TEXT NOT NULL,
    quantity INT NOT NULL CHECK (quantity > 0),
    price    BIGINT NOT NULL CHECK (price > 0)
);

CREATE INDEX idx_items_order ON order_items(order_id);

CREATE TABLE offers (
    id         BIGINT GENERATED ALWAYS AS IDENTITY PRIMARY KEY,
    order_id   BIGINT NOT NULL REFERENCES orders(id),
    rider_id   BIGINT NOT NULL REFERENCES riders(user_id),
    status     TEXT NOT NULL DEFAULT 'PENDING'
               CHECK (status IN ('PENDING','ACCEPTED','EXPIRED','CANCELLED')),
    round      INT NOT NULL DEFAULT 1,
    created_at TIMESTAMPTZ NOT NULL DEFAULT now(),
    expires_at TIMESTAMPTZ NOT NULL
);

CREATE UNIQUE INDEX one_pending_offer ON offers(order_id)
    WHERE status = 'PENDING';
CREATE UNIQUE INDEX one_accepted_offer ON offers(order_id)
    WHERE status = 'ACCEPTED';
CREATE INDEX idx_offers_rider_pending ON offers(rider_id)
    WHERE status = 'PENDING';
CREATE INDEX idx_offers_order ON offers(order_id);
CREATE INDEX idx_offers_expiry ON offers(expires_at)
    WHERE status = 'PENDING';

CREATE TABLE order_events (
    id         BIGINT GENERATED ALWAYS AS IDENTITY PRIMARY KEY,
    order_id   BIGINT NOT NULL REFERENCES orders(id),
    type       TEXT NOT NULL,
    detail     JSONB,
    created_at TIMESTAMPTZ NOT NULL DEFAULT now()
);

CREATE INDEX idx_events_order ON order_events(order_id, created_at);

CREATE TABLE payment_events (
    event_id    TEXT PRIMARY KEY,
    order_id    BIGINT NOT NULL REFERENCES orders(id),
    amount      BIGINT NOT NULL,
    received_at TIMESTAMPTZ NOT NULL DEFAULT now()
);
```

## 5. Key transactions

Parameters start with `:`. Each block is one transaction. If a step changes 0 rows, roll back. **Global lock order:** always lock `orders` first, then `offers`, then `riders`.

### Accept an offer

```sql
SELECT status, rider_id FROM orders WHERE id = :orderId FOR UPDATE;
-- idempotent repeat: if offer (:offerId) is already ACCEPTED for :riderId
-- and orders.rider_id = :riderId, return 200 without modifying state.
-- otherwise require status = 'READY' and rider_id IS NULL

UPDATE offers SET status = 'ACCEPTED'
 WHERE id = :offerId AND order_id = :orderId AND rider_id = :riderId
   AND status = 'PENDING' AND expires_at > now();

UPDATE riders SET active_orders = active_orders + 1
 WHERE user_id = :riderId AND active_orders < capacity;

UPDATE orders SET rider_id = :riderId WHERE id = :orderId;
```

### Deliver

```sql
SELECT status, rider_id FROM orders WHERE id = :orderId FOR UPDATE;

UPDATE orders SET status = 'DELIVERED', delivered_at = now()
 WHERE id = :orderId AND rider_id = :riderId AND status = 'PICKED_UP';

UPDATE riders SET active_orders = active_orders - 1
 WHERE user_id = :riderId;
```

### Cancel

```sql
SELECT status, rider_id FROM orders WHERE id = :orderId FOR UPDATE;
-- check that this role may cancel from this status

UPDATE offers SET status = 'CANCELLED'
 WHERE order_id = :orderId AND status IN ('PENDING','ACCEPTED');

-- only if a rider was assigned
UPDATE riders SET active_orders = active_orders - 1
 WHERE user_id = :assignedRiderId;

UPDATE orders SET status = 'CANCELLED', cancelled_at = now()
 WHERE id = :orderId;
```

### Idempotent create

```sql
INSERT INTO orders (customer_id, restaurant_id, total, delivery_lat,
                    delivery_lng, idempotency_key, request_hash)
VALUES (:customerId, :restaurantId, :total, :lat, :lng, :key, :hash)
ON CONFLICT (customer_id, idempotency_key) DO NOTHING
RETURNING id;
-- no row returned: read the existing order and compare request_hash
```

## 6. Useful queries

Eligible riders (IDs come from Redis, already filtered for online):

```sql
SELECT r.user_id
  FROM riders r
 WHERE r.user_id IN (:nearbyIds)
   AND r.active_orders + (SELECT count(*) FROM offers p
         WHERE p.rider_id = r.user_id AND p.status = 'PENDING') < r.capacity
   AND NOT EXISTS (SELECT 1 FROM offers t
         WHERE t.rider_id = r.user_id AND t.order_id = :orderId
           AND t.round = :round);
-- keep the nearest-first order from Redis
```

Check for violations after a load test (both should return no rows):

```sql
SELECT order_id FROM offers WHERE status = 'ACCEPTED'
 GROUP BY order_id HAVING count(*) > 1;

SELECT rider_id, count(*) FROM orders o
  JOIN riders r ON r.user_id = o.rider_id
 WHERE o.status IN ('READY','PICKED_UP')
 GROUP BY rider_id, r.capacity HAVING count(*) > r.capacity;
```

## 7. Redis keys

| Key | Type | Content |
|---|---|---|
| riders:geo | Geo set | Latest position of online riders only (used for dispatch; pruned when offline) |
| riders:last_seen | Sorted set | Rider ID, last ping time (pruned when offline) |
| riders:pos | Hash | Rider ID -> last known `{lat, lng, last_seen}` (never pruned; used for tracking/ETA) |
| dispatch:jobs | Sorted set | Job, time to run |
| ratelimit:{scope}:{route} | Counter | Bonus: expires after window (`userId` for support, `ip:email` for login) |

## 8. Optional: menus

Add only if you build browsing, as `V2__menu.sql`.

```sql
CREATE TABLE menu_items (
    id            BIGINT GENERATED ALWAYS AS IDENTITY PRIMARY KEY,
    restaurant_id BIGINT NOT NULL REFERENCES restaurants(user_id),
    name          TEXT NOT NULL,
    price         BIGINT NOT NULL CHECK (price > 0),
    available     BOOLEAN NOT NULL DEFAULT true
);

CREATE INDEX idx_menu_restaurant ON menu_items(restaurant_id);
```
