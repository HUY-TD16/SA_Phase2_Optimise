-- Run after a contention round and before cancelling its winning booking.
-- psql -v ON_ERROR_STOP=1 -v showtime_id=<uuid> -v seat_id=<uuid> -f load-test/verify-contention.sql
-- A violation raises an exception so this can be an automated gate.
CREATE TEMP TABLE contention_target AS
SELECT :'showtime_id'::uuid AS showtime_id, :'seat_id'::uuid AS seat_id;

DO $$
DECLARE
    has_soft_delete boolean;
    active_claims bigint;
    confirmed_bookings bigint;
    duplicate_groups bigint;
    unreleased_cancelled_seats bigint := 0;
BEGIN
    SELECT EXISTS (
        SELECT 1 FROM information_schema.columns
        WHERE table_name = 'booking_seats' AND column_name = 'released_at'
    ) INTO has_soft_delete;

    IF has_soft_delete THEN
        SELECT count(*), count(DISTINCT b.id) INTO active_claims, confirmed_bookings
          FROM booking_seats bs JOIN bookings b ON b.id = bs.booking_id
          JOIN contention_target t ON t.showtime_id = bs.showtime_id AND t.seat_id = bs.seat_id
         WHERE bs.released_at IS NULL AND b.status = 'CONFIRMED';
        SELECT count(*) INTO duplicate_groups FROM (
            SELECT showtime_id, seat_id FROM booking_seats
             WHERE released_at IS NULL GROUP BY showtime_id, seat_id HAVING count(*) > 1
        ) duplicate_seats;
        SELECT count(*) INTO unreleased_cancelled_seats
          FROM bookings b JOIN booking_seats bs ON bs.booking_id = b.id
          JOIN contention_target t ON t.showtime_id = b.showtime_id
         WHERE b.status = 'CANCELLED' AND bs.released_at IS NULL;
    ELSE
        SELECT count(*), count(DISTINCT b.id) INTO active_claims, confirmed_bookings
          FROM booking_seats bs JOIN bookings b ON b.id = bs.booking_id
          JOIN contention_target t ON t.showtime_id = bs.showtime_id AND t.seat_id = bs.seat_id;
        SELECT count(*) INTO duplicate_groups FROM (
            SELECT showtime_id, seat_id FROM booking_seats
             GROUP BY showtime_id, seat_id HAVING count(*) > 1
        ) duplicate_seats;
    END IF;

    RAISE NOTICE 'CONTENTION_INVARIANT active_claims=% confirmed_bookings=% duplicate_groups=% unreleased_cancelled_seats=%',
        active_claims, confirmed_bookings, duplicate_groups, unreleased_cancelled_seats;
    IF active_claims <> 1 OR confirmed_bookings <> 1 OR duplicate_groups <> 0 OR unreleased_cancelled_seats <> 0 THEN
        RAISE EXCEPTION 'Contention invariant failed: claims=%, bookings=%, duplicates=%, cancelled_seats=%',
            active_claims, confirmed_bookings, duplicate_groups, unreleased_cancelled_seats;
    END IF;
END $$;
