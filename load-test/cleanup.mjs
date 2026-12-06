import fs from 'node:fs';
const saved = JSON.parse(fs.readFileSync(process.env.FIXTURES || 'load-test/fixtures.local.json', 'utf8'));
const base = (process.env.BASE_URL || saved.baseUrl).replace(/\/$/, '');
const users = [...(saved.loadUsers || [])];
if (process.argv.includes('--after-contention-db-check')) users.push(...(saved.contenders || []));

let cancelledCount = 0;
let skippedCancelled = 0;
for (const user of users) {
    const response = await fetch(base + '/api/v1/bookings', { headers: { Authorization: 'Bearer ' + user.token } });
    if (response.status !== 200) throw new Error('Cannot list bookings for fixture user: ' + response.status);
    const result = await response.json();
    const raw = result?.data?.items || (Array.isArray(result) ? result : (result?.data || result?.content));
    if (!Array.isArray(raw)) throw new Error('Booking list did not return an array');
    for (const booking of raw) {
        if (booking.status === 'CANCELLED') {
            skippedCancelled++;
            continue;
        }
        const id = booking.bookingId || booking.id;
        if (!id) throw new Error('Booking list did not return bookingId');
        const cancelled = await fetch(base + '/api/v1/bookings/' + id, {
            method: 'DELETE',
            headers: { Authorization: 'Bearer ' + user.token }
        });
        if (cancelled.status === 422) {
            // The list response currently omits status, so a previously
            // soft-deleted booking is only identifiable from this response.
            const body = await cancelled.json().catch(() => null);
            if (body?.error?.code === 'BOOKING_CANNOT_BE_CANCELLED'
                    && /already been cancelled/i.test(body.error.message || '')) {
                skippedCancelled++;
                continue;
            }
        }
        if (![200, 204].includes(cancelled.status)) {
            throw new Error('Cannot cancel fixture booking ' + id + ' (status ' + cancelled.status + ')');
        }
        cancelledCount++;
    }
}
console.log(`Cleanup finished: cancelled=${cancelledCount}, alreadyCancelled=${skippedCancelled}. Seeded data retained.`);
