// K6: Open-model mixed workload (80% Read, 15% Booking, 5% History/Cancel).
import exec from 'k6/execution';
import { DURATION, apiRequest, buildStepStages, buildSummary, detectPaginationQuery, extractBookingId, loadFixtures, openArrivalOptions, successfulBookings } from './lib/common.js';

const saved = loadFixtures();
const cancellable = [];
let cancelCursor = 0;
const mode = (__ENV.MIXED_MODE || 'steady').toLowerCase();
if (!['steady', 'spike', 'soak'].includes(mode)) throw new Error('MIXED_MODE must be steady, spike, or soak');
const rate = Number(__ENV.RATE || 350);
const spikeRates = `${Math.max(1, Math.floor(rate / 2))},${rate},${rate * 3},${rate}`;
const stagePlan = buildStepStages(__ENV.MIXED_STAGES || (mode === 'spike' ? spikeRates : ''));
const durationSeconds = mode === 'soak' ? Number(__ENV.SOAK_DURATION_SECONDS || 600) : DURATION;
if (!Number.isFinite(durationSeconds) || durationSeconds <= 0) throw new Error('Invalid soak duration');

export const options = openArrivalOptions({
    rate,
    stagePlan,
    durationSeconds,
    preAllocatedVUs: stagePlan ? 150 : 100,
    maxVUs: stagePlan ? 450 : 350,
});

export function setup() {
    if (!saved.parallelBatches?.length) throw new Error('K6 requires seeded parallel booking batches');
    return { pageQuery: detectPaginationQuery('/api/v1/bookings', saved.loadUsers[0].token, 20) };
}

export function traffic(ctx) {
    const iter = exec.scenario.iterationInTest;
    const isMeasure = exec.scenario.name === 'measure';
    const user = saved.loadUsers[iter % saved.loadUsers.length];
    const slot = iter % 20;

    if (slot < 4) {
        apiRequest('GET', `/api/v1/movies?page=${(iter % 15) + 1}&pageSize=20&status=NOW_SHOWING`);
    } else if (slot < 7) {
        apiRequest('GET', `/api/v1/movies/${saved.movieIds[iter % Math.min(80, saved.movieIds.length)]}`);
    } else if (slot < 11) {
        apiRequest('GET', `/api/v1/showtimes?movieId=${saved.dailyMovieIds[iter % saved.dailyMovieIds.length]}&date=${saved.showtimeDate}`);
    } else if (slot < 16) {
        apiRequest('GET', `/api/v1/showtimes/${saved.mixedShowtimeId}/seats`, null, { kind: 'seat_map' });
    } else if (slot < 19) {
        const bIdx = (Math.floor((iter * 3) / 20) + (slot - 16)) % saved.parallelBatches.length;
        const stId = isMeasure ? saved.mixedShowtimeId : saved.hotShowtimeId;
        const res = apiRequest('POST', '/api/v1/bookings', { showtimeId: stId, seatIds: saved.parallelBatches[bIdx].slice(0, 2 + (iter % 3)) }, {
            token: user.token, expected: [201, 409], kind: 'booking',
        });
        const id = extractBookingId(res);
        if (res.status === 201 && id && isMeasure) {
            successfulBookings.add(1);
            cancellable.push({ id, token: user.token });
        }
    } else if (cancelCursor >= cancellable.length) {
        apiRequest('GET', `/api/v1/bookings?${ctx.pageQuery}`, null, { token: user.token });
    } else {
        const item = cancellable[cancelCursor++];
        apiRequest('DELETE', `/api/v1/bookings/${item.id}`, null, { token: item.token, expected: [200, 204, 404, 409], kind: 'booking_cancel' });
    }
}

export function handleSummary(result) {
    return buildSummary('k6-mixed-peak-soak', result, { measureDurationSeconds: stagePlan ? stagePlan.totalDurationSec : durationSeconds });
}
