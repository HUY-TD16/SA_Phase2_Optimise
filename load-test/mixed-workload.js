import exec from 'k6/execution';
import { ARRIVAL_RATE, MAX_VUS, PRE_ALLOCATED_VUS, VUS, cleanupUsers, data, fixture, openArrivalOptions, request, summary } from './lib/common.js';

const saved = fixture(true);
const mode = (__ENV.SCENARIO_MODE || 'mixed').toLowerCase();

function buildOptions() {
    if (mode === 'spike') {
        const peak = Number(__ENV.SPIKE_RATE || Math.max(ARRIVAL_RATE * 3, 200));
        return {
            scenarios: {
                measure: {
                    executor: 'ramping-arrival-rate', startRate: Math.max(10, Math.floor(ARRIVAL_RATE / 2)), timeUnit: '1s',
                    preAllocatedVUs: PRE_ALLOCATED_VUS, maxVUs: Math.max(MAX_VUS, 300), exec: 'traffic',
                    stages: [
                        { target: ARRIVAL_RATE, duration: '15s' },
                        { target: peak, duration: '20s' },
                        { target: ARRIVAL_RATE, duration: '25s' },
                    ],
                },
            },
            thresholds: { measured_technical_error: ['rate<0.02'], 'checks{phase:measure}': ['rate==1'] },
            summaryTrendStats: ['avg', 'med', 'p(95)', 'p(99)', 'max'],
        };
    }
    if (mode === 'soak') {
        return openArrivalOptions(true, { rate: Number(__ENV.SOAK_RATE || ARRIVAL_RATE) });
    }
    return openArrivalOptions(true);
}

export const options = buildOptions();
const activeBookings = {};

export function setup() {
    cleanupUsers(saved.loadUsers.slice(0, Math.min(saved.loadUsers.length, 2 * VUS)));
}

// 80% Read (0..15), 15% Booking (16..18), 5% Cancel/History (19)
export function traffic() {
    const slot = exec.scenario.iterationInTest % 20;
    const poolSize = Math.min(saved.loadUsers.length, 2 * VUS);
    const user = saved.loadUsers[exec.vu.idInTest % poolSize];
    if (slot < 8) {
        request('GET', '/api/v1/movies?page=1&pageSize=20');
    } else if (slot < 13) {
        request('GET', '/api/v1/showtimes?movieId=' + saved.movieIds[0] + '&date=' + encodeURIComponent(saved.showtimeDate));
    } else if (slot < 16) {
        request('GET', '/api/v1/showtimes/' + saved.showtimeId + '/seats');
    } else if (slot < 19) {
        if (activeBookings[user.userId]) {
            request('DELETE', '/api/v1/bookings/' + activeBookings[user.userId], null, user.token, [200, 204], 'cleanup', 'cleanup');
            delete activeBookings[user.userId];
        }
        const res = request('POST', '/api/v1/bookings', { showtimeId: saved.showtimeId, seatIds: [user.seatId] }, user.token, [201, 409], 'booking');
        const created = data(res);
        if (res.status === 201 && created && created.bookingId) activeBookings[user.userId] = created.bookingId;
    } else {
        request('GET', '/api/v1/bookings', null, user.token);
    }
}

export function teardown() {
    cleanupUsers(saved.loadUsers.slice(0, Math.min(saved.loadUsers.length, 2 * VUS)));
}

export function handleSummary(result) { return summary('mixed-workload', result); }
