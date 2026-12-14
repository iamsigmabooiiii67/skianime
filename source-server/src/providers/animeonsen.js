import { TtlCache } from "../cache.js";
import { finishStream } from "../media.js";
import { audioOf, createClient, noStream, notFound, seriesMatcher, trackItems } from "./support.js";

const site = "https://www.animeonsen.xyz";
const api = "https://api.animeonsen.xyz/v4/content";
const exactHost = (host) => new Set([host]);

export function createAnimeOnsenAdapter(options = {}) {
  const { clientId, clientSecret, searchToken } = options.animeOnsen || {};
  const configured = Boolean(clientId && clientSecret && searchToken);
  const search = createClient(options, exactHost("search.animeonsen.xyz"), `${site}/`);
  const auth = createClient(options, exactHost("auth.animeonsen.xyz"), `${site}/`);
  const catalog = createClient(options, exactHost("api.animeonsen.xyz"), `${site}/`);
  const episodes = new TtlCache(128);
  let accessToken;
  let expiresAt = 0;

  async function content(path, signal) {
    if (!accessToken || Date.now() >= expiresAt) {
      const { value } = await auth.json("https://auth.animeonsen.xyz/oauth/token", signal, {
        method: "POST", maxRedirects: 0, maxBody: 32_768,
        headers: { "Content-Type": "application/x-www-form-urlencoded", Accept: "application/json" },
        body: new URLSearchParams({ client_id: clientId, client_secret: clientSecret, grant_type: "client_credentials" }).toString(),
      });
      if (typeof value.access_token !== "string" || !/^[\x21-\x7e]{1,8192}$/.test(value.access_token)) throw noStream();
      accessToken = value.access_token;
      expiresAt = Date.now() + Math.max(0, Math.min(300, Number(value.expires_in) || 0) - 10) * 1000;
    }
    const { value } = await catalog.json(`${api}/${path}`, signal, {
      maxRedirects: 0, headers: { Authorization: `Bearer ${accessToken}` },
    });
    return value;
  }

  const match = seriesMatcher(async (query, signal) => {
    const { value } = await search.post("https://search.animeonsen.xyz/indexes/content/search", { q: query }, signal, {
      maxRedirects: 0, headers: { Authorization: `Bearer ${searchToken}` },
    });
    if (!Array.isArray(value.hits)) throw noStream();
    return value.hits.slice(0, 50).filter((hit) => hit?.content_id && /^[a-z0-9_-]{1,96}$/i.test(hit.content_id)
      && !hit.isAdult && !hit.nsfw && !hit.torrent).map((hit) => ({
      id: hit.content_id, malId: Number(hit.mal_id) || null,
      titles: [hit.content_title_en, hit.content_title, hit.content_title_jp].filter(Boolean),
    }));
  });

  const provider = {
    id: "animeonsen", name: "AnimeOnsen", audio: ["sub"], languages: ["all"],
    implemented: true, configured, siteHosts: exactHost("www.animeonsen.xyz"),
    async resolve(input, context) {
      if (!configured || input.audio !== "sub") throw noStream();
      const { id } = await match(input, context.signal);
      let numbers = episodes.get(id);
      if (!numbers) {
        const list = await content(`${id}/episodes`, context.signal);
        if (!list || typeof list !== "object" || Array.isArray(list)) throw noStream();
        numbers = new Map();
        for (const key of Object.keys(list)) {
          if (/^\d{1,5}(?:\.0+)?$/.test(key)) numbers.set(Number(key), key);
        }
        episodes.set(id, numbers, 120_000);
      }
      const number = numbers.get(input.episode);
      if (!number) throw notFound();
      const video = await content(`${id}/video/${number}`, context.signal);
      const url = video?.uri?.stream;
      if (typeof url !== "string" || /\.mpd(?:[?#]|$)/i.test(url) || audioOf(video.metadata?.audio) === "dub") throw noStream();
      const tracks = Object.entries(video.uri.subtitles || {}).slice(0, 32).map(([language, file]) => ({
        file, language, label: video.metadata?.subtitles?.[language] || language, default: language === "en-US",
      }));
      return finishStream(provider, [{ url }], `${site}/watch/${id}?episode=${number}`,
        trackItems(tracks, site), input, context, options);
    },
  };
  return provider;
}
