import json
import math
import pathlib
import statistics
import zipfile

root = pathlib.Path(__file__).resolve().parent.parent
apk = root / "app/build/outputs/apk/release/app-release.apk"
profiles = [p for p in (root / "app/src").rglob("baseline-prof.txt") if "com/skianime/app/" in p.read_text()]
assert profiles, "The generated profile has no app methods"
assert apk.stat().st_size < 20 * 1024 * 1024, "Release APK exceeds the 20 MB size gate"
with zipfile.ZipFile(apk) as archive:
    assert len(archive.read("assets/dexopt/baseline.prof")) > 100, "Missing compiled Baseline Profile"
    assert archive.read("assets/dexopt/baseline.profm"), "Missing profile metadata"

measurements = {}
for path in (root / "baselineprofile/build/outputs").rglob("*.json"):
    try:
        data = json.loads(path.read_text())
    except (ValueError, UnicodeDecodeError):
        continue
    for result in data.get("benchmarks", []):
        name = result.get("name", "")
        if name in {"coldStartupWithoutProfile", "coldStartupWithProfile", "settingsScroll"}:
            metrics = result.get("metrics", {})
            sampled = result.get("sampledMetrics", {})
            assert metrics or sampled, f"No measurements for {name}"
            for metric in metrics.values():
                values = metric.get("runs", [])
                assert values and all(isinstance(value, (int, float)) and math.isfinite(value) and value >= 0 for value in values)
            measurements[name] = {"metrics": metrics, "sampledMetrics": sampled}

assert len(measurements) == 3, f"Missing startup or scroll measurements: {list(measurements)}"

def median_runs(name, metric):
    return statistics.median(measurements[name]["metrics"][metric]["runs"])

startup_limits = {"coldStartupWithProfile": 2_000, "coldStartupWithoutProfile": 2_500}
for name, limit in startup_limits.items():
    median = median_runs(name, "timeToInitialDisplayMs")
    assert median <= limit, f"{name} median {median:.1f} ms exceeds the {limit} ms gate"

frame_count = median_runs("settingsScroll", "frameCount")
assert frame_count >= 30, f"settingsScroll median frame count {frame_count} is below 30"

frame_duration = measurements["settingsScroll"].get("sampledMetrics", {}).get("frameDurationCpuMs", {})
p95 = frame_duration.get("P95")
if p95 is not None:
    assert p95 <= 200, f"settingsScroll CPU frame p95 {p95:.1f} ms exceeds the 200 ms gate"

report = {"device": "GitHub Actions API 34 x86_64 emulator", "physicalDevice": False,
          "apkBytes": apk.stat().st_size, "profiles": [str(p.relative_to(root)) for p in profiles], "measurements": measurements}
target = root / "performance-results.json"
target.write_text(json.dumps(report, indent=2) + "\n")
print(json.dumps(report, indent=2))
