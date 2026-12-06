import { spawnSync } from "node:child_process";
import { writeFile } from "node:fs/promises";

const base = "https://api.banime.top";
const reports = [];
for (const providerId of ["anilight", "123anime"]) {
  for (const audio of ["sub", "dub"]) {
    const started = Date.now();
    const response = await fetch(`${base}/api/v1/resolve`, { method: "POST", signal: AbortSignal.timeout(15_000),
      headers: { "User-Agent": "ski-animeapp/1.1", "Content-Type": "application/json" },
      body: JSON.stringify({ anime: { anilistId: 97938, malId: 34566, titles: ["Boruto: Naruto Next Generations", "Boruto"],
        year: 2017, format: "TV" }, episode: 92, audio, quality: "720p", providerId }) });
    if (!response.ok) throw new Error(`${providerId} ${audio}: resolution HTTP ${response.status}`);
    const result = await response.json();
    if (result.provider.id !== providerId || result.stream.audio !== audio) throw new Error("Incorrect provider or audio");
    const stream = result.stream;
    const entry = { providerId, audio, resolutionMs: Date.now() - started, subtitles: stream.subtitles.length, routes: [] };
    for (const relay of [false, true]) {
      const url = relay ? `${base}/api/proxy?${new URLSearchParams({ url: stream.url, referer: stream.pageUrl })}` : stream.url;
      const start = Date.now();
      const probe = spawnSync("ffprobe", ["-v", "error", "-user_agent", relay ? "ski-animeapp/1.1" :
        "Mozilla/5.0 (Windows NT 10.0; Win64; x64) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/139.0.0.0 Safari/537.36",
        "-headers", `Referer: ${stream.pageUrl}\r\n`, "-read_intervals", "%+3", "-show_entries",
        "stream=codec_name,codec_type,width,height:format=duration", "-of", "json", url],
      { timeout: 25_000, encoding: "utf8", maxBuffer: 1024 * 1024 });
      let tracks = [];
      try { tracks = JSON.parse(probe.stdout).streams || []; } catch { /* A failed probe has no usable stream metadata. */ }
      const ok = probe.status === 0 && tracks.some((item) => item.codec_type === "video") && tracks.some((item) => item.codec_type === "audio");
      entry.routes.push({ relay, ok, elapsedMs: Date.now() - start, tracks });
    }
    console.log(JSON.stringify(entry));
    reports.push(entry);
    if (!entry.routes.some((route) => route.ok)) throw new Error(`${providerId} ${audio}: no playable route`);
  }
}
if (process.env.STREAM_CHECK_REPORT) await writeFile(process.env.STREAM_CHECK_REPORT, JSON.stringify(reports, null, 2) + "\n");
