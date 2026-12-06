import { AppError } from "../errors.js";
import { TtlCache } from "../cache.js";
import { fetchJson, fetchText, safeFetch } from "../http.js";
import { USER_AGENT, requestTitles, titleScore } from "./common.js";

export const HTML_ACCEPT = "text/html,application/xhtml+xml,application/xml;q=0.9,*/*;q=0.8";
export const JSON_ACCEPT = "application/json, text/plain, */*";
export const noStream = () => new AppError("NO_STREAM", "No compatible direct media stream was found", 502, true);
export const notFound = () => new AppError("EPISODE_NOT_FOUND", "The requested episode or audio was not found", 404, false);

export function decodeEntities(value) {
  return String(value ?? "").replace(/&(?:amp|quot|apos|lt|gt|nbsp);|&#(?:x[\da-f]+|\d+);/gi, (entity) => {
    const names = { "&amp;": "&", "&quot;": '"', "&apos;": "'", "&lt;": "<", "&gt;": ">", "&nbsp;": " " };
    if (names[entity.toLowerCase()]) return names[entity.toLowerCase()];
    const n = entity[2].toLowerCase() === "x" ? parseInt(entity.slice(3), 16) : parseInt(entity.slice(2), 10);
    return n > 0 && n <= 0x10ffff ? String.fromCodePoint(n) : "";
  });
}

export function attributes(raw) {
  return Object.fromEntries([...String(raw).matchAll(/([a-z_:][-a-z\d_:.]*)\s*=\s*(?:"([^"]*)"|'([^']*)')/gi)]
    .map((m) => [m[1].toLowerCase(), decodeEntities(m[2] ?? m[3])]));
}

export const stripTags = (html) => decodeEntities(String(html).replace(/<[^>]*>/g, " ")).replace(/\s+/g, " ").trim();
export const absoluteUrl = (value, base) => new URL(decodeEntities(String(value).replace(/\\\//g, "/").replace(/\\u0026/gi, "&")), base).toString();
export const safeSlug = (value) => /^[a-z\d_-]{1,250}$/i.test(String(value));
export const audioOf = (value) => /\b(?:dub(?:bed)?|english|en(?:-us)?|eng)\b/i.test(value) ? "dub" : /\b(?:sub(?:bed)?|softsub|japanese|ja(?:-jp)?|jpn)\b/i.test(value) ? "sub" : null;

export function fixedHeaders(referer, extra = {}) {
  return { "User-Agent": USER_AGENT, Accept: "*/*", "Accept-Language": "en-US,en;q=0.9", Referer: referer, Origin: new URL(referer).origin, ...extra };
}

export function createClient({ fetchImpl = fetch, resolveDns = true, userAgent = USER_AGENT } = {}, hosts, referer) {
  const options = (signal, more = {}) => ({
    allowedHosts: hosts, fetchImpl, resolveDns, signal, maxBody: 2 * 1024 * 1024, maxRedirects: 3,
    ...more, headers: fixedHeaders(more.referer || referer, { "User-Agent": userAgent, ...more.headers }),
  });
  return {
    text: (url, signal, more) => fetchText(url, options(signal, more)),
    json: (url, signal, more) => fetchJson(url, options(signal, { headers: { Accept: JSON_ACCEPT }, ...more })),
    raw: (url, signal, more) => safeFetch(url, options(signal, more)),
    post: (url, body, signal, more = {}) => fetchJson(url, options(signal, {
      ...more, method: "POST", body: JSON.stringify(body), headers: { Accept: JSON_ACCEPT, "Content-Type": "application/json", ...more.headers },
    })),
  };
}

// Cache catalogue metadata only, never signed streams, sessions or media URLs.
export function seriesMatcher(search) {
  const cache = new TtlCache(300);
  return async (input, signal) => {
    const key = JSON.stringify(input.anime);
    const cached = cache.get(key);
    if (cached) return cached;
    const titles = requestTitles(input);
    const candidates = new Map();
    let lastError;
    for (const query of titles.slice(0, 3)) {
      signal?.throwIfAborted();
      try {
        for (const item of await search(query, signal)) {
          let score = titleScore(titles, item.titles || []);
          if (input.anime.malId && item.malId && input.anime.malId !== item.malId) continue;
          if (input.anime.anilistId && item.anilistId && input.anime.anilistId !== item.anilistId) continue;
          if (input.anime.malId && item.malId === input.anime.malId || input.anime.anilistId && item.anilistId === input.anime.anilistId) score = 2;
          if (input.anime.year && item.year) score += input.anime.year === item.year ? 0.06 : -0.15;
          const current = { ...item, score };
          const id = String(item.id ?? item.slug ?? item.malId);
          if (!candidates.has(id) || score > candidates.get(id).score) candidates.set(id, current);
        }
      } catch (error) { lastError = error; }
      if ([...candidates.values()].some((item) => item.score >= 0.99)) break;
    }
    const ranked = [...candidates.values()].filter((item) => item.score >= 0.78).sort((a, b) => b.score - a.score);
    if (!ranked.length) throw lastError || notFound();
    if (ranked[1] && ranked[0].score < 0.99 && ranked[0].score - ranked[1].score < 0.05) throw noStream();
    return cache.set(key, ranked[0], 5 * 60_000);
  };
}

export function sourceItems(payload) {
  const raw = payload?.sources ?? payload;
  const items = Array.isArray(raw) ? raw : [raw];
  return items.flatMap((item) => {
    if (typeof item === "string") return item.trim() ? [{ url: item.trim() }] : [];
    if (!item || typeof item !== "object") return [];
    const url = item.file || item.url || item.src;
    return typeof url === "string" && url.trim() ? [{ ...item, url: url.trim() }] : [];
  });
}

export function trackItems(tracks, base) {
  return (Array.isArray(tracks) ? tracks : []).flatMap((track) => {
    if (!track || track.kind && !/^(?:captions|subtitles)$/i.test(track.kind)) return [];
    const value = track.file || track.src || track.url;
    if (typeof value !== "string" || /^(?:data|javascript|blob):/i.test(value)) return [];
    try {
      return [{ url: absoluteUrl(value, base), label: String(track.label || track.title || track.language || "Subtitle"), language: String(track.srclang || track.lang || track.language || "und"), isDefault: Boolean(track.default), format: /\.ass(?:\?|$)/i.test(value) ? "ass" : "vtt" }];
    } catch { return []; }
  });
}
