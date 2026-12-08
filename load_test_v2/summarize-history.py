#!/usr/bin/env python3
"""Summarizes Before -> B1..B5 evidence zips in docs/phase2/performance into Markdown."""
import argparse
import json
import pathlib
import statistics
import zipfile

ROOT = pathlib.Path(__file__).resolve().parent.parent
PERF_DIR = ROOT / "docs" / "phase2" / "performance"


def med(vals):
    nums = [float(v) for v in vals if isinstance(v, (int, float)) and not isinstance(v, bool)]
    return round(statistics.median(nums), 2) if nums else None


def fmt(val, suffix=""):
    return "—" if val is None else f"{val:,.2f}{suffix}"


def parse_zip(zip_path):
    with zipfile.ZipFile(zip_path) as zf:
        names = zf.namelist()
        after_dirs = sorted({n.split("/")[1] for n in names if "phase2-after/" in n})
        ceil_dirs = sorted({n.split("/")[1] for n in names if "ceiling-" in n})
        out = {"name": zip_path.stem}
        if after_dirs:
            p = f"phase2_results/{after_dirs[0]}/"
            for sc, key in (("k1", "k1"), ("k5", "k5"), ("k6", "k6")):
                runs = [json.loads(zf.read(f"{p}{sc}-run{r}.json")) for r in (1, 2, 3) if f"{p}{sc}-run{r}.json" in names]
                ms = [d.get("metadata") or {} for d in runs if (d.get("metadata") or {}).get("measuredRequests", 0) > 0]
                ls = [m.get("latenciesMs") or {} for m in ms]
                ss = [m.get("securityAudit") or {} for m in ms]
                ts = [d.get("telemetry") or {} for d in runs]
                if key == "k1":
                    out["k1_rps"] = med([m.get("measuredThroughputRps") for m in ms])
                    out["k1_bytes"] = med([m.get("avgPayloadBytes") for m in ms])
                elif key == "k5":
                    out["k5_429"] = med([(s.get("attackerBlocked429Rate") or 0) * 100 for s in ss])
                    out["k5_p95"] = med([s.get("customerP95UnderAttackMs") for s in ss])
                    out["k5_logout"] = med([(s.get("jwtLogoutRevocationRate") or 0) * 100 for s in ss])
                    out["k5_nist"] = med([(s.get("nistLongPasswordRate") or 0) * 100 for s in ss])
                elif key == "k6":
                    out["k6_rps"] = med([m.get("measuredThroughputRps") for m in ms])
                    out["k6_p95"] = med([l.get("readP95") for l in ls])
                    out["k6_rss"] = med([((t.get("resources") or {}).get("api") or {}).get("rssPeakMiB") for t in ts])
                    out["k6_ht"] = med([(t.get("prometheusDelta") or {}).get("hikariTimeoutDelta") for t in ts if t.get("prometheusDelta")])
        if ceil_dirs:
            cp = f"phase2_results/{ceil_dirs[0]}/"
            k1c = [json.loads(zf.read(f"{cp}k1-run{r}.json")).get("metadata") or {} for r in (1, 2, 3) if f"{cp}k1-run{r}.json" in names]
            out["k1_ceil"] = med([m.get("peakStageRps") for m in k1c])
        return out


def build_markdown(rows):
    lines = [
        "# Tổng hợp kết quả đo hiệu năng & bảo mật (B1 → B5)",
        "",
        "| Mốc | K1 RPS | K1 Ceiling | K1 Bytes | K5 429 % | K5 Cust p95 (ms) | K5 Logout % | K5 NIST % | K6 RPS | K6 Read p95 (ms) | K6 RSS (MiB) | K6 Hikari Timeout |",
        "| --- | ---: | ---: | ---: | ---: | ---: | ---: | ---: | ---: | ---: | ---: | ---: |",
    ]
    for r in rows:
        lines.append(
            f"| **{r['name']}** | {fmt(r.get('k1_rps'))} | {fmt(r.get('k1_ceil'))} | {fmt(r.get('k1_bytes'))} | "
            f"{fmt(r.get('k5_429'))} | {fmt(r.get('k5_p95'))} | {fmt(r.get('k5_logout'))} | {fmt(r.get('k5_nist'))} | "
            f"{fmt(r.get('k6_rps'))} | {fmt(r.get('k6_p95'))} | {fmt(r.get('k6_rss'))} | {fmt(r.get('k6_ht'))} |"
        )
    return "\n".join(lines) + "\n"


def main():
    ap = argparse.ArgumentParser(description=__doc__)
    ap.add_argument("--perf-dir", type=pathlib.Path, default=PERF_DIR)
    ap.add_argument("--output", type=pathlib.Path, default=PERF_DIR / "bao-cao-tong-hop.md")
    args = ap.parse_args()
    zips = sorted(args.perf_dir.glob("measure-B*-khanh.zip"))
    md = build_markdown([parse_zip(z) for z in zips])
    args.output.write_text(md, encoding="utf-8")
    print(f"Wrote {args.output} ({len(zips)} snapshots)")


if __name__ == "__main__":
    main()
