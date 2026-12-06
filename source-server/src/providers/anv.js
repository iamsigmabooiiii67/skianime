import { createClient, absoluteUrl, trackItems, sourceItems, noStream } from "./support.js";
import { finishStream } from "../media.js";

export function createAnvAdapter(options = {}) {
  const base = "https://anv.to";
  const client = createClient(options, new Set(["anv.to"]), `${base}/`);
  let cookie = null;
  let cookieUntil = 0;
  let pending;
  async function session(signal, force = false) {
    if (!force && cookie && cookieUntil > Date.now()) return cookie;
    if (pending) return pending;
    pending = (async () => {
      const feed = await client.text(`${base}/recents.xml`, signal);
      const page = feed.text.match(/<link>(https:\/\/anv\.to\/anime\/[^<]+)<\/link>/)?.[1];
      if (!page) throw noStream();
      const watch = await client.text(page.replaceAll("&amp;", "&"), signal);
      const found = watch.response.headers.getSetCookie().map((line) => line.match(/(?:^|;\s*)(shiro_watch=[^;]+)/)?.[1]).find(Boolean);
      if (!found) throw noStream();
      cookie = found; cookieUntil = Date.now() + 20 * 60 * 60_000;
      return cookie;
    })().finally(() => { pending = null; });
    return pending;
  }
  const provider = {
    id: "anv", name: "ANV", audio: ["sub", "dub"], languages: ["all"], implemented: true,
    siteHosts: new Set(["anv.to"]),
    async headersFor(url) { return new URL(url).hostname === "anv.to" && cookie && cookieUntil > Date.now() ? { Cookie: cookie } : {}; },
    async resolve(input, context) {
      if (!input.anime.anilistId) throw noStream();
      for (let attempt = 0; attempt < 2; attempt++) {
        const watchCookie = await session(context.signal, attempt > 0);
        let value;
        try {
          value = (await client.post(`${base}/api/episode`, { anilistId: input.anime.anilistId, malId: input.anime.malId || null, episode: input.episode }, context.signal, { headers: { Cookie: watchCookie } })).value;
        } catch (error) { if (!attempt && !context.signal?.aborted) continue; throw error; }
        if (value.status !== "ready") throw noStream();
        const variant = value.variants?.find((item) => item.id?.toLowerCase() === input.audio);
        if (!variant) throw noStream();
        const sources = sourceItems(variant).map((source) => ({ ...source, url: absoluteUrl(source.url, base) }));
        const tracks = trackItems(sources[0]?.tracks, base);
        return finishStream(provider, sources, `${base}/`, tracks, input, context, { ...options, headers: { Cookie: watchCookie } });
      }
      throw noStream();
    },
  };
  return provider;
}
