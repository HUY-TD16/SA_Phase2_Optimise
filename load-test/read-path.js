import exec from 'k6/execution';
import { check, fail, sleep } from 'k6';
import { Counter, Rate, Trend } from 'k6/metrics';
import {
    BASE,
    DURATION,
    LOAD_MODEL,
    WARMUP,
    adminToken,
    data,
    fixture,
    parse,
    request,
} from './lib/common.js';

const saved = fixture(false);

const TARGET_VUS = Number(__ENV.VUS || 100);
const PRE_ALLOCATED = Number(__ENV.PRE_ALLOCATED_VUS || Math.max(TARGET_VUS, 50));
const MAX_ALLOCATED = Number(__ENV.MAX_VUS || Math.max(PRE_ALLOCATED * 2, 200));
const READ_RATE = Number(__ENV.RATE || Math.max(TARGET_VUS * 20, 200));
const STAGES_RAW = (__ENV.READ_STAGES || '').trim();
const STAGE_DURATION_SECONDS = Number(__ENV.STAGE_DURATION_SECONDS || 0);
const THINK_TIME_MS = Number(__ENV.THINK_TIME_MS || 0);
const INCLUDE_ADMIN_AUDITORIUMS = (__ENV.INCLUDE_ADMIN_AUDITORIUMS || 'false').toLowerCase() === 'true';
const VERIFY_EVICTION = (__ENV.VERIFY_EVICTION || 'false').toLowerCase() === 'true';
const REQUIRE_SHOWTIME = (__ENV.REQUIRE_SHOWTIME || 'false').toLowerCase() === 'true';

const moviesListLatency = new Trend('read_movies_list_ms', true);
const movieDetailLatency = new Trend('read_movie_detail_ms', true);
const showtimesLatency = new Trend('read_showtimes_ms', true);
const seatMapLatency = new Trend('read_seat_map_ms', true);
const showtimeDetailLatency = new Trend('read_showtime_detail_ms', true);
const auditoriumsLatency = new Trend('read_auditoriums_ms', true);
const clusterNodeHeaderSeen = new Counter('cluster_node_header_seen');
const cacheEvictionVerified = new Rate('cache_invalidation_verified');

const FILTERS = ['', '&status=NOW_SHOWING', '&status=COMING_SOON', '&status=NOW_SHOWING'];

function parseStages() {
    if (!STAGES_RAW) return null;
    const rates = STAGES_RAW.split(',')
        .map((s) => Number(s.trim()))
        .filter((n) => Number.isFinite(n) && n > 0);
    if (!rates.length) fail('READ_STAGES must contain positive comma-separated rates');
    const stepSeconds = STAGE_DURATION_SECONDS > 0
        ? STAGE_DURATION_SECONDS
        : Math.max(10, Math.floor(DURATION / rates.length));
    return {
        startRate: Math.max(10, Math.floor(rates[0] / 2)),
        stages: rates.map((target) => ({ target, duration: stepSeconds + 's' })),
        totalDurationSec: rates.length * stepSeconds,
        rates,
    };
}

const stagePlan = parseStages();

