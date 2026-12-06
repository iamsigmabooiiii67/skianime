import { AppError } from "../errors.js";
import { TtlCache } from "../cache.js";
import { fetchJson, fetchText } from "../http.js";
import { USER_AGENT, expiresAtFromUrl, qualityListFromHls, requestTitles, selectHlsVariant, titleScore } from "./common.js";

const SITE = "https://www.animeonsen.xyz";
const SITE_HOSTS = new Set(["www.animeonsen.xyz"]);
const SEARCH_HOSTS = new Set(["search.animeonsen.xyz"]);
const API_HOSTS = new Set(["api.animeonsen.xyz"]);
const ALL_HOSTS = new Set([...SITE_HOSTS, ...SEARCH_HOSTS, ...API_HOSTS]);

function responseCookie(response) {
  const value = typeof response.headers.getSetCookie === "function"
    ? response.headers.getSetCookie().join("; ")
    : response.headers.get("set-cookie") || "";
  return value.match(/(?:^|;\s*)ao\.session=([^;]+)/)?.[1] || "";
}

function decodeSession(cookie) {
  try {
    const decoded = Buffer.from(decodeURIComponent(cookie), "base64").toString("utf8");
    const token = [...decoded].map((character) => String.fromCharCode(character.charCodeAt(0) + 1)).join("");
    if (/^[\x20-\x7e]+$/.test(token)) return token;
  } catch {
    // Invalid upstream session.
  }
  throw new AppError("PROVIDER_FAILURE", "AnimeOnsen authentication failed", 502, true);
}

function meta(html, name) {
  for (const tag of String(html).matchAll(/<meta\b[^>]*>/gi)) {
    if (new RegExp(`name=["']${name}["']`, "i").test(tag[0])) {
      return tag[0].match(/content=["']([^"']*)["']/i)?.[1] || "";
    }
  }
  return "";
}

