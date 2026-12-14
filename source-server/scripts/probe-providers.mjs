import { verifiedRegistry, writeRegistry } from "./provider-coverage.mjs";
import { createProviders } from "../src/providers/index.js";
import { loadConfig } from "../src/config.js";
import { createResolver, validateResolveRequest } from "../src/resolver.js";
import { probeDirectMedia } from "../src/media.js";

const candidateAudio = { anizone: ["sub"], anilight: ["sub", "dub"], "123anime": ["sub", "dub"] };
const cases = [
  {
    label: "boruto-92",
    anime: { titles: ["Boruto: Naruto Next Generations", "Boruto"], anilistId: 97938, malId: 34566, year: 2017, format: "TV" },
    episode: 92
  },
  {
    label: "naruto-1",
    anime: { titles: ["Naruto"], anilistId: 20, malId: 20, year: 2002, format: "TV" },
    episode: 1
  },
  {
    label: "demon-slayer-1",
    anime: { titles: ["Demon Slayer: Kimetsu no Yaiba", "Kimetsu no Yaiba"], anilistId: 101922, malId: 38000, year: 2019, format: "TV" },
    episode: 1
  },
  {
    label: "cowboy-bebop-2",
    anime: { titles: ["Cowboy Bebop"], anilistId: 1, malId: 1, year: 1998, format: "TV" },
    episode: 2
  }
];
const config = loadConfig();
if (Object.values(config.animeOnsen).every(Boolean)) candidateAudio.animeonsen = ["sub"];
const status = Object.fromEntries(Object.entries(candidateAudio).map(([id, audio]) => [id, { audio }]));
const providers = createProviders({ providerStatus: status, animeOnsen: config.animeOnsen });
config.providerHosts = new Set([...providers.values()].flatMap((provider) => [...provider.siteHosts]));
const resolver = createResolver({ config, providers });
const checks = [];

for (const testCase of cases) {
  for (const [providerId, modes] of Object.entries(candidateAudio)) {
    for (const mode of modes) {
      const start = Date.now();
      try {
        const input = validateResolveRequest({
          anime: testCase.anime,
          episode: testCase.episode,
          audio: mode,
          quality: "720p",
          providerId
        }, providers);
        const resolved = await resolver.resolve(input, "deployment-probe");
        const stream = await probeDirectMedia(resolved.stream.url, resolved.stream.pageUrl, input,
          { signal: AbortSignal.timeout(10_000), mediaHosts: config.mediaHosts, maxRedirects: config.maxRedirects });
        if (stream.audio !== mode || stream.kind !== resolved.stream.kind) throw new Error("stream mismatch");
        const check = {
          case: testCase.label,
          episode: testCase.episode,
          audio: mode,
          elapsedMs: Date.now() - start,
          kind: stream.kind,
          host: new URL(stream.url).hostname,
          subtitles: resolved.stream.subtitles.length
        };
        checks.push({ providerId, ...check });
        console.log(JSON.stringify({ providerId, ...check, outcome: "OK" }));
      } catch (error) {
        console.log(JSON.stringify({
          providerId,
          case: testCase.label,
          episode: testCase.episode,
          audio: mode,
          elapsedMs: Date.now() - start,
          outcome: error.code || "FAILED"
        }));
      }
    }
  }
}

const registry = verifiedRegistry(checks, cases);
if (process.argv.includes("--write")) await writeRegistry(new URL("../src/provider-status.json", import.meta.url), registry);
