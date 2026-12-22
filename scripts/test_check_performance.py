import contextlib
import importlib.util
import io
import json
import pathlib
import subprocess
import sys
import tempfile
import unittest
import zipfile
from typing import Any

SCRIPT = pathlib.Path(__file__).with_name("check-performance.py")
SPEC = importlib.util.spec_from_file_location("check_performance", SCRIPT)
if SPEC is None or SPEC.loader is None:
    raise ImportError(f"Cannot load {SCRIPT}")
performance = importlib.util.module_from_spec(SPEC)
SPEC.loader.exec_module(performance)


def benchmark_report() -> dict[str, Any]:
    """Build synthetic reports without Android artifacts or live services."""
    return {
        "benchmarks": [
            {
                "name": "coldStartupWithProfile",
                "metrics": {"timeToInitialDisplayMs": {"runs": [1_000, 1_100, 1_200]}},
            },
            {
                "name": "coldStartupWithoutProfile",
                "metrics": {"timeToInitialDisplayMs": {"runs": [1_200, 1_300, 1_400]}},
            },
            {
                "name": "settingsScroll",
                "metrics": {"frameCount": {"runs": [30, 40, 50]}},
                "sampledMetrics": {"frameDurationCpuMs": {"P50": 50, "P95": 100}},
            },
        ]
    }


