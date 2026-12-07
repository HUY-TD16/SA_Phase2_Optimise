#!/usr/bin/env python3
"""Run T3.1 runtime A/B on the same Kaggle host as the standard notebook."""

import argparse
import csv
import importlib.util
import json
import os
import pathlib
import statistics
import subprocess
import time
import urllib.request


PROFILES = (
    ("runtime-baseline", False, 10, False, 1),
    ("virtual-threads", True, 10, False, 1),
    ("hikari-30", True, 30, False, 1),
    ("gzip", True, 30, True, 1),
    ("two-nodes", True, 30, True, 2),
)
VUS = (10, 25, 50, 100, 150)
REPEATS = 3

K6_SOURCE = r'''
import http from 'k6/http';
import exec from 'k6/execution';
import { Counter, Rate, Trend } from 'k6/metrics';
const data = JSON.parse(open(__ENV.FIXTURES));
const vus = Number(__ENV.T31_VUS);
const warmup = Number(__ENV.T31_WARMUP);
const duration = Number(__ENV.T31_DURATION);
const base = __ENV.BASE_URL;
const requests = new Counter('t31_requests');
const errors = new Rate('t31_errors');
const latency = new Trend('t31_latency', true);
export const options = {
  scenarios: {
    ...(warmup ? { warmup: { executor: 'constant-vus', vus, duration: `${warmup}s`, gracefulStop: '1s', exec: 'traffic' } } : {}),
    measure: { executor: 'constant-vus', vus, duration: `${duration}s`, startTime: warmup ? `${warmup + 2}s` : '0s', gracefulStop: '2s', exec: 'traffic' },
  },
  thresholds: { t31_errors: ['rate<0.05'] },
  summaryTrendStats: ['avg', 'med', 'p(95)', 'p(99)', 'max'],
};
export function traffic() {
  const n = exec.scenario.iterationInTest;
  const slot = n % 4;
  const route = slot === 0 ? `/api/v1/movies?page=${n % 15 + 1}&pageSize=20`
    : slot === 1 ? `/api/v1/movies/${data.movieIds[n % data.movieIds.length]}`
    : slot === 2 ? `/api/v1/showtimes?movieId=${data.dailyMovieIds[n % data.dailyMovieIds.length]}&date=${data.showtimeDate}`
    : `/api/v1/showtimes/${data.seatMapShowtimeId}/seats`;
  const response = http.get(base + route, { headers: { 'Accept-Encoding': 'gzip, deflate' }, timeout: '5s' });
  if (exec.scenario.name === 'measure') {
    requests.add(1);
    errors.add(response.status !== 200);
    latency.add(response.timings.duration);
  }
}
export function handleSummary(result) {
  const m = result.metrics;
  const count = m.t31_requests?.values?.count || 0;
  return { [__ENV.SUMMARY_PATH]: JSON.stringify({
    requests: count, rps: count / duration,
    p95Ms: m.t31_latency?.values?.['p(95)'] ?? null,
    p99Ms: m.t31_latency?.values?.['p(99)'] ?? null,
    errorRate: m.t31_errors?.values?.rate ?? null,
  }, null, 2) };
}
'''


def median3(values):
    numbers = [float(v) for v in values if isinstance(v, (float, int)) and not isinstance(v, bool)]
    return round(statistics.median(numbers), 3) if len(numbers) == REPEATS else None


def load_benchmark_helpers(path):
    spec = importlib.util.spec_from_file_location("benchmark_v2", path)
    module = importlib.util.module_from_spec(spec)
    spec.loader.exec_module(module)
    return module


def wait_ready(port, log_path):
    url = f"http://127.0.0.1:{port}/actuator/health/readiness"
    for _ in range(120):
        try:
            with urllib.request.urlopen(url, timeout=2) as response:
                if response.status == 200:
                    return
        except Exception:
            time.sleep(1)
    raise RuntimeError(f"API port {port} did not start: {log_path.read_text(encoding='utf-8')[-4000:]}")