function buildOptions() {
    if (!Number.isInteger(TARGET_VUS) || TARGET_VUS < 1 || WARMUP < 0 || DURATION <= 0) {
        fail('Invalid VUS, WARMUP_SECONDS, or DURATION_SECONDS');
    }
    if (!Number.isFinite(READ_RATE) || READ_RATE < 1) {
        fail('Invalid RATE');
    }

    const scenarios = {};
    if (LOAD_MODEL === 'closed') {
        if (WARMUP > 0) {
            scenarios.warmup = {
                executor: 'constant-vus',
                vus: TARGET_VUS,
                duration: WARMUP + 's',
                exec: 'traffic',
                gracefulStop: '0s',
            };
        }
        scenarios.measure = {
            executor: 'constant-vus',
            vus: TARGET_VUS,
            startTime: WARMUP + 's',
            duration: DURATION + 's',
            exec: 'traffic',
            gracefulStop: '5s',
        };
    } else if (stagePlan) {
        if (WARMUP > 0) {
            scenarios.warmup = {
                executor: 'constant-arrival-rate',
                rate: Math.max(1, Math.floor(stagePlan.rates[0] / 2)),
                timeUnit: '1s',
                duration: WARMUP + 's',
                preAllocatedVUs: PRE_ALLOCATED,
                maxVUs: MAX_ALLOCATED,
                exec: 'traffic',
                gracefulStop: '0s',
            };
        }
        scenarios.measure = {
            executor: 'ramping-arrival-rate',
            startRate: stagePlan.startRate,
            timeUnit: '1s',
            startTime: WARMUP + 's',
            preAllocatedVUs: PRE_ALLOCATED,
            maxVUs: MAX_ALLOCATED,
            stages: stagePlan.stages,
            exec: 'traffic',
            gracefulStop: '5s',
        };
    } else {
        if (WARMUP > 0) {
            scenarios.warmup = {
                executor: 'constant-arrival-rate',
                rate: Math.max(1, Math.floor(READ_RATE / 2)),
                timeUnit: '1s',
                duration: WARMUP + 's',
                preAllocatedVUs: PRE_ALLOCATED,
                maxVUs: MAX_ALLOCATED,
                exec: 'traffic',
                gracefulStop: '0s',
            };
        }
        scenarios.measure = {
            executor: 'constant-arrival-rate',
            rate: READ_RATE,
            timeUnit: '1s',
            startTime: WARMUP + 's',
            duration: DURATION + 's',
            preAllocatedVUs: PRE_ALLOCATED,
            maxVUs: MAX_ALLOCATED,
            exec: 'traffic',
            gracefulStop: '5s',
        };
    }

    return {
        scenarios,
        thresholds: {
            measured_technical_error: ['rate==0'],
            measured_unexpected: ['count==0'],
            'checks{phase:measure}': ['rate==1'],
            measured_read_latency: ['p(95)<' + (__ENV.READ_P95_MS || 50)],
        },
        summaryTrendStats: ['avg', 'med', 'p(95)', 'p(99)', 'max'],
    };
}

export const options = buildOptions();

export function setup() {
    let movieIds = Array.isArray(saved?.movieIds) ? saved.movieIds.slice(0, 200) : [];
    if (!movieIds.length) {
        const res = request('GET', '/api/v1/movies?page=1&pageSize=100', null, null, [200], 'setup', 'setup');
        const list = data(res);
        if (!Array.isArray(list) || !list.length) fail('Seed at least one undeleted movie before running read-path.js');
        movieIds = list.map((movie) => movie.id);
    }

    const hotMovieIds = movieIds.slice(0, Math.min(50, movieIds.length));
    const coldMovieIds = Array.isArray(saved?.coldMovieIds) && saved.coldMovieIds.length
        ? saved.coldMovieIds
        : (movieIds.length > 50 ? movieIds.slice(50) : hotMovieIds);
    const dailyMovieIds = Array.isArray(saved?.dailyMovieIds) && saved.dailyMovieIds.length
        ? saved.dailyMovieIds
        : movieIds.slice(0, Math.min(10, movieIds.length));
    const showtimeDate = saved?.showtimeDate || __ENV.SHOWTIME_DATE || new Date().toISOString().slice(0, 10);

    const showtimeIds = [];
    for (const candidate of [saved?.seatMapShowtimeId, saved?.showtimeId, ...(Array.isArray(saved?.showtimeIds) ? saved.showtimeIds : [])]) {
        if (candidate && !showtimeIds.includes(candidate)) {
            showtimeIds.push(candidate);
        }
    }
    if (!showtimeIds.length) {
        for (let i = 0; i < Math.min(5, dailyMovieIds.length); i++) {
            const res = request(
                'GET',
                '/api/v1/showtimes?movieId=' + dailyMovieIds[i] + '&date=' + encodeURIComponent(showtimeDate),
                null,
                null,
                [200],
                'setup',
                'setup'
            );
            const showtimes = data(res);
            if (Array.isArray(showtimes)) {
                for (const s of showtimes) {
                    if (s && s.id && !showtimeIds.includes(s.id)) showtimeIds.push(s.id);
                }
            }
            if (showtimeIds.length >= 10) break;
        }
    }
    if (REQUIRE_SHOWTIME && !showtimeIds.length) {
        fail('No scheduled showtime discovered for showtimeDate=' + showtimeDate);
    }

    const adminJwt = (INCLUDE_ADMIN_AUDITORIUMS || VERIFY_EVICTION) ? adminToken() : null;
    return {
        hotMovieIds,
        coldMovieIds,
        dailyMovieIds,
        showtimeDate,
        showtimeIds,
        adminJwt,
    };
}

