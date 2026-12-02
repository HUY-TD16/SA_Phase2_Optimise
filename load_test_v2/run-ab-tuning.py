#!/usr/bin/env python3
"""Runs A/B runtime tuning and 1-node vs 2-node cluster benchmarks using Docker Compose."""
import argparse
import json
import os
import pathlib
import subprocess
import time
import urllib.request

ROOT = pathlib.Path(__file__).resolve().parent.parent

PROFILES = {
    "baseline": {"VIRTUAL_THREADS_ENABLED": "false", "DB_POOL_MAX_SIZE": "10", "SERVER_COMPRESSION_ENABLED": "false"},
    "vt-only": {"VIRTUAL_THREADS_ENABLED": "true", "DB_POOL_MAX_SIZE": "10", "SERVER_COMPRESSION_ENABLED": "false"},
    "pool-30": {"VIRTUAL_THREADS_ENABLED": "true", "DB_POOL_MAX_SIZE": "30", "SERVER_COMPRESSION_ENABLED": "true"},
    "cluster-2node": {"VIRTUAL_THREADS_ENABLED": "true", "DB_POOL_MAX_SIZE": "30", "SERVER_COMPRESSION_ENABLED": "true", "CLUSTER": "1"},
}


def compose_files(use_cluster):
    files = ["-f", "compose.yaml"]
    if use_cluster:
        files += ["-f", "compose.cluster.yaml"]
    return files


def wait_ready(base_url, timeout_s=90):
    deadline = time.monotonic() + timeout_s
    url = base_url.rstrip("/") + "/actuator/health/readiness"
    while time.monotonic() < deadline:
        try:
            with urllib.request.urlopen(url, timeout=2) as res:
                if res.status == 200:
                    return True
        except Exception:
            pass
        time.sleep(2)
    raise TimeoutError(f"Service not ready after {timeout_s}s: {url}")


def build_summary_row(name, result_dir):
    files = sorted(pathlib.Path(result_dir).glob("*-run*.json"))
    if not files:
        return {"profile": name, "rps": None, "p95": None}
    docs = [json.loads(f.read_text(encoding="utf-8"))["metadata"] for f in files]
    rps = round(sum(d.get("measuredThroughputRps", 0.0) for d in docs) / len(docs), 2)
    p95 = round(sum((d.get("latenciesMs") or {}).get("readP95", 0.0) for d in docs) / len(docs), 2)
    return {"profile": name, "rps": rps, "p95": p95}


def run_profile(name, overrides, args):
    use_cluster = overrides.get("CLUSTER") == "1"
    env = {**os.environ, **{k: v for k, v in overrides.items() if k != "CLUSTER"}}
    c_args = ["docker", "compose", *compose_files(use_cluster)]
    subprocess.run([*c_args, "up", "-d", "--build"], cwd=ROOT, env=env, check=True)
    wait_ready(args.base_url)

    cmd = [
        "python", "-B", "load_test_v2/run-phase2-benchmark.py",
        "--label", name, "--scenarios", *args.scenarios,
        "--repeats", str(args.repeats), "--duration", str(args.duration),
        "--base-url", args.base_url,
    ]
    subprocess.run(cmd, cwd=ROOT, env=env, check=True)
    subprocess.run([*c_args, "down"], cwd=ROOT, env=env, check=True)


def main():
    ap = argparse.ArgumentParser(description=__doc__)
    ap.add_argument("--profiles", nargs="+", default=list(PROFILES.keys()), choices=list(PROFILES.keys()))
    ap.add_argument("--scenarios", nargs="+", default=["k1", "k2"])
    ap.add_argument("--repeats", type=int, default=1)
    ap.add_argument("--duration", type=int, default=30)
    ap.add_argument("--base-url", default="http://127.0.0.1:8080")
    ap.add_argument("--dry-run", action="store_true")
    args = ap.parse_args()

    for name in args.profiles:
        if args.dry_run:
            print(f"[dry-run] {name} -> {PROFILES[name]}")
        else:
            run_profile(name, PROFILES[name], args)


if __name__ == "__main__":
    main()
