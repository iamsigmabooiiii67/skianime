import json
import math
import pathlib
import statistics
import sys
import zipfile
from typing import Any

ROOT = pathlib.Path(__file__).resolve().parent.parent
STARTUP_LIMITS = {"coldStartupWithProfile": 2_000, "coldStartupWithoutProfile": 2_500}
REQUIRED_BENCHMARKS = {*STARTUP_LIMITS, "settingsScroll"}


def check_number(value: object, label: str) -> None:
    """Reject missing, nonnumeric and nonfinite benchmark values."""
    if isinstance(value, bool) or not isinstance(value, (int, float)):
        raise ValueError(f"{label} must be a finite nonnegative number")
    if not 0 <= value <= sys.float_info.max or not math.isfinite(value):
        raise ValueError(f"{label} must be a finite nonnegative number")


def median_runs(measurement: dict[str, Any], name: str, metric: str) -> float:
    """Read the median of a required metric after validating its runs."""
    record = measurement["metrics"].get(metric)
    if not isinstance(record, dict):
        raise ValueError(f"Missing {name}.{metric} measurements")
    runs = record.get("runs")
    if not isinstance(runs, list) or not runs:
        raise ValueError(f"{name}.{metric}.runs must be a nonempty list")
    for value in runs:
        check_number(value, f"{name}.{metric}.runs")
    return float(statistics.median(runs))


def check_benchmarks(outputs: pathlib.Path) -> dict[str, dict[str, Any]]:
    """Require complete emulator benchmark reports and enforce their limits."""
    measurements: dict[str, dict[str, Any]] = {}
    for path in sorted(outputs.rglob("*.json")):
        try:
            data = json.loads(path.read_text(encoding="utf-8"))
        except (ValueError, UnicodeDecodeError) as err:
            raise ValueError(f"Invalid benchmark JSON in {path}: {err}") from err
        if not isinstance(data, dict):
            raise ValueError(f"Expected a JSON object in {path}")
        benchmarks = data.get("benchmarks", [])
        if not isinstance(benchmarks, list):
            raise ValueError(f"benchmarks must be a list in {path}")
        for result in benchmarks:
            if not isinstance(result, dict) or not isinstance(result.get("name"), str):
                raise ValueError(f"Invalid benchmark entry in {path}")
            name = result["name"]
            if name not in REQUIRED_BENCHMARKS:
                continue
            measurement = {
                "metrics": result.get("metrics", {}),
                "sampledMetrics": result.get("sampledMetrics", {}),
            }
            for field, metrics in measurement.items():
                if not isinstance(metrics, dict):
                    raise ValueError(f"{name}.{field} must be an object")
            for metric in measurement["metrics"]:
                median_runs(measurement, name, metric)
            # Android test output can contain identical copies of a report.
            if name in measurements and measurements[name] != measurement:
                raise ValueError(f"Conflicting measurements for {name}")
            measurements[name] = measurement

    missing = REQUIRED_BENCHMARKS - measurements.keys()
    if missing:
        raise ValueError(f"Missing required benchmarks: {', '.join(sorted(missing))}")

    for name, limit in STARTUP_LIMITS.items():
        median = median_runs(measurements[name], name, "timeToInitialDisplayMs")
        if median > limit:
            raise ValueError(
                f"{name} median {median:.1f} ms exceeds the {limit} ms gate"
            )

    frame_count = median_runs(
        measurements["settingsScroll"], "settingsScroll", "frameCount"
    )
    if frame_count < 30:
        raise ValueError(f"settingsScroll median frame count {frame_count} is below 30")

    frame_duration = measurements["settingsScroll"]["sampledMetrics"].get(
        "frameDurationCpuMs"
    )
    if not isinstance(frame_duration, dict):
        raise ValueError("Missing settingsScroll.frameDurationCpuMs measurements")
    p95 = frame_duration.get("P95")
    check_number(p95, "settingsScroll.frameDurationCpuMs.P95")
    if p95 > 200:
        raise ValueError(
            f"settingsScroll CPU frame p95 {p95:.1f} ms exceeds the 200 ms gate"
        )
    return measurements


def main(root: pathlib.Path = ROOT) -> None:
    """Validate the release artifact and write an emulator-only performance report."""
    apk = root / "app/build/outputs/apk/release/app-release.apk"
    profiles = sorted(
        p
        for p in (root / "app/src").rglob("baseline-prof.txt")
        if "com/skianime/app/" in p.read_text(encoding="utf-8")
    )
    if not profiles:
        raise ValueError("The generated profile has no app methods")
    apk_bytes = apk.stat().st_size
    if apk_bytes >= 20 * 1024 * 1024:
        raise ValueError("Release APK exceeds the 20 MB size gate")
    with zipfile.ZipFile(apk) as archive:
        if len(archive.read("assets/dexopt/baseline.prof")) <= 100:
            raise ValueError("Missing compiled Baseline Profile")
        if not archive.read("assets/dexopt/baseline.profm"):
            raise ValueError("Missing profile metadata")

    measurements = check_benchmarks(root / "baselineprofile/build/outputs")
    report = {
        "device": "GitHub Actions API 34 x86_64 emulator",
        "physicalDevice": False,
        "apkBytes": apk_bytes,
        "profiles": [str(p.relative_to(root)) for p in profiles],
        "measurements": measurements,
    }
    encoded = json.dumps(report, indent=2) + "\n"
    (root / "performance-results.json").write_text(encoded, encoding="utf-8")
    print(encoded, end="")


if __name__ == "__main__":
    try:
        main()
    except (OSError, ValueError, KeyError, zipfile.BadZipFile) as err:
        raise SystemExit(f"Performance gate failed: {err}") from err