function recordMeasureSample(response, trend) {
    if (exec.scenario.name !== 'measure') return;
    trend.add(response.timings.duration);
    const headers = response.headers || {};
    if (headers['X-Cinema-Node'] || headers['x-cinema-node']) {
        clusterNodeHeaderSeen.add(1);
    }
}

export function traffic(context) {
    const iter = exec.scenario.iterationInTest;
    const slot = iter % 20;
    const phase = exec.scenario.name;

    if (slot < 7) {
        const page = (iter % 5) + 1;
        const filter = FILTERS[iter % FILTERS.length];
        const res = request('GET', `/api/v1/movies?page=${page}&pageSize=20${filter}`, null, null, [200], 'read');
        recordMeasureSample(res, moviesListLatency);
        check(res, {
            'movies page contract ok': (r) => {
                const body = parse(r);
                return !!body && Array.isArray(body.data) && !!body.meta;
            },
        }, { phase });
    } else if (slot < 12) {
        const pool = slot === 11 ? context.coldMovieIds : context.hotMovieIds;
        const movieId = pool[iter % pool.length];
        const res = request('GET', `/api/v1/movies/${movieId}`, null, null, [200], 'read');
        recordMeasureSample(res, movieDetailLatency);
        check(res, {
            'movie detail contract ok': (r) => {
                const item = data(r);
                return !!item && item.id === movieId;
            },
        }, { phase });
    } else if (slot < 16) {
        const movieId = context.dailyMovieIds[iter % context.dailyMovieIds.length];
        const path = `/api/v1/showtimes?movieId=${movieId}&date=${encodeURIComponent(context.showtimeDate)}`;
        const res = request('GET', path, null, null, [200], 'read');
        recordMeasureSample(res, showtimesLatency);
        check(res, {
            'scheduled showtimes contract ok': (r) => {
                const list = data(r);
                return Array.isArray(list) && list.every((s) => s && s.status === 'SCHEDULED');
            },
        }, { phase });
    } else if (slot < 19 && context.showtimeIds.length) {
        const showtimeId = context.showtimeIds[iter % context.showtimeIds.length];
        const res = request('GET', `/api/v1/showtimes/${showtimeId}/seats`, null, null, [200], 'read');
        recordMeasureSample(res, seatMapLatency);
        check(res, {
            'showtime seats contract ok': (r) => {
                const list = data(r);
                return Array.isArray(list) && list.every((s) => s && !!s.id && !!s.status);
            },
        }, { phase });
    } else if (slot === 19 && INCLUDE_ADMIN_AUDITORIUMS && context.adminJwt) {
        const res = request('GET', '/api/v1/admin/auditoriums?page=0&size=20', null, context.adminJwt, [200], 'read');
        recordMeasureSample(res, auditoriumsLatency);
        check(res, {
            'admin auditoriums pagination ok': (r) => {
                const body = parse(r);
                return !!body && Array.isArray(body.data) && !!body.pagination;
            },
        }, { phase });
    } else if (context.showtimeIds.length) {
        const showtimeId = context.showtimeIds[iter % context.showtimeIds.length];
        const res = request('GET', `/api/v1/showtimes/${showtimeId}`, null, null, [200], 'read');
        recordMeasureSample(res, showtimeDetailLatency);
        check(res, {
            'showtime detail contract ok': (r) => {
                const item = data(r);
                return !!item && item.id === showtimeId;
            },
        }, { phase });
    } else {
        const movieId = context.hotMovieIds[iter % context.hotMovieIds.length];
        const res = request('GET', `/api/v1/movies/${movieId}`, null, null, [200], 'read');
        recordMeasureSample(res, movieDetailLatency);
        check(res, {
            'movie fallback detail ok': (r) => {
                const item = data(r);
                return !!item && item.id === movieId;
            },
        }, { phase });
    }

    if (LOAD_MODEL === 'closed' && THINK_TIME_MS > 0) {
        sleep(THINK_TIME_MS / 1000);
    }
}