def stop_process(process):
    if process.poll() is None:
        process.terminate()
        try:
            process.wait(timeout=15)
        except subprocess.TimeoutExpired:
            process.kill()
            process.wait()


def build_nginx_config(output):
    return (
        f"pid {output / 't31-nginx.pid'}; worker_processes 1; events {{ worker_connections 2048; }} "
        "http { upstream cinema { keepalive 64; server 127.0.0.1:8081; server 127.0.0.1:8082; } "
        "server { listen 127.0.0.1:8080; location / { proxy_pass http://cinema; "
        "proxy_http_version 1.1; proxy_set_header Connection \"\"; } } }\n"
    )


def warm_routes(fixtures_path, port=8080):
    data = json.loads(pathlib.Path(fixtures_path).read_text(encoding="utf-8"))
    routes = [
        "/api/v1/movies?page=1&pageSize=20",
        f"/api/v1/movies/{data['movieIds'][0]}",
        f"/api/v1/showtimes?movieId={data['dailyMovieIds'][0]}&date={data['showtimeDate']}",
        f"/api/v1/showtimes/{data['seatMapShowtimeId']}/seats",
    ]
    for route in routes:
        try:
            with urllib.request.urlopen(f"http://127.0.0.1:{port}{route}", timeout=5) as res:
                res.read()
        except Exception:
            pass


