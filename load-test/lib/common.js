import http from 'k6/http';
import exec from 'k6/execution';
import { check, fail } from 'k6';
import { Counter, Rate, Trend } from 'k6/metrics';

export const BASE = (__ENV.BASE_URL || 'http://127.0.0.1:8080').replace(/\/$/, '');
export const VUS = Number(__ENV.VUS || 10);
export const WARMUP = Number(__ENV.WARMUP_SECONDS || 30);
export const DURATION = Number(__ENV.DURATION_SECONDS || 120);
export const LOAD_MODEL = (__ENV.LOAD_MODEL || 'open').toLowerCase();
export const ARRIVAL_RATE = Number(__ENV.RATE || VUS * 10);
export const PRE_ALLOCATED_VUS = Number(__ENV.PRE_ALLOCATED_VUS || Math.max(VUS, 20));
export const MAX_VUS = Number(__ENV.MAX_VUS || Math.max(PRE_ALLOCATED_VUS * 4, 200));
const measuredRequests = new Counter('measured_requests');
const technicalErrors = new Rate('measured_technical_error');
const businessErrors = new Rate('measured_business_error');
const unexpected = new Counter('measured_unexpected');
const readLatency = new Trend('measured_read_latency', true);
const bookingLatency = new Trend('measured_booking_latency', true);

