import importlib.util
import pathlib
import tempfile
import unittest

ROOT = pathlib.Path(__file__).resolve().parents[2]


def load_module(name, rel_path):
    spec = importlib.util.spec_from_file_location(name, ROOT / rel_path)
    mod = importlib.util.module_from_spec(spec)
    spec.loader.exec_module(mod)
    return mod


T31 = load_module("run_t31_kaggle", "load_test_v2/run-t31-kaggle.py")
SUMMARIZE = load_module("summarize_history", "load_test_v2/summarize-history.py")


class T31KaggleTest(unittest.TestCase):
    def test_nginx_config_enables_keepalive(self):
        with tempfile.TemporaryDirectory() as tmp:
            cfg = T31.build_nginx_config(pathlib.Path(tmp))
            self.assertIn("keepalive 64;", cfg)
            self.assertIn("proxy_http_version 1.1;", cfg)

    def test_k6_source_uses_short_graceful_stop_and_timeout(self):
        self.assertIn("gracefulStop: '1s'", T31.K6_SOURCE)
        self.assertIn("timeout: '5s'", T31.K6_SOURCE)

    def test_summarize_history_parses_b5_zip(self):
        z = ROOT / "docs" / "phase2" / "performance" / "measure-B5-khanh.zip"
        row = SUMMARIZE.parse_zip(z)
        self.assertEqual(row["name"], "measure-B5-khanh")
        self.assertGreater(row["k5_429"], 90.0)
        self.assertEqual(row["k5_logout"], 100.0)


if __name__ == "__main__":
    unittest.main()