def start_profile(name, virtual, pool, gzip, nodes, jar, output, fixtures=None):
    processes = []
    logs = []
    ports = [8080] if nodes == 1 else [8081, 8082]
    try:
        for port in ports:
            env = {**os.environ, "SERVER_ADDRESS": "127.0.0.1", "SERVER_PORT": str(port),
                   "VIRTUAL_THREADS_ENABLED": str(virtual).lower(),
                   "DB_POOL_MAX_SIZE": str(pool // nodes),
                   "DB_POOL_MIN_IDLE": str(min(5, pool // nodes)),
                   "DB_POOL_CONNECTION_TIMEOUT_MS": "3000",
                   "SERVER_COMPRESSION_ENABLED": str(gzip).lower(),
                   "AUTH_RATE_LIMIT_ENABLED": "true", "JWT_REVOCATION_ENABLED": "true"}
            heap = 768 if nodes == 1 else 384
            initial_heap = 256 if nodes == 1 else 128
            log_path = output / f"api-{name}-{port}.log"
            stream = log_path.open("w", encoding="utf-8")
            logs.append(stream)
            cmd = ["java", f"-Xms{initial_heap}m", f"-Xmx{heap}m", "-XX:+UseContainerSupport",
                   "-XX:+UseG1GC", "-XX:+ExitOnOutOfMemoryError", "-jar", str(jar)]
            process = subprocess.Popen(cmd, env=env, stdout=stream, stderr=subprocess.STDOUT)
            processes.append(process)
            wait_ready(port, log_path)
        if nodes == 2:
            config = output / "t31-nginx.conf"
            config.write_text(build_nginx_config(output), encoding="utf-8")
            stream = (output / "nginx.log").open("a", encoding="utf-8")
            logs.append(stream)
            processes.append(subprocess.Popen(["nginx", "-c", str(config), "-g", "daemon off;"],
                                              stdout=stream, stderr=subprocess.STDOUT))
            wait_ready(8080, output / "nginx.log")
        if fixtures:
            warm_routes(fixtures, 8080)
        return processes, logs, ports
    except Exception:
        for process in reversed(processes):
            stop_process(process)
        for stream in logs:
            stream.close()
        raise


def collect_prom(helpers, ports):
    samples = [helpers.snap_prom(f"http://127.0.0.1:{port}") for port in ports]
    return {key: sum(sample[key] for sample in samples) for key in samples[0]} if all(samples) else None


def run_once(helpers, script, fixtures, output, name, vus, repeat, duration, warmup, processes, ports, database_pid):
    result_path = output / f"{name}-vu{vus}-run{repeat}.json"
    log_path = output / f"{name}-vu{vus}-run{repeat}.log"
    env = {**os.environ, "BASE_URL": "http://127.0.0.1:8080", "FIXTURES": str(fixtures),
           "T31_VUS": str(vus), "T31_DURATION": str(duration), "T31_WARMUP": str(warmup),
           "SUMMARY_PATH": str(result_path)}
    cpu_count = os.cpu_count() or 4
    ticks_per_second = os.sysconf("SC_CLK_TCK")
    api_pids = [process.pid for process in processes[:len(ports)]]
    db_before, prom_before = helpers.snap_pg(), collect_prom(helpers, ports)
    samples = []
    lock_waits = []
    with log_path.open("w", encoding="utf-8") as log:
        k6 = subprocess.Popen(["k6", "run", "--include-system-env-vars", str(script)], env=env,
                              stdout=log, stderr=subprocess.STDOUT)
        previous = None
        while k6.poll() is None:
            now = time.monotonic()
            api_tree = helpers.proc_tree(api_pids)
            db_tree = helpers.proc_tree([database_pid])
            ticks = sum(value[1] for value in api_tree.values())
            rss = sum(value[2] for value in api_tree.values()) / 1024
            db_ticks = sum(value[1] for value in db_tree.values())
            if previous:
                elapsed = max(now - previous[0], 0.001)
                samples.append({"apiCpuPct": max(0, ticks - previous[1]) / ticks_per_second / elapsed / cpu_count * 100,
                                "apiRssMiB": rss,
                                "dbCpuPct": max(0, db_ticks - previous[2]) / ticks_per_second / elapsed / cpu_count * 100})
            previous = (now, ticks, db_ticks)
            code, value = helpers.psql("SELECT count(*) FROM pg_stat_activity WHERE datname=current_database() AND wait_event_type='Lock';")
            if code == 0 and value.strip().isdigit():
                lock_waits.append(int(value.strip()))
            time.sleep(1)
        exit_code = k6.wait()
    if not result_path.exists():
        raise RuntimeError(f"k6 did not write {result_path}; see {log_path}")
    db_after, prom_after = helpers.snap_pg(), collect_prom(helpers, ports)
    result = json.loads(result_path.read_text(encoding="utf-8"))
    result.update({
        "profile": name, "vus": vus, "repeat": repeat, "k6ExitCode": exit_code,
        "apiCpuPct": round(statistics.mean(s["apiCpuPct"] for s in samples), 3) if samples else None,
        "apiRssPeakMiB": round(max(s["apiRssMiB"] for s in samples), 3) if samples else None,
        "dbCpuPct": round(statistics.mean(s["dbCpuPct"] for s in samples), 3) if samples else None,
        "lockWaitPeak": max(lock_waits) if lock_waits else None,
        "deadlocks": db_after["deadlocks"] - db_before["deadlocks"] if db_before and db_after else None,
        "gcPauseMs": round((prom_after["gcSum"] - prom_before["gcSum"]) * 1000, 3) if prom_before and prom_after else None,
        "hikariTimeouts": round(prom_after["hikariTimeout"] - prom_before["hikariTimeout"], 3) if prom_before and prom_after else None,
    })
    result_path.write_text(json.dumps(result, indent=2) + "\n", encoding="utf-8")
    return result


def write_summary(output, results, commit, duration, warmup):
    fields = ("profile", "vus", "validRuns", "rps", "p95Ms", "p99Ms", "errorPct", "apiCpuPct",
              "apiRssPeakMiB", "dbCpuPct", "gcPauseMs", "hikariTimeouts", "lockWaitPeak", "deadlocks")
    rows = []
    for name, *_ in PROFILES:
        for vus in VUS:
            runs = [run for run in results if run["profile"] == name and run["vus"] == vus]
            if len(runs) != REPEATS:
                continue
            row = {"profile": name, "vus": vus, "validRuns": sum(run["k6ExitCode"] == 0 for run in runs)}
            for field in fields[3:]:
                source = "errorRate" if field == "errorPct" else field
                value = median3([run.get(source) for run in runs])
                row[field] = round(value * 100, 3) if field == "errorPct" and value is not None else value
            rows.append(row)
    with (output / "ab-summary.csv").open("w", newline="", encoding="utf-8-sig") as stream:
        writer = csv.DictWriter(stream, fieldnames=fields)
        writer.writeheader()
        writer.writerows(rows)
    lines = ["# T3.1 — A/B trên Kaggle CPU", "",
             f"Commit backend: `{commit}`. Mỗi mức tải: {REPEATS} lượt × {duration}s đo, {warmup}s warmup. Cùng một dataset, cùng Kaggle host; hai node chia tổng pool 30 và tổng heap 768 MiB.", "",
             "| Profile | VUs | Lượt đạt | RPS | p95 ms | p99 ms | Lỗi % | CPU API % | RSS API MiB | CPU DB % | GC ms | Hikari timeout | Lock wait đỉnh | Deadlock |",
             "| --- | ---: | ---: | ---: | ---: | ---: | ---: | ---: | ---: | ---: | ---: | ---: | ---: | ---: |"]
    for row in rows:
        lines.append("| " + " | ".join(str(row[field]) if row[field] is not None else "—" for field in fields) + " |")
    lines += ["", "Cặp đối chứng: runtime-baseline → virtual-threads → hikari-30 → gzip → two-nodes. So sánh cùng mức VU. Lượt `validRuns < 3` chưa đủ nghiệm thu.", ""]
    (output / "ab-report.md").write_text("\n".join(lines), encoding="utf-8")


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("--jar", type=pathlib.Path, required=True)
    parser.add_argument("--fixtures", type=pathlib.Path, required=True)
    parser.add_argument("--database-pid", type=int, required=True)
    parser.add_argument("--output", type=pathlib.Path, required=True)
    parser.add_argument("--duration", type=int, default=15)
    parser.add_argument("--warmup", type=int, default=5)
    args = parser.parse_args()
    if not args.jar.is_file() or not args.fixtures.is_file() or args.duration < 1 or args.warmup < 0:
        parser.error("JAR, fixtures, duration or warmup is invalid")
    args.output.mkdir(parents=True, exist_ok=True)
    script = args.output / "t31-read-vus.js"
    script.write_text(K6_SOURCE, encoding="utf-8")
    helpers = load_benchmark_helpers(pathlib.Path(__file__).with_name("run-phase2-benchmark.py"))
    commit = subprocess.check_output(["git", "rev-parse", "HEAD"], text=True).strip()
    (args.output / "environment.json").write_text(json.dumps({"commit": commit, "profiles": PROFILES,
        "vus": VUS, "repeats": REPEATS, "durationSeconds": args.duration, "warmupSeconds": args.warmup,
        "logicalCpuCount": os.cpu_count()}, indent=2) + "\n", encoding="utf-8")
    results = []
    for profile in PROFILES:
        name, virtual, pool, gzip, nodes = profile
        subprocess.run(["redis-cli", "FLUSHALL"], check=True)
        processes, logs, ports = start_profile(name, virtual, pool, gzip, nodes, args.jar, args.output, args.fixtures)
        try:
            for vus in VUS:
                for repeat in range(1, REPEATS + 1):
                    result = run_once(helpers, script, args.fixtures, args.output, name, vus, repeat,
                                      args.duration, args.warmup, processes, ports, args.database_pid)
                    results.append(result)
                    write_summary(args.output, results, commit, args.duration, args.warmup)
                    print(f"[{name} {vus} VUs #{repeat}] exit={result['k6ExitCode']} rps={result['rps']:.1f}", flush=True)
        finally:
            for process in reversed(processes):
                stop_process(process)
            for stream in logs:
                stream.close()
    print(f"T3.1 A/B saved to {args.output}")


if __name__ == "__main__":
    main()
