-- B5.1: Lưu trữ khóa lũy thừa Idempotency-Key cho POST /api/v1/bookings (TTL 24 giờ)
CREATE TABLE booking_idempotency_keys (
    idempotency_key VARCHAR(128) NOT NULL,
    user_id         UUID         NOT NULL,
    request_hash    VARCHAR(64)  NOT NULL,
    booking_id      UUID         NULL,
    response_status INTEGER      NOT NULL,
    created_at      TIMESTAMPTZ  NOT NULL DEFAULT NOW(),
    expires_at      TIMESTAMPTZ  NOT NULL,
    CONSTRAINT pk_booking_idempotency_keys PRIMARY KEY (user_id, idempotency_key),
    CONSTRAINT fk_idempotency_booking FOREIGN KEY (booking_id) REFERENCES bookings(id) ON DELETE SET NULL
);

CREATE INDEX idx_booking_idempotency_expires_at
    ON booking_idempotency_keys (expires_at);
