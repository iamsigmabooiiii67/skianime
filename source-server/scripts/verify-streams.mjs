import { execFile } from "node:child_process";
import { promisify } from "node:util";
import { createServer } from "node:http";
import { Readable } from "node:stream";
import { pipeline } from "node:stream/promises";
import { writeFile } from "node:fs/promises";
import { apiRequest, base } from "./verification-api.mjs";
import { USER_AGENT } from "../src/providers/common.js";
import { upstreamPage } from "../src/hls-audio.js";

const run = promisify(execFile);
const catalog = await apiRequest("/api/v1/providers");
if (!catalog.ok) throw new Error(`Catalog HTTP ${catalog.status}`);
const { providers } = await catalog.json();
if (!providers.length || !["sub", "dub"].every((mode) => providers.some((p) => p.audio.includes(mode)))) {
  throw new Error("Catalog must have verified Sub and Dub providers");
}

// Keep the bearer out of ffprobe arguments and away from third-party media hosts.
async function relayProbe(stream) {
  const server = createServer(async (request, response) => {
    try {
      if (!request.url.startsWith("/api/proxy?")) return response.writeHead(404).end();
      const headers = {};
      if (request.headers.range) headers.Range = request.headers.range;
      const upstream = await apiRequest(request.url, { headers, method: request.method });
      if (!upstream.ok) {
        await upstream.body?.cancel();
        return response.writeHead(upstream.status).end();
      }
      const type = upstream.headers.get("content-type") || "application/octet-stream";
      response.setHeader("Content-Type", type);
      if (/mpegurl/i.test(type)) {
        const text = await upstream.text();
        return response.end(text.replaceAll(`${base}/api/proxy?`, `${local}/api/proxy?`));
      }
      for (const key of ["content-length", "content-range", "accept-ranges"]) {
        if (upstream.headers.has(key)) response.setHeader(key, upstream.headers.get(key));
      }
      response.statusCode = upstream.status;
      if (!upstream.body) return response.end();
      await pipeline(Readable.fromWeb(upstream.body), response);
    } catch {
      response.destroy();
    }
  });
  await new Promise((resolve, reject) => server.once("error", reject).listen(0, "127.0.0.1", resolve));
  const local = `http://127.0.0.1:${server.address().port}`;
  try {
    return await probe(`${local}/api/proxy?${new URLSearchParams({ url: stream.url, referer: stream.pageUrl })}`);
  } finally {
    server.close();
    server.closeAllConnections();
  }
}

async function probe(url, page) {
  const headers = page ? ["-user_agent", USER_AGENT, "-headers", `Referer: ${page.href}\r\nOrigin: ${page.origin}\r\n`] : [];
  try {
    const { stdout } = await run("ffprobe", ["-v", "error", ...headers, "-read_intervals", "%+3", "-show_entries",
      "stream=codec_name,codec_type,width,height:format=duration", "-of", "json", url],
    { timeout: 25_000, maxBuffer: 1024 * 1024, env: { PATH: process.env.PATH } });
    return JSON.parse(stdout).streams || [];
  } catch (error) {
    if (error.code === "ENOENT") throw new Error("Install ffprobe before verifying streams");
    return [];
  }
}

const reports = [];
for (const { id: providerId, audio: modes } of providers) {
  for (const audio of modes) {
    const started = Date.now();
    const response = await apiRequest("/api/v1/resolve", { method: "POST",
      headers: { "Content-Type": "application/json" },
      body: JSON.stringify({ anime: { anilistId: 97938, malId: 34566, titles: ["Boruto: Naruto Next Generations", "Boruto"],
        year: 2017, format: "TV" }, episode: 92, audio, quality: "720p", providerId }) });
    if (!response.ok) throw new Error(`${providerId} ${audio}: resolution HTTP ${response.status}`);
    const result = await response.json();
    if (result.provider.id !== providerId || result.stream.audio !== audio) throw new Error("Incorrect provider or audio");
    const stream = result.stream;
    const entry = { providerId, audio, resolutionMs: Date.now() - started, subtitles: stream.subtitles.length, routes: [] };
    for (const relay of [false, true]) {
      const start = Date.now();
      const tracks = relay ? await relayProbe(stream) : await probe(stream.url, upstreamPage(stream.pageUrl).url);
      const ok = tracks.some((item) => item.codec_type === "video") && tracks.some((item) => item.codec_type === "audio");
      entry.routes.push({ relay, ok, elapsedMs: Date.now() - start, tracks });
    }
    console.log(JSON.stringify(entry));
    reports.push(entry);
    if (!entry.routes.some((route) => route.ok)) process.exitCode = 1;
  }
}
if (process.env.STREAM_CHECK_REPORT) await writeFile(process.env.STREAM_CHECK_REPORT, JSON.stringify(reports, null, 2) + "\n");
