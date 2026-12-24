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