export function createAnimeOnsenAdapter({ fetchImpl = fetch } = {}) {
  const searchCache = new TtlCache(300);
  const seriesCache = new TtlCache(300);
  const episodeCache = new TtlCache(300);
  let session;
  let sessionPromise;

  const provider = {
    id: "animeonsen",
    name: "AnimeOnsen",
    audio: ["sub"],
    languages: ["all"],
    implemented: false,
    siteHosts: SITE_HOSTS,
    async getSession(signal) {
      if (session && session.expiresAt > Date.now()) return session;
      if (!sessionPromise) {
        sessionPromise = fetchText(`${SITE}/`, {
          allowedHosts: SITE_HOSTS,
          signal,
          fetchImpl,
          resolveDns: true,
          maxBody: 512 * 1024,
          headers: {
            "User-Agent": USER_AGENT,
            Accept: "text/html,application/xhtml+xml,application/xml;q=0.9,*/*;q=0.8",
            "Accept-Language": "en-US,en;q=0.9",
          },
        }).then(({ text, response }) => {
          const cookie = responseCookie(response);
          const apiOrigin = new URL(meta(text, "ao-api-origin"));
          const searchOrigin = new URL(meta(text, "ao-search-origin"));
          const searchToken = meta(text, "ao-search-token");
          if (!cookie || apiOrigin.origin !== "https://api.animeonsen.xyz" || searchOrigin.origin !== "https://search.animeonsen.xyz" || !searchToken) {
            throw new AppError("PROVIDER_FAILURE", "AnimeOnsen session bootstrap failed", 502, true);
          }
          session = {
            token: decodeSession(cookie),
            apiOrigin: apiOrigin.origin,
            searchOrigin: searchOrigin.origin,
            searchToken,
            expiresAt: Date.now() + 4 * 60_000,
          };
          return session;
        }).finally(() => { sessionPromise = null; });
      }
      return sessionPromise;
    },
    async api(path, signal) {
      const current = await provider.getSession(signal);
      const result = await fetchJson(`${current.apiOrigin}${path}`, {
        allowedHosts: API_HOSTS,
        signal,
        fetchImpl,
        resolveDns: true,
        maxBody: 1_500_000,
        headers: {
          "User-Agent": USER_AGENT,
          Accept: "application/json, text/plain, */*",
          Authorization: `Bearer ${current.token}`,
          Origin: SITE,
          Referer: `${SITE}/`,
        },
      });
      return result.value;
    },
    async search(query, signal) {
      const current = await provider.getSession(signal);
      const key = query.toLowerCase();
      const cached = searchCache.get(key);
      if (cached) return cached;
      const result = await fetchJson(`${current.searchOrigin}/multi-search`, {
        allowedHosts: SEARCH_HOSTS,
        signal,
        fetchImpl,
        resolveDns: true,
        method: "POST",
        maxBody: 512 * 1024,
        headers: {
          "User-Agent": USER_AGENT,
          Accept: "application/json",
          "Content-Type": "application/json",
          Authorization: `Bearer ${current.searchToken}`,
          Origin: SITE,
          Referer: `${SITE}/`,
        },
        body: JSON.stringify({ queries: [{ indexUid: "content", q: query, limit: 20 }] }),
      });
      const hits = Array.isArray(result.value?.results?.[0]?.hits)
        ? result.value.results[0].hits
        : Array.isArray(result.value?.hits) ? result.value.hits : [];
      return searchCache.set(key, hits, 5 * 60_000);
    },
    async resolveSeries(request, signal) {
      const key = requestTitles(request).map((value) => value.toLowerCase()).sort().join("|");
      const cached = seriesCache.get(key);
      if (cached) return cached;
      const results = await Promise.all(requestTitles(request).slice(0, 3).map((query) => provider.search(query, signal).catch(() => [])));
      const candidates = new Map();
      for (const result of results) for (const item of result) if (item?.content_id) candidates.set(item.content_id, item);
      const ranked = [...candidates.values()].map((candidate) => ({
        contentId: String(candidate.content_id),
        title: candidate.content_title_en || candidate.content_title || candidate.content_title_jp || "",
        titles: [candidate.content_title_en, candidate.content_title, candidate.content_title_jp].filter(Boolean),
        score: titleScore(requestTitles(request), [candidate.content_title_en, candidate.content_title, candidate.content_title_jp].filter(Boolean)),
      })).filter((candidate) => candidate.score >= 0.72).sort((a, b) => b.score - a.score);
      if (!ranked[0]) throw new AppError("EPISODE_NOT_FOUND", "The episode was not found", 404, false);
      return seriesCache.set(key, ranked[0], 10 * 60_000);
    },
    async fetchEpisodes(series, signal) {
      const cached = episodeCache.get(series.contentId);
      if (cached) return cached;
      const data = await provider.api(`/v4/content/${encodeURIComponent(series.contentId)}/episodes`, signal);
      const episodes = Object.entries(data || {}).map(([sourceNumber, item]) => ({
        number: Number(sourceNumber),
        sourceNumber,
        title: item?.contentTitle_episode_en || item?.contentTitle_episode_jp || `Episode ${sourceNumber}`,
      })).filter((item) => Number.isInteger(item.number) && item.number > 0).sort((a, b) => a.number - b.number);
      if (!episodes.length) throw new AppError("EPISODE_NOT_FOUND", "The episode was not found", 404, false);
      return episodeCache.set(series.contentId, episodes, 2 * 60_000);
    },
    async resolve(input, { signal, mediaHosts, maxRedirects = 3, validateMediaUrl }) {
      if (input.audio !== "sub") throw new AppError("NO_STREAM", "No compatible stream was found", 502, true);
      const series = await provider.resolveSeries(input, signal);
      const episodes = await provider.fetchEpisodes(series, signal);
      const episode = episodes.find((item) => item.number === input.episode);
      if (!episode) throw new AppError("EPISODE_NOT_FOUND", "The episode was not found", 404, false);
      const video = await provider.api(`/v4/content/${encodeURIComponent(series.contentId)}/video/${encodeURIComponent(episode.sourceNumber)}`, signal);
      const rawStream = video?.uri?.stream;
      if (!rawStream) throw new AppError("NO_STREAM", "No compatible stream was found", 502, true);
      const stream = await validateMediaUrl(rawStream, mediaHosts, { maxRedirects, signal, fetchImpl });
      const pathname = stream.pathname.toLowerCase();
      if (pathname.endsWith(".mpd") || pathname.includes("dash")) {
        throw new AppError("NO_STREAM", "No compatible stream was found", 502, true);
      }
      const kind = pathname.endsWith(".m3u8") ? "hls" : /\.(?:mp4|m4v|webm)$/.test(pathname) ? "progressive" : null;
      if (!kind) throw new AppError("NO_STREAM", "No compatible stream was found", 502, true);
      let qualities = [];
      if (kind === "hls") {
        const manifest = await fetchText(stream, {
          allowedHosts: mediaHosts,
          signal,
          fetchImpl,
          maxRedirects,
          maxBody: 512 * 1024,
          headers: { "User-Agent": USER_AGENT, Referer: `${SITE}/` },
          resolveDns: true,
        });
        qualities = qualityListFromHls(manifest.text);
        const variant = selectHlsVariant(manifest.text, manifest.url, input.quality);
        if (variant) stream.href = (await validateMediaUrl(variant.url, mediaHosts, { maxRedirects, signal, fetchImpl })).href;
      }
      const subtitles = [];
      for (const [language, rawUrl] of Object.entries(video?.uri?.subtitles || {})) {
        try {
          const subtitle = await validateMediaUrl(rawUrl, mediaHosts, { maxRedirects, signal, fetchImpl });
          subtitles.push({ url: subtitle.toString(), label: video?.metadata?.subtitles?.[language] || language, language, isDefault: language === "en-US", format: "vtt" });
        } catch {
          // Subtitle failure is non-fatal.
        }
      }
      return {
        provider: { id: provider.id, name: provider.name },
        stream: {
          url: stream.toString(),
          pageUrl: `${SITE}/watch/${series.contentId}?episode=${episode.sourceNumber}`,
          kind,
          audio: "sub",
          qualities,
          subtitles,
          expiresAt: expiresAtFromUrl(stream),
        },
      };
    },
    async headersFor(url) {
      const current = await provider.getSession();
      if (new URL(url).hostname === "api.animeonsen.xyz" && /^\/v4\/subtitles\/[a-zA-Z0-9_-]{1,64}\/[a-zA-Z0-9-]{1,24}\/[0-9]{1,6}$/.test(new URL(url).pathname)) {
        return { Authorization: `Bearer ${current.token}` };
      }
      return {};
    },
  };
  // Exposed only to the relay; never serialized into API responses.
  provider.mediaHosts = ALL_HOSTS;
  return provider;
}
