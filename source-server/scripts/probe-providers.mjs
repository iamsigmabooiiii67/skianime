import { writeFile } from "node:fs/promises";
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
    anime: { titles: ["Demon Slayer: Kimetsu no Yaiba", "Kimetsu no Yaiba"], anilistId: 38000, malId: 38000, year: 2019, format: "TV" },
    episode: 1
  }
];
const status = Object.fromEntries(Object.entries(candidateAudio).map(([id, audio]) => [id, { audio }]));
const providers = createProviders({ providerStatus: status });
const config = loadConfig();
config.providerHosts = new Set([...providers.values()].flatMap((provider) => [...provider.siteHosts]));
const resolver = createResolver({ config, providers });
const result = { checkedAt: new Date().toISOString(), providers: {} };
const verified = new Map(Object.keys(candidateAudio).map((id) => [id, new Set()]));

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
        if (stream.audio !== mode) throw new Error("audio mismatch");
        verified.get(providerId).add(mode);
        const check = {
          case: testCase.label,
          episode: testCase.episode,
          audio: mode,
          elapsedMs: Date.now() - start,
          kind: stream.kind,
          host: new URL(stream.url).hostname,
          subtitles: resolved.stream.subtitles.length
        };
        (result.providers[providerId] ||= { audio: [], checks: [] }).checks.push(check);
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

for (const [providerId, modes] of verified) {
  if (modes.size && result.providers[providerId]) {
    result.providers[providerId].audio = [...modes];
  } else {
    delete result.providers[providerId];
  }
}
if (Object.keys(result.providers).length < 2) throw new Error("At least two verified providers are required for deployment");
if (process.argv.includes("--write")) await writeFile(new URL("../src/provider-status.json", import.meta.url), JSON.stringify(result, null, 2) + "\n");
