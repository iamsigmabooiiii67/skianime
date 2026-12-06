import { createClient, seriesMatcher, sourceItems, trackItems, absoluteUrl, noStream, notFound } from "./support.js";
import { qualityNumber } from "./common.js";
import { finishStream } from "../media.js";
import { safeFetch } from "../http.js";
import { fixedHeaders } from "./support.js";

export function createAniLightAdapter(options = {}) {
  const site = "https://anilight.live";
  const api = "https://api.anilight.live/api";
  const apiHosts = new Set(["api.anilight.live"]);
  const client = createClient(options, apiHosts, `${site}/`);
  let token;
  let tokenUntil = 0;
  async function session(signal, force = false) {
    if (!force && token && tokenUntil > Date.now()) return token;
    const { value } = await client.post(`${api}/sources/verify`, { token: "direct" }, signal);
    if (typeof value.sessionToken !== "string" || value.sessionToken.length > 4096) throw noStream();
    token = value.sessionToken; tokenUntil = Date.now() + 25 * 60_000;
    return token;
  }
  const match = seriesMatcher(async (query, signal) => {
    const { value } = await client.json(`${api}/search?${new URLSearchParams({ q: query, hideAdult: "true" })}`, signal);
    return (Array.isArray(value) ? value : []).filter((item) => item.id > 0 && item.isAdult !== true).map((item) => ({ ...item, malId: item.idMal, year: item.seasonYear, titles: Object.values(item.title || {}).filter(Boolean) }));
  });
  async function resolveToken(value, context) {
    const url = /^https:\/\//i.test(value) ? value : `${api}/lb/e/${encodeURIComponent(value)}`;
    const result = await safeFetch(url, { allowedHosts: new Set([...apiHosts, ...context.mediaHosts]), fetchImpl: options.fetchImpl || fetch, resolveDns: options.resolveDns !== false, signal: context.signal, maxRedirects: context.maxRedirects, headers: fixedHeaders(`${site}/`, { Range: "bytes=0-4095" }) });
    await result.response.body?.cancel().catch(() => {});
    if (!result.response.ok) throw noStream();
    return result.url.toString();
  }
  const provider = {
    id: "anilight", name: "AniLight", audio: ["sub", "dub"], languages: ["all"], implemented: true,
    siteHosts: new Set(["anilight.live", "api.anilight.live", "media.satella.buzz"]),
    async resolve(input, context) {
      const show = await match(input, context.signal);
      const count = input.audio === "dub" ? show.dubEpisodes : show.subEpisodes;
      if (Number.isFinite(count) && input.episode > count) throw notFound();
      let payload;
      for (let attempt = 0; attempt < 2; attempt++) {
        const sessionToken = await session(context.signal, attempt > 0);
        try {
          payload = (await client.json(`${api}/sources?${new URLSearchParams({ id: String(show.id), episode: String(input.episode), language: input.audio, audio: input.audio })}`, context.signal, { headers: { "x-source-session": sessionToken } })).value;
          break;
        } catch (error) { if (attempt || context.signal?.aborted) throw error; }
      }
      if (payload?.audio && payload.audio !== input.audio) throw noStream();
      if (payload?.animeId !== undefined && payload.animeId !== show.id) throw noStream();
      const wanted = qualityNumber(input.quality);
      const sources = (payload?.sources || []).flatMap((source) => (Array.isArray(source.url) ? source.url : [source.url]).filter((url) => typeof url === "string").map((url) => ({ ...source, url })))
        .sort((a, b) => wanted ? Math.abs(qualityNumber(a.quality) - wanted) - Math.abs(qualityNumber(b.quality) - wanted) : qualityNumber(b.quality) - qualityNumber(a.quality));
      const tracks = [];
      for (const track of (payload?.tracks || []).slice(0, 20)) {
        try { tracks.push({ ...track, url: await resolveToken(track.url, context) }); } catch (error) { if (context.signal?.aborted) throw error; }
      }
      for (const source of sources.slice(0, 4)) {
        try {
          const url = await resolveToken(source.url, context);
          // The reviewed API selects audio with language=sub|dub. Its current
          // MP4 responses may have audio:null and und-tagged audio tracks;
          // preserve the explicit request, never request the opposite variant.
          return await finishStream(provider, [{ url }], `${site}/`, trackItems(tracks, site), input, context, options);
        } catch (error) { if (context.signal?.aborted) throw error; }
      }
      throw noStream();
    },
  };
  return provider;
}