export function parse(response) {
    try { const value = response.json(); return value; } catch (_) { return null; }
}
export function data(response) { const value = parse(response); return value && (value.data === undefined ? value : value.data); }
export function request(method, path, payload, token, expected = [200], kind = 'read', phaseOverride) {
    const phase = phaseOverride || (exec.scenario.name === 'measure' ? 'measure' : 'warmup');
    const route = path.split('?')[0].replace(/[0-9a-f]{8}-[0-9a-f-]{27,}/g, ':id');
    const response = http.request(method, BASE + path, payload == null ? null : JSON.stringify(payload), {
        headers: Object.assign({ 'Content-Type': 'application/json' }, token ? { Authorization: 'Bearer ' + token } : {}),
        tags: { name: method + ' ' + route, phase: phase },
        responseCallback: http.expectedStatuses(...expected)
    });
    check(response, { 'HTTP status matches contract': r => expected.includes(r.status) }, { phase: phase });
    if (phase === 'measure') {
        measuredRequests.add(1);
        technicalErrors.add(response.status === 0 || response.status >= 500);
        businessErrors.add(response.status >= 400 && response.status < 500);
        unexpected.add(expected.includes(response.status) ? 0 : 1);
        if (kind === 'read') readLatency.add(response.timings.duration);
        if (kind === 'booking') bookingLatency.add(response.timings.duration);
    }
    return response;
}
export function constantOptions(includeBooking = false) {
    if (!Number.isInteger(VUS) || VUS < 1 || WARMUP < 0 || DURATION <= 0) fail('Invalid VUS or duration');
    const scenarios = {};
    if (WARMUP > 0) scenarios.warmup = { executor: 'constant-vus', vus: VUS, duration: WARMUP + 's', exec: 'traffic', gracefulStop: '0s' };
    scenarios.measure = { executor: 'constant-vus', vus: VUS, startTime: WARMUP + 's', duration: DURATION + 's', exec: 'traffic', gracefulStop: '5s' };
    const thresholds = {
        measured_technical_error: ['rate<0.01'],
        measured_business_error: ['rate<0.01'],
        measured_unexpected: ['count==0'],
        measured_read_latency: ['p(95)<' + (__ENV.READ_P95_MS || 500)],
        'checks{phase:measure}': ['rate==1']
    };
    if (includeBooking) thresholds.measured_booking_latency = ['p(95)<' + (__ENV.BOOKING_P95_MS || 1000)];
    return { scenarios: scenarios, thresholds: thresholds, summaryTrendStats: ['avg','med','p(95)','p(99)','max'] };
}
export function openArrivalOptions(includeBooking = false, overrides = {}) {
    const rate = Number(overrides.rate || ARRIVAL_RATE);
    const scenarios = {};
    if (WARMUP > 0) {
        scenarios.warmup = {
            executor: 'constant-arrival-rate', rate: Math.max(1, Math.floor(rate / 2)),
            timeUnit: '1s', duration: WARMUP + 's', preAllocatedVUs: PRE_ALLOCATED_VUS, maxVUs: MAX_VUS, exec: 'traffic', gracefulStop: '0s'
        };
    }
    scenarios.measure = {
        executor: 'constant-arrival-rate', rate: rate, timeUnit: '1s',
        startTime: WARMUP + 's', duration: DURATION + 's',
        preAllocatedVUs: PRE_ALLOCATED_VUS, maxVUs: MAX_VUS, exec: 'traffic', gracefulStop: '5s'
    };
    const thresholds = {
        measured_technical_error: ['rate<0.01'],
        measured_business_error: ['rate<0.01'],
        measured_unexpected: ['count==0'],
        measured_read_latency: ['p(95)<' + (__ENV.READ_P95_MS || 500)],
        'checks{phase:measure}': ['rate==1']
    };
    if (includeBooking) thresholds.measured_booking_latency = ['p(95)<' + (__ENV.BOOKING_P95_MS || 1000)];
    return { scenarios, thresholds, summaryTrendStats: ['avg', 'med', 'p(95)', 'p(99)', 'max'] };
}
export function selectOptions(includeBooking = false) {
    return LOAD_MODEL === 'closed' ? constantOptions(includeBooking) : openArrivalOptions(includeBooking);
}
export function fixture(required = false) {
    if (!__ENV.FIXTURES) {
        if (required) fail('Set FIXTURES to the absolute path of generated fixtures.local.json');
        return null;
    }
    return JSON.parse(open(__ENV.FIXTURES));
}
export function adminToken() {
    if (__ENV.ADMIN_TOKEN) return __ENV.ADMIN_TOKEN;
    if (!__ENV.ADMIN_USERNAME || !__ENV.ADMIN_PASSWORD) fail('Set ADMIN_TOKEN or ADMIN_USERNAME and ADMIN_PASSWORD');
    const response = request('POST', '/api/v1/auth/login', { username: __ENV.ADMIN_USERNAME, password: __ENV.ADMIN_PASSWORD }, null, [200], 'setup', 'setup');
    const result = data(response);
    if (response.status !== 200 || !result || !result.accessToken) fail('Admin login failed');
    return result.accessToken;
}
export function cleanupUsers(users) {
    for (const user of users) {
        const response = request('GET', '/api/v1/bookings', null, user.token, [200], 'cleanup', 'cleanup');
        const result = parse(response);
        const raw = result && result.data && Array.isArray(result.data.items) ? result.data.items
            : Array.isArray(result) ? result : result && (result.data || result.content);
        if (response.status !== 200 || !Array.isArray(raw)) fail('Cannot list bookings for cleanup');
        for (const booking of raw) {
            if (booking.status === 'CANCELLED') continue;
            const id = booking.bookingId || booking.id;
            if (!id) fail('Booking list did not return bookingId');
            const cancelled = request('DELETE', '/api/v1/bookings/' + id, null,
                user.token, [200, 204, 422], 'cleanup', 'cleanup');
            if (cancelled.status === 422) {
                const error = parse(cancelled)?.error;
                if (error?.code === 'BOOKING_CANNOT_BE_CANCELLED'
                        && /already been cancelled/i.test(error.message || '')) continue;
            }
            if (![200, 204].includes(cancelled.status)) fail('Fixture booking cleanup failed');
        }
    }
}
export function summary(name, result) {
    const metric = key => result.metrics[key] ? result.metrics[key].values : {};
    const sustained = name === 'movie-read' || name === 'booking' || name === 'mixed-workload';
    const metadata = { script: name, measuredAt: new Date().toISOString(), baseUrl: BASE,
        gitCommit: __ENV.GIT_COMMIT || 'not recorded', vus: name === 'smoke' ? 1 : VUS, warmupSeconds: sustained ? WARMUP : 0,
        durationSeconds: sustained ? DURATION : null, measuredThroughput: sustained ? (metric('measured_requests').count || 0) / DURATION : null,
        droppedIterations: metric('dropped_iterations').count || 0,
        model: sustained ? (LOAD_MODEL === 'closed' ? 'closed loop; think time 100ms' : 'open model; constant-arrival-rate ' + ARRIVAL_RATE + ' req/s')
            : 'functional or multi-round contention check',
        resources: 'collect separately; not included in k6 metrics' };
    const files = { stdout: name + ': measured requests=' + (metric('measured_requests').count || 0) +
        ', GET p95=' + (metric('measured_read_latency')['p(95)'] || 0).toFixed(2) + 'ms' +
        ', booking p95=' + (metric('measured_booking_latency')['p(95)'] || 0).toFixed(2) + 'ms' +
        ', business errors=' + ((metric('measured_business_error').rate || 0) * 100).toFixed(2) + '%\n' };
    files[__ENV.SUMMARY_PATH || 'load-test/results/' + name + '-' + Date.now() + '.json'] = JSON.stringify({ metadata: metadata, summary: result }, null, 2);
    return files;
}
