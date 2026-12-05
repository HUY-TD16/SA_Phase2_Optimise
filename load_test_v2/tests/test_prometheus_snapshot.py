import importlib.util
import pathlib
import unittest
from unittest.mock import MagicMock, patch

SPEC = importlib.util.spec_from_file_location(
    "benchmark", pathlib.Path(__file__).resolve().parents[1] / "run-phase2-benchmark.py"
)
MOD = importlib.util.module_from_spec(SPEC)
SPEC.loader.exec_module(MOD)


class PrometheusSnapshotTest(unittest.TestCase):
    def test_labels_with_spaces_and_escaped_quotes(self):
        payload = '''# HELP jvm_info JVM information
jvm_info{runtime="OpenJDK Runtime Environment"} 1
jvm_gc_pause_seconds_count{cause="Allocation Failure"} 3
jvm_gc_pause_seconds_sum{cause="Allocation Failure"} 0.125
hikaricp_connections_timeout_total{pool="cinema pool"} 2
cache_gets_total{cache="movie cache",result="hit"} 7
cache_gets_total{cache="movie cache",result="miss"} 4
jvm_memory_used_bytes{area="heap",id="G1 Eden Space"} 1024
irrelevant{label="escaped \\"quote\\" and } brace"} 1
malformed_sample not-a-number
'''
        response = MagicMock()
        response.status = 200
        response.read.return_value = payload.encode()
        response.__enter__.return_value = response
        with patch.object(MOD.urllib.request, "urlopen", return_value=response):
            result = MOD.snap_prom("http://localhost:8080")
        self.assertEqual(result, {
            "gcCount": 3.0, "gcSum": 0.125, "hikariTimeout": 2.0,
            "cacheHit": 7.0, "cacheMiss": 4.0, "heapBytes": 1024.0,
        })


if __name__ == "__main__":
    unittest.main()
