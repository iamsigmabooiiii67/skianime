import { AppError } from "../errors.js";
import { TtlCache } from "../cache.js";
import { fetchJson, fetchText, safeFetch, readResponseBody } from "../http.js";
import { USER_AGENT, expiresAtFromUrl, qualityListFromHls, requestTitles, selectHlsVariant, titleScore } from "./common.js";

const BASE = "https://anizone.to";
const SITE_HOSTS = new Set(["anizone.to"]);

function htmlDecode(value) {
  return String(value || "")
    .replace(/&quot;/g, '"').replace(/&#39;|&apos;/g, "'")
    .replace(/&amp;/g, "&").replace(/&lt;/g, "<").replace(/&gt;/g, ">");
}

function decodeJsonArgument(raw) {
  if (!raw) return null;
  const marker = "\x01U\x01";
  let value = htmlDecode(raw).replace(/\\\\u([0-9a-fA-F]{4})/g, `${marker}$1`);
  value = value.replace(/\\u([0-9a-fA-F]{4})/g, (_, hex) => String.fromCharCode(parseInt(hex, 16)));
  value = value.replace(/\x01U\x01([0-9a-fA-F]{4})/g, "\\u$1");
  try {
    return JSON.parse(value);
  } catch {
    return null;
  }
}

function jsonArgument(html, name) {
  const escaped = name.replace(/[.*+?^${}()|[\]\\]/g, "\\$&");
  return decodeJsonArgument(String(html).match(new RegExp(`${escaped}\\s*:\\s*JSON\\.parse\\('((?:[^'\\\\]|\\\\.)*)'\\)`, "i"))?.[1]);
}

function playerData(html) {
  const raw = String(html).match(/vidstackPlayer\s*\(\s*JSON\.parse\('((?:[^'\\]|\\.)*)'\)\s*\)/i)?.[1];
  return decodeJsonArgument(raw);
}

function audioKind(value) {
  const normalized = String(value || "").toLowerCase().replace(/_/g, "-");
  if (/\b(?:english|eng|dub(?:bed)?)\b|(?:^|[^a-z])en(?:-[a-z]{2,8})?(?:$|[^a-z])/.test(normalized)) return "dub";
  if (/\b(?:japanese|jpn|original|sub(?:bed)?)\b|(?:^|[^a-z])ja(?:-[a-z]{2,8})?(?:$|[^a-z])/.test(normalized)) return "sub";
  return null;
}

export function hlsAudioKind(text) {
  const lines = String(text).split(/\r?\n/);
  const groups = new Map();
  for (const line of lines) {
    if (!/^#EXT-X-MEDIA:/i.test(line) || !/\bTYPE=AUDIO\b/i.test(line)) continue;
    const attributes = Object.fromEntries([...line.matchAll(/([A-Z-]+)=(?:"([^"]*)"|([^,]*))/gi)]
      .map((match) => [match[1].toUpperCase(), (match[2] ?? match[3] ?? "").trim()]));
    const group = attributes["GROUP-ID"];
    if (!group) continue;
    const tracks = groups.get(group) || [];
    tracks.push({
      kind: audioKind(`${attributes.LANGUAGE || ""} ${attributes.NAME || ""}`),
      isDefault: attributes.DEFAULT?.toUpperCase() === "YES",
    });
    groups.set(group, tracks);
  }

  const selectedGroups = new Set(lines
    .filter((line) => /^#EXT-X-STREAM-INF:/i.test(line))
    .flatMap((line) => [...line.matchAll(/(?:^|,)AUDIO="([^"]+)"/gi)].map((match) => match[1])));
  if (!selectedGroups.size) return null;
  let detected = null;
  for (const group of selectedGroups) {
    const tracks = groups.get(group);
    if (!tracks?.length) return "unknown";
    const defaults = tracks.filter((track) => track.isDefault);
    const selected = defaults.length ? defaults : tracks.length === 1 ? tracks : [];
    if (!selected.length || selected.some((track) => !track.kind) || new Set(selected.map((track) => track.kind)).size !== 1) return "unknown";
    const current = selected[0].kind;
    if (detected && detected !== current) return "unknown";
    detected = current;
  }
  return detected;
}

function normalizeUrl(value) {
  return String(value || "").replace(/\\+\//g, "/");
}

function candidateItems(html) {
  const items = jsonArgument(html, "items");
  if (!Array.isArray(items)) return [];
  return items.map((item) => ({
    slug: String(item?.slug || ""),
    title: String(item?.main_title || Object.values(item?.title_list || {})[0] || ""),
    titles: [item?.main_title, ...Object.values(item?.title_list || {})].filter(Boolean),
    type: String(item?.type || "").toLowerCase(),
    year: Number(item?.start_year) || null,
  })).filter((item) => /^[a-z0-9-]+$/i.test(item.slug) && item.title);
}

function episodeNumber(item) {
  const fromSlug = Number(item?.slug);
  if (Number.isInteger(fromSlug) && fromSlug > 0) return fromSlug;
  const fromUrl = normalizeUrl(item?.url).match(/\/(\d+)\/?$/)?.[1];
  const value = Number(fromUrl);
  return Number.isInteger(value) && value > 0 ? value : null;
}

function parseEpisodes(items) {
  const seen = new Set();
  return items.map((item) => {
    const number = episodeNumber(item);
    if (!number || seen.has(number)) return null;
    seen.add(number);
    return {
      number,
      sourceNumber: number,
      title: Object.values(item?.title_list || {})[0] || `Episode ${number}`,
    };
  }).filter(Boolean).sort((a, b) => a.number - b.number);
}

function snapshot(html) {
  return String(html).match(/wire:snapshot="([^"]+)"/i)?.[1]?.replaceAll("&quot;", '"') || "";
}

function csrf(html) {
  return String(html).match(/csrf-token"\s+content="([^"]+)"/i)?.[1] || "";
}

function hasMore(html) {
  return /hasMore\s*:\s*true/i.test(String(html));
}

function cursor(html) {
  return String(html).match(/nextCursor\s*:\s*'([^']+)'/i)?.[1] || null;
}

export function createAniZoneAdapter({ fetchImpl = fetch } = {}) {
  const searchCache = new TtlCache(300);
  const seriesCache = new TtlCache(300);
  const episodeCache = new TtlCache(300);

  const provider = {
    id: "anizone",
    name: "AniZone",
    audio: ["sub"],
    languages: ["all"],
    implemented: true,
    siteHosts: SITE_HOSTS,
    async fetchPage(path, signal) {
      return fetchText(`${BASE}${path}`, {
        allowedHosts: SITE_HOSTS,
        signal,
        fetchImpl,
        maxBody: 1_500_000,
        headers: {
          "User-Agent": USER_AGENT,
          "Accept": "text/html,application/xhtml+xml,application/xml;q=0.9,*/*;q=0.8",
          "Accept-Language": "en-US,en;q=0.9",
          Referer: `${BASE}/`,
        },
        resolveDns: true,
      });
    },
    async search(query, signal) {
      const key = query.toLowerCase();
      const cached = searchCache.get(key);
      if (cached) return cached;
      const result = await provider.fetchPage(`/anime?search=${encodeURIComponent(query)}&sort=title-asc`, signal);
      const items = candidateItems(result.text);
      return searchCache.set(key, items, 5 * 60_000);
    },
    async resolveSeries(request, signal) {
      const key = requestTitles(request).map((value) => value.toLowerCase()).sort().join("|");
      const cached = seriesCache.get(key);
      if (cached) return cached;
      const queries = requestTitles(request).slice(0, 3);
      let lastError;
      const results = await Promise.all(queries.map((query) => provider.search(query, signal).catch((error) => { lastError = error; return []; })));
      const candidates = new Map();
      for (const result of results) for (const candidate of result) candidates.set(candidate.slug, candidate);
      const format = String(request.anime.format || "").toLowerCase();
      const year = Number(request.anime.year) || 0;
      const ranked = [...candidates.values()].map((candidate) => {
        let score = titleScore(requestTitles(request), candidate.titles);
        if (year && candidate.year === year) score += 0.08;
        if (format && candidate.type && candidate.type.includes(format)) score += 0.08;
        return { ...candidate, score };
      }).filter((candidate) => candidate.score >= 0.72).sort((a, b) => b.score - a.score);
      if (!ranked[0]) throw lastError || new AppError("EPISODE_NOT_FOUND", "The episode was not found", 404, false);
      if (ranked[1] && ranked[0].score - ranked[1].score < 0.04 && ranked[0].score < 0.95) {
        throw new AppError("NO_STREAM", "No compatible stream was found", 502, true);
      }
      return seriesCache.set(key, ranked[0], 10 * 60_000);
    },
    async fetchEpisodes(series, signal) {
      const cached = episodeCache.get(series.slug);
      if (cached) return cached;
      const first = await provider.fetchPage(`/anime/${encodeURIComponent(series.slug)}`, signal);
      let state = {
        items: jsonArgument(first.text, "items") || [],
        snapshot: snapshot(first.text),
        cursor: cursor(first.text),
        hasMore: hasMore(first.text),
        csrf: csrf(first.text),
      };
      const items = [...state.items];
      let pages = 0;
      while (state.hasMore && state.cursor && pages++ < 10) {
        const response = await safeFetch(`${BASE}/livewire/update`, {
          allowedHosts: SITE_HOSTS,
          fetchImpl,
          signal,
          method: "POST",
          maxBody: 1_500_000,
          resolveDns: true,
          headers: {
            "User-Agent": USER_AGENT,
            Accept: "application/json, text/plain, */*",
            "Content-Type": "application/json",
            "X-Livewire": "",
            "X-CSRF-TOKEN": state.csrf,
            Origin: BASE,
            Referer: `${BASE}/anime/${encodeURIComponent(series.slug)}`,
          },
          body: JSON.stringify({
            components: [{
              snapshot: state.snapshot,
              updates: {},
              calls: [{ path: "", method: "loadPage", params: [state.cursor] }],
            }],
          }),
        });
        const body = await readResponseBody(response.response, 1_500_000);
        if (!response.response.ok) break;
        let payload;
        try { payload = JSON.parse(body.toString("utf8")); } catch { break; }
        const component = payload?.components?.[0];
        const dispatch = component?.effects?.dispatches?.find((item) => item?.name === "items-loaded");
        if (!component?.snapshot || !Array.isArray(dispatch?.params?.items)) break;
        items.push(...dispatch.params.items);
        const previous = state.cursor;
        state = {
          ...state,
          items: dispatch.params.items,
          snapshot: component.snapshot,
          cursor: dispatch.params.nextCursor || null,
          hasMore: Boolean(dispatch.params.hasMore) && dispatch.params.nextCursor !== previous,
        };
      }
      const episodes = parseEpisodes(items);
      if (!episodes.length) throw new AppError("EPISODE_NOT_FOUND", "The episode was not found", 404, false);
      return episodeCache.set(series.slug, episodes, 2 * 60_000);
    },
    async resolve(input, { signal, mediaHosts, maxRedirects = 3, validateMediaUrl }) {
      if (input.audio !== "sub") throw new AppError("NO_STREAM", "No compatible stream was found", 502, true);
      const series = await provider.resolveSeries(input, signal);
      const episode = { sourceNumber: input.episode };
      const page = await provider.fetchPage(`/anime/${encodeURIComponent(series.slug)}/${episode.sourceNumber}`, signal);
      if (page.url.pathname !== `/anime/${encodeURIComponent(series.slug)}/${episode.sourceNumber}`) {
        throw new AppError("EPISODE_NOT_FOUND", "The episode was not found", 404, false);
      }
      const player = playerData(page.text);
      if (!player?.src) throw new AppError("NO_STREAM", "No compatible stream was found", 502, true);
      const playerAudio = audioKind(`${player.audio || ""} ${player.audioLanguage || ""} ${player.language || ""} ${player.server || ""}`);
      if (playerAudio === "dub") throw new AppError("NO_STREAM", "No compatible stream was found", 502, true);
      const streamUrl = normalizeUrl(player.src);
      const stream = await validateMediaUrl(streamUrl, mediaHosts, { maxRedirects, signal, fetchImpl });
      const streamPath = stream.pathname.toLowerCase();
      const kind = streamPath.endsWith(".m3u8") ? "hls" : /\.(?:mp4|m4v|webm)$/.test(streamPath) ? "progressive" : null;
      if (!kind) throw new AppError("NO_STREAM", "No compatible stream was found", 502, true);
      const subtitles = [];
      for (const item of Array.isArray(player.subtitles) ? player.subtitles : []) {
        if (!item?.file) continue;
        try {
          const subtitleUrl = await validateMediaUrl(normalizeUrl(item.file), mediaHosts, { maxRedirects, signal, fetchImpl });
          subtitles.push({
            url: subtitleUrl.toString(),
            label: String(item.title || item.language || "").trim() || "Subtitle",
            language: String(item.language || "").trim() || "und",
            isDefault: Boolean(item.default),
            format: String(item.format || "vtt").toLowerCase() === "ass" ? "ass" : "vtt",
          });
        } catch {
          // A missing subtitle must not turn a playable stream into a failure.
        }
      }
      let qualities = [];
      if (kind === "hls") {
        try {
          const manifest = await fetchText(stream, {
            allowedHosts: mediaHosts,
            signal,
            fetchImpl,
            maxBody: 512 * 1024,
            maxRedirects,
            headers: { "User-Agent": USER_AGENT, Referer: `${BASE}/` },
          });
          qualities = qualityListFromHls(manifest.text);
          const sourceAudio = hlsAudioKind(manifest.text);
          if (sourceAudio && sourceAudio !== "sub") {
            throw new AppError("NO_STREAM", "No compatible stream was found", 502, true);
          }
          const variant = selectHlsVariant(manifest.text, manifest.url, input.quality);
          if (variant) {
            const variantUrl = await validateMediaUrl(variant.url, mediaHosts, { maxRedirects, signal, fetchImpl });
            stream.href = variantUrl.href;
          }
        } catch (error) {
          if (error instanceof AppError && error.code === "NO_STREAM") throw error;
          // Quality metadata is optional; do not fetch media segments.
        }
      }
      return {
        provider: { id: provider.id, name: provider.name },
        stream: {
          url: stream.toString(),
          pageUrl: `${BASE}/anime/${series.slug}/${episode.sourceNumber}`,
          kind,
          audio: "sub",
          qualities,
          subtitles,
          expiresAt: expiresAtFromUrl(stream),
        },
      };
    },
  };
  return provider;
}
