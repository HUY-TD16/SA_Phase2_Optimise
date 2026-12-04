import importlib.util
import json
import pathlib
import tempfile
import unittest

ROOT = pathlib.Path(__file__).resolve().parents[2]
SPEC = importlib.util.spec_from_file_location("run_ab_tuning", ROOT / "load_test_v2" / "run-ab-tuning.py")
MOD = importlib.util.module_from_spec(SPEC)
SPEC.loader.exec_module(MOD)


class AbTuningTest(unittest.TestCase):
    def test_compose_files_for_single_and_cluster(self):
        self.assertEqual(MOD.compose_files(False), ["-f", "compose.yaml"])
        self.assertEqual(MOD.compose_files(True), ["-f", "compose.yaml", "-f", "compose.cluster.yaml"])

    def test_build_summary_row_averages_runs(self):
        with tempfile.TemporaryDirectory() as tmp:
            p = pathlib.Path(tmp)
            (p / "k1-run1.json").write_text(json.dumps({"metadata": {"measuredThroughputRps": 500.0, "latenciesMs": {"readP95": 20.0}}}), encoding="utf-8")
            (p / "k1-run2.json").write_text(json.dumps({"metadata": {"measuredThroughputRps": 700.0, "latenciesMs": {"readP95": 10.0}}}), encoding="utf-8")
            row = MOD.build_summary_row("pool-30", p)
            self.assertEqual(row, {"profile": "pool-30", "rps": 600.0, "p95": 15.0})


if __name__ == "__main__":
    unittest.main()
