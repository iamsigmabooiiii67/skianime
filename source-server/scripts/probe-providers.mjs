import { writeFile } from "node:fs/promises";
import { createProviders } from "../src/providers/index.js";
import { loadConfig } from "../src/config.js";
import { createResolver, validateResolveRequest } from "../src/resolver.js";
import { probeDirectMedia } from "../src/media.js";

const status = { anizone: { audio: ["sub"] }, anilight: { audio: ["sub", "dub"] }, "123anime": { audio: ["sub", "dub"] } };
const providers = createProviders({ providerStatus: status });
const config = loadConfig();
config.providerHosts = new Set([...providers.values()].flatMap((provider) => [...provider.siteHosts]));
const resolver = createResolver({ config, providers });
const result = { checkedAt: new Date().toISOString(), providers: {} };
for (const [providerId, candidate] of Object.entries(status)) {
  const audio = [];
  const checks = [];
  for (const mode of candidate.audio) {
    const start = Date.now();
    try {
      const input = validateResolveRequest({ anime: { titles: ["Boruto: Naruto Next Generations", "Boruto"], anilistId: 97938,
        malId: 34566, year: 2017, format: "TV" }, episode: 92, audio: mode, quality: "720p", providerId }, providers);
      const resolved = await resolver.resolve(input, "deployment-probe");
      const stream = await probeDirectMedia(resolved.stream.url, resolved.stream.pageUrl, input,
        { signal: AbortSignal.timeout(10_000), mediaHosts: config.mediaHosts, maxRedirects: config.maxRedirects });
      if (stream.audio !== mode) throw new Error("audio mismatch");
      audio.push(mode);
      checks.push({ audio: mode, elapsedMs: Date.now() - start, kind: stream.kind,
        host: new URL(stream.url).hostname, subtitles: resolved.stream.subtitles.length });
      console.log(JSON.stringify({ providerId, ...checks.at(-1), outcome: "OK" }));
    } catch (error) {
      console.log(JSON.stringify({ providerId, audio: mode, elapsedMs: Date.now() - start, outcome: error.code || "FAILED" }));
    }
  }
  if (audio.length) result.providers[providerId] = { audio, checks };
}
if (Object.keys(result.providers).length < 2) throw new Error("At least two verified providers are required for deployment");
if (process.argv.includes("--write")) await writeFile(new URL("../src/provider-status.json", import.meta.url), JSON.stringify(result, null, 2) + "\n");