class PerformanceGateTest(unittest.TestCase):
    def setUp(self) -> None:
        self.temp = tempfile.TemporaryDirectory()
        self.addCleanup(self.temp.cleanup)
        self.root = pathlib.Path(self.temp.name)
        self.outputs = self.root / "baselineprofile/build/outputs"
        self.outputs.mkdir(parents=True)

    def write_report(self, data: object, name: str = "benchmark.json") -> None:
        (self.outputs / name).write_text(json.dumps(data), encoding="utf-8")

    def make_artifacts(
        self, profile: bytes = b"p" * 101, metadata: bytes = b"m"
    ) -> None:
        """Create fake profile entries in a ZIP, never a real APK build."""
        source = (
            self.root / "app/src/release/generated/baselineProfiles/baseline-prof.txt"
        )
        source.parent.mkdir(parents=True, exist_ok=True)
        source.write_text("Lcom/skianime/app/MainActivity;\n", encoding="utf-8")
        apk = self.root / "app/build/outputs/apk/release/app-release.apk"
        apk.parent.mkdir(parents=True, exist_ok=True)
        with zipfile.ZipFile(apk, "w") as archive:
            archive.writestr("assets/dexopt/baseline.prof", profile)
            archive.writestr("assets/dexopt/baseline.profm", metadata)

    def test_complete_benchmarks_pass(self) -> None:
        self.write_report(benchmark_report())
        measurements = performance.check_benchmarks(self.outputs)
        self.assertEqual(set(measurements), performance.REQUIRED_BENCHMARKS)
        self.assertEqual(
            measurements["settingsScroll"]["metrics"]["frameCount"]["runs"],
            [30, 40, 50],
        )

    def test_missing_output_directory_fails(self) -> None:
        with self.assertRaisesRegex(ValueError, "Missing required benchmarks"):
            performance.check_benchmarks(self.root / "missing")

    def test_missing_each_required_benchmark_fails(self) -> None:
        for name in sorted(performance.REQUIRED_BENCHMARKS):
            with self.subTest(name=name):
                data = benchmark_report()
                data["benchmarks"] = [
                    entry for entry in data["benchmarks"] if entry["name"] != name
                ]
                self.write_report(data)
                with self.assertRaisesRegex(
                    ValueError, f"Missing required benchmarks: {name}"
                ):
                    performance.check_benchmarks(self.outputs)

    def test_empty_or_metadata_only_reports_fail(self) -> None:
        for data in ({}, {"benchmarks": []}, {"context": {"sdk": 34}}):
            with self.subTest(data=data):
                self.write_report(data)
                with self.assertRaisesRegex(ValueError, "Missing required benchmarks"):
                    performance.check_benchmarks(self.outputs)

    def test_malformed_json_fails_even_alongside_valid_report(self) -> None:
        self.write_report(benchmark_report())
        (self.outputs / "broken.json").write_text("{broken", encoding="utf-8")
        with self.assertRaisesRegex(ValueError, "Invalid benchmark JSON.*broken.json"):
            performance.check_benchmarks(self.outputs)

    def test_invalid_utf8_fails(self) -> None:
        (self.outputs / "benchmark.json").write_bytes(b"\xff")
        with self.assertRaisesRegex(ValueError, "Invalid benchmark JSON"):
            performance.check_benchmarks(self.outputs)

    def test_invalid_report_shapes_fail(self) -> None:
        for data in (
            [],
            None,
            {"benchmarks": {}},
            {"benchmarks": [None]},
            {"benchmarks": [{"name": []}]},
        ):
            with self.subTest(data=data):
                self.write_report(data)
                with self.assertRaises(ValueError):
                    performance.check_benchmarks(self.outputs)

    def test_required_metrics_cannot_be_replaced_by_other_metrics(self) -> None:
        for index, metric in (
            (0, "timeToInitialDisplayMs"),
            (1, "timeToInitialDisplayMs"),
            (2, "frameCount"),
        ):
            with self.subTest(index=index):
                data = benchmark_report()
                data["benchmarks"][index]["metrics"] = {"unrelated": {"runs": [1]}}
                self.write_report(data)
                with self.assertRaisesRegex(ValueError, f"Missing .*{metric}"):
                    performance.check_benchmarks(self.outputs)

    def test_missing_or_nonobject_metric_sections_fail(self) -> None:
        for field in ("metrics", "sampledMetrics"):
            for value in (None, [], "invalid"):
                with self.subTest(field=field, value=value):
                    data = benchmark_report()
                    data["benchmarks"][2][field] = value
                    self.write_report(data)
                    with self.assertRaisesRegex(
                        ValueError, f"{field} must be an object"
                    ):
                        performance.check_benchmarks(self.outputs)
        data = benchmark_report()
        del data["benchmarks"][2]["metrics"]
        self.write_report(data)
        with self.assertRaisesRegex(ValueError, "Missing settingsScroll.frameCount"):
            performance.check_benchmarks(self.outputs)

    def test_missing_or_invalid_runs_fail(self) -> None:
        for record in (None, [], {}, {"runs": []}, {"runs": None}, {"runs": "100"}):
            with self.subTest(record=record):
                data = benchmark_report()
                data["benchmarks"][0]["metrics"]["timeToInitialDisplayMs"] = record
                self.write_report(data)
                with self.assertRaisesRegex(
                    ValueError, "coldStartupWithProfile.timeToInitialDisplayMs"
                ):
                    performance.check_benchmarks(self.outputs)

    def test_invalid_run_values_fail(self) -> None:
        for value in (
            None,
            "10",
            True,
            False,
            -1,
            float("nan"),
            float("inf"),
            -float("inf"),
            10**400,
        ):
            with self.subTest(value=value):
                data = benchmark_report()
                data["benchmarks"][0]["metrics"]["timeToInitialDisplayMs"]["runs"] = [
                    value
                ]
                self.write_report(data)
                with self.assertRaisesRegex(ValueError, "finite nonnegative number"):
                    performance.check_benchmarks(self.outputs)

    def test_invalid_additional_metric_fails(self) -> None:
        data = benchmark_report()
        data["benchmarks"][2]["metrics"]["extra"] = {"runs": []}
        self.write_report(data)
        with self.assertRaisesRegex(ValueError, "settingsScroll.extra.runs"):
            performance.check_benchmarks(self.outputs)

    def test_missing_frame_duration_section_fails(self) -> None:
        for value in ({}, {"frameDurationCpuMs": None}, {"frameDurationCpuMs": []}):
            with self.subTest(value=value):
                data = benchmark_report()
                data["benchmarks"][2]["sampledMetrics"] = value
                self.write_report(data)
                with self.assertRaisesRegex(
                    ValueError, "Missing settingsScroll.frameDurationCpuMs"
                ):
                    performance.check_benchmarks(self.outputs)
        data = benchmark_report()
        del data["benchmarks"][2]["sampledMetrics"]
        self.write_report(data)
        with self.assertRaisesRegex(
            ValueError, "Missing settingsScroll.frameDurationCpuMs"
        ):
            performance.check_benchmarks(self.outputs)

    def test_missing_p95_fails(self) -> None:
        data = benchmark_report()
        del data["benchmarks"][2]["sampledMetrics"]["frameDurationCpuMs"]["P95"]
        self.write_report(data)
        with self.assertRaisesRegex(ValueError, "frameDurationCpuMs.P95 must be"):
            performance.check_benchmarks(self.outputs)

    def test_invalid_p95_values_fail(self) -> None:
        for value in (
            None,
            "100",
            True,
            False,
            -0.001,
            float("nan"),
            float("inf"),
            -float("inf"),
            10**400,
        ):
            with self.subTest(value=value):
                data = benchmark_report()
                duration = data["benchmarks"][2]["sampledMetrics"]["frameDurationCpuMs"]
                duration["P95"] = value
                self.write_report(data)
                with self.assertRaisesRegex(
                    ValueError, "frameDurationCpuMs.P95 must be"
                ):
                    performance.check_benchmarks(self.outputs)

    def test_p95_zero_below_and_at_limit_pass(self) -> None:
        for value in (0, 199.999, 200):
            with self.subTest(value=value):
                data = benchmark_report()
                duration = data["benchmarks"][2]["sampledMetrics"]["frameDurationCpuMs"]
                duration["P95"] = value
                self.write_report(data)
                performance.check_benchmarks(self.outputs)

    def test_p95_above_limit_fails(self) -> None:
        data = benchmark_report()
        data["benchmarks"][2]["sampledMetrics"]["frameDurationCpuMs"]["P95"] = 200.001
        self.write_report(data)
        with self.assertRaisesRegex(ValueError, "exceeds the 200 ms gate"):
            performance.check_benchmarks(self.outputs)

    def test_startup_median_at_limits_passes(self) -> None:
        data = benchmark_report()
        for entry in data["benchmarks"][:2]:
            limit = performance.STARTUP_LIMITS[entry["name"]]
            entry["metrics"]["timeToInitialDisplayMs"]["runs"] = [
                limit - 1,
                limit,
                limit + 1,
            ]
        self.write_report(data)
        performance.check_benchmarks(self.outputs)

    def test_startup_median_above_each_limit_fails(self) -> None:
        for index in (0, 1):
            with self.subTest(index=index):
                data = benchmark_report()
                entry = data["benchmarks"][index]
                limit = performance.STARTUP_LIMITS[entry["name"]]
                entry["metrics"]["timeToInitialDisplayMs"]["runs"] = [
                    limit - 1,
                    limit + 0.001,
                    limit + 1,
                ]
                self.write_report(data)
                with self.assertRaisesRegex(ValueError, f"exceeds the {limit} ms gate"):
                    performance.check_benchmarks(self.outputs)

    def test_frame_count_at_minimum_passes(self) -> None:
        data = benchmark_report()
        data["benchmarks"][2]["metrics"]["frameCount"]["runs"] = [29, 30, 31]
        self.write_report(data)
        performance.check_benchmarks(self.outputs)

    def test_frame_count_below_minimum_fails(self) -> None:
        data = benchmark_report()
        data["benchmarks"][2]["metrics"]["frameCount"]["runs"] = [29, 29.999, 31]
        self.write_report(data)
        with self.assertRaisesRegex(ValueError, "is below 30"):
            performance.check_benchmarks(self.outputs)

    def test_reports_can_be_split_across_files(self) -> None:
        for index, entry in enumerate(benchmark_report()["benchmarks"]):
            self.write_report({"benchmarks": [entry]}, f"report-{index}.json")
        self.assertEqual(len(performance.check_benchmarks(self.outputs)), 3)

    def test_unrelated_profile_benchmarks_do_not_need_performance_metrics(self) -> None:
        data = benchmark_report()
        data["benchmarks"].append({"name": "generate"})
        self.write_report(data)
        self.assertEqual(len(performance.check_benchmarks(self.outputs)), 3)

    def test_identical_report_copies_pass(self) -> None:
        data = benchmark_report()
        self.write_report(data)
        self.write_report(data, "copy.json")
        performance.check_benchmarks(self.outputs)

    def test_conflicting_report_copies_fail(self) -> None:
        self.write_report(benchmark_report())
        data = benchmark_report()
        data["benchmarks"][2]["sampledMetrics"]["frameDurationCpuMs"]["P95"] = 201
        self.write_report(data, "copy.json")
        with self.assertRaisesRegex(
            ValueError, "Conflicting measurements for settingsScroll"
        ):
            performance.check_benchmarks(self.outputs)

    def test_main_writes_an_emulator_report_only_after_all_gates_pass(self) -> None:
        self.make_artifacts()
        self.write_report(benchmark_report())
        with contextlib.redirect_stdout(io.StringIO()) as stdout:
            performance.main(self.root)
        report = json.loads(
            (self.root / "performance-results.json").read_text(encoding="utf-8")
        )
        self.assertFalse(report["physicalDevice"])
        self.assertIn("emulator", report["device"])
        apk = self.root / "app/build/outputs/apk/release/app-release.apk"
        self.assertEqual(report["apkBytes"], apk.stat().st_size)
        self.assertEqual(json.loads(stdout.getvalue()), report)

    def test_main_does_not_write_a_success_report_for_missing_p95(self) -> None:
        self.make_artifacts()
        data = benchmark_report()
        del data["benchmarks"][2]["sampledMetrics"]["frameDurationCpuMs"]["P95"]
        self.write_report(data)
        with self.assertRaisesRegex(ValueError, "P95"):
            performance.main(self.root)
        self.assertFalse((self.root / "performance-results.json").exists())

    def test_missing_app_profile_fails(self) -> None:
        with self.assertRaisesRegex(ValueError, "no app methods"):
            performance.main(self.root)

    def test_incomplete_compiled_profile_fails(self) -> None:
        for profile, metadata, message in (
            (b"p" * 100, b"m", "Missing compiled"),
            (b"p" * 101, b"", "Missing profile metadata"),
        ):
            with self.subTest(message=message):
                self.make_artifacts(profile, metadata)
                with self.assertRaisesRegex(ValueError, message):
                    performance.main(self.root)

    def test_apk_at_size_limit_fails(self) -> None:
        self.make_artifacts()
        apk = self.root / "app/build/outputs/apk/release/app-release.apk"
        with apk.open("r+b") as output:
            output.truncate(20 * 1024 * 1024)
        with self.assertRaisesRegex(ValueError, "20 MB size gate"):
            performance.main(self.root)

    def test_gate_still_runs_when_python_assertions_are_disabled(self) -> None:
        code = (
            "import importlib.util, pathlib; "
            f"spec = importlib.util.spec_from_file_location('gate', {str(SCRIPT)!r}); "
            "gate = importlib.util.module_from_spec(spec); "
            "spec.loader.exec_module(gate); "
            f"gate.check_benchmarks(pathlib.Path({str(self.outputs)!r}))"
        )
        result = subprocess.run(
            [sys.executable, "-O", "-c", code],
            capture_output=True,
            text=True,
            check=False,
        )
        self.assertNotEqual(result.returncode, 0)
        self.assertIn("Missing required benchmarks", result.stderr)


if __name__ == "__main__":
    unittest.main()
