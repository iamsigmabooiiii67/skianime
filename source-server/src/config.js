import { AppError } from "./errors.js";

const csv = (value) => String(value || "")
  .split(",")
  .map((item) => item.trim().toLowerCase())
  .filter(Boolean);

export const PROVIDERS = Object.freeze([
  {
    id: "anizone",
    name: "AniZone",
    audio: ["sub"],
    languages: ["all"],
    implemented: true,
    siteHosts: ["anizone.to"],
    baseUrl: "https://anizone.to",
  },
  { id: "animeonsen", name: "AnimeOnsen", audio: ["sub"], languages: ["all"], implemented: true, siteHosts: ["www.animeonsen.xyz"] },
  { id: "anilight", name: "AniLight", audio: ["sub", "dub"], languages: ["all"], implemented: true, siteHosts: ["anilight.live", "api.anilight.live"] },
  { id: "anikoto", name: "Anikoto", audio: ["sub", "dub"], languages: ["all"], implemented: true, siteHosts: ["anikoto.cz"] },
  { id: "anicrush", name: "AniCrush", audio: ["sub", "dub"], languages: ["all"], implemented: true, siteHosts: ["anicrush.su"] },
  { id: "kickassanime", name: "KickAssAnime", audio: ["sub", "dub"], languages: ["all"], implemented: true, siteHosts: ["kaa.lt"] },
  { id: "anv", name: "ANV", audio: ["sub", "dub"], languages: ["all"], implemented: true, siteHosts: ["anv.to"] },
  { id: "123anime", name: "123Anime", audio: ["sub", "dub"], languages: ["all"], implemented: true, siteHosts: ["123animehub.cc"] },
]);

const providerHosts = PROVIDERS.flatMap((provider) => provider.siteHosts);
const defaultMediaHosts = [
  "anizone.to",
  "www.anizone.to",
  "api.anilight.live",
  "media.satella.buzz",
  "seiryuu.vid-cdn.xyz",
  "fetch.nexabloom.top",
  "hls.krussdomi.com",
  "anv.to",
  "eu-cdn1.dragonbyte.cc",
  // Exact leaf hosts observed in reviewed MegaPlay and KAA manifests.
  "2dp56.cryptohub.living",
  "7ny0k.pixelnode.best",
  "7odv9.cryptohub.surf",
  "g3cbg.veloxcdn.store",
  "qg1ed.veloxcdn.casa",
  "st1.advancedairesearchlab.xyz",
  "st1.habibikun.xyz",
  "st1.babybayw.xyz",
  "st1.narutokun.xyz",
  "strm12.uqload.vc",
  "ugc-cdn-caching-n3lgdxvzdvjqlwzozw.cloudwindow-route.com",
  "ugc-cdn-caching-n3ffkzlaf13ugpfjz3.cloudwindow-route.com",
  "strm1.uqload.vc",
];

export function loadConfig(env = process.env) {
  const token = String(env.SOURCE_PROXY_TOKEN || "").trim();
  const deviceKeyHashes = new Set(csv(env.SOURCE_DEVICE_KEY_HASHES));
  if ([...deviceKeyHashes].some(value => !/^[a-f0-9]{64}$/.test(value))) {
    throw new AppError("CONFIGURATION_ERROR", "Device access requires SHA-256 digests", 500, false);
  }
  const animeOnsen = {
    clientId: env.ANIMEONSEN_CLIENT_ID?.trim(),
    clientSecret: env.ANIMEONSEN_CLIENT_SECRET?.trim(),
    searchToken: env.ANIMEONSEN_SEARCH_TOKEN?.trim(),
  };
  const port = Number(env.PORT) || 4124;
  const publicBaseUrl = String(env.PUBLIC_BASE_URL || "").trim().replace(/\/$/, "");
  const mediaHosts = [...new Set([
    ...defaultMediaHosts,
    ...csv(env.MEDIA_HOST_ALLOWLIST),
  ])];

  if (publicBaseUrl) {
    let parsed;
    try {
      parsed = new URL(publicBaseUrl);
    } catch {
      throw new AppError("CONFIGURATION_ERROR", "PUBLIC_BASE_URL must be a valid HTTPS URL", 500, false);
    }
    if (parsed.protocol !== "https:" || parsed.username || parsed.password || parsed.port || parsed.pathname !== "/" || parsed.search || parsed.hash) {
      throw new AppError("CONFIGURATION_ERROR", "PUBLIC_BASE_URL must be an HTTPS origin", 500, false);
    }
  }

  return {
    token,
    deviceKeyHashes,
    configured: Boolean(token),
    animeOnsen,
    requiredUserAgent: String(env.REQUIRED_USER_AGENT || "ski-animeapp/1.1").trim(),
    trustProxy: String(env.TRUST_PROXY || "").toLowerCase() === "true",
    host: env.HOST || "127.0.0.1",
    port,
    publicBaseUrl,
    mediaHosts: new Set(mediaHosts),
    providerHosts: new Set(providerHosts),
    allowCorsOrigin: String(env.CORS_ORIGIN || "").trim(),
    requestBodyLimit: Math.min(Number(env.REQUEST_BODY_LIMIT) || 64 * 1024, 256 * 1024),
    playlistLimit: Math.min(Number(env.PLAYLIST_LIMIT) || 2 * 1024 * 1024, 4 * 1024 * 1024),
    maxMediaBytes: Math.min(Number(env.MAX_MEDIA_BYTES) || 20 * 1024 * 1024 * 1024, 100 * 1024 * 1024 * 1024),
    providerDeadlineMs: Math.min(Number(env.PROVIDER_DEADLINE_MS) || 7_000, 7_000),
    resolveDeadlineMs: Math.min(Number(env.RESOLVE_DEADLINE_MS) || 15_000, 15_000),
    maxRedirects: Math.min(Number(env.MAX_REDIRECTS) || 3, 5),
  };
}

export function publicProvider(provider) {
  return {
    id: provider.id,
    name: provider.name,
    audio: provider.audio,
    languages: provider.languages,
    implemented: provider.implemented,
  };
}