export function teardown(context) {
    if (!VERIFY_EVICTION || !context?.adminJwt || !context?.hotMovieIds?.length) return;
    const movieId = context.hotMovieIds[0];
    const current = data(request('GET', `/api/v1/movies/${movieId}`, null, null, [200], 'teardown', 'teardown'));
    const nextTitle = `EvictCheck-${Date.now()}`;
    const patched = request('PATCH', `/api/v1/admin/movies/${movieId}`, { title: nextTitle }, context.adminJwt, [200], 'teardown', 'teardown');
    if (patched.status === 200) {
        const after = data(request('GET', `/api/v1/movies/${movieId}`, null, null, [200], 'teardown', 'teardown'));
        cacheEvictionVerified.add(after?.title === nextTitle);
        if (current?.title) {
            request('PATCH', `/api/v1/admin/movies/${movieId}`, { title: current.title }, context.adminJwt, [200], 'teardown', 'teardown');
        }
    }
}

export function handleSummary(result) {
    const metric = (key) => (result.metrics[key] ? result.metrics[key].values : {});
    const measureDurationSec = stagePlan ? stagePlan.totalDurationSec : DURATION;
    const count = metric('measured_requests').count || 0;
    const throughput = measureDurationSec > 0 ? count / measureDurationSec : 0;
    const readVals = metric('measured_read_latency');

    const metadata = {
        script: 'read-path',
        measuredAt: new Date().toISOString(),
        baseUrl: BASE,
        gitCommit: __ENV.GIT_COMMIT || 'not recorded',
        vus: TARGET_VUS,
        preAllocatedVUs: PRE_ALLOCATED,
        maxVUs: MAX_ALLOCATED,
        warmupSeconds: WARMUP,
        durationSeconds: measureDurationSec,
        measuredRequests: count,
        measuredThroughput: throughput,
        droppedIterations: metric('dropped_iterations').count || 0,
        clusterNodeHeadersSeen: metric('cluster_node_header_seen').count || 0,
        endpointLatencyP95Ms: {
            moviesList: metric('read_movies_list_ms')['p(95)'] || 0,
            movieDetail: metric('read_movie_detail_ms')['p(95)'] || 0,
            showtimes: metric('read_showtimes_ms')['p(95)'] || 0,
            seatMap: metric('read_seat_map_ms')['p(95)'] || 0,
            showtimeDetail: metric('read_showtime_detail_ms')['p(95)'] || 0,
            adminAuditoriums: metric('read_auditoriums_ms')['p(95)'] || 0,
        },
        model: LOAD_MODEL === 'closed'
            ? `closed loop; VUs=${TARGET_VUS}; thinkTimeMs=${THINK_TIME_MS}`
            : (stagePlan
                ? `open model; ramping-arrival-rate=${stagePlan.rates.join('->')} req/s`
                : `open model; constant-arrival-rate=${READ_RATE} req/s`),
        resources: 'collect separately; not included in k6 metrics',
    };

    const stdout = [
        `read-path: reqs=${count}, rps=${throughput.toFixed(1)}/s`,
        `p50=${(readVals.med || 0).toFixed(2)}ms, p95=${(readVals['p(95)'] || 0).toFixed(2)}ms, p99=${(readVals['p(99)'] || 0).toFixed(2)}ms`,
        `techErr=${((metric('measured_technical_error').rate || 0) * 100).toFixed(3)}%, unexpected=${metric('measured_unexpected').count || 0}, dropped=${metadata.droppedIterations}`,
    ].join(', ') + '\n';

    const outPath = __ENV.SUMMARY_PATH || `load-test/results/read-path-${Date.now()}.json`;
    return {
        stdout,
        [outPath]: JSON.stringify({ metadata, summary: result }, null, 2),
    };
}
