import { createClient, seriesMatcher, safeSlug, notFound, noStream } from "./support.js";
import { finishStream } from "../media.js";

export function createKickAssAnimeAdapter(options = {}) {
  const base = "https://kaa.lt";
  const client = createClient(options, new Set(["kaa.lt"]), `${base}/`);
  const match = seriesMatcher(async (query, signal) => {
    const { value } = await client.post(`${base}/api/fsearch`, { page: 1, query }, signal);
    return (value.result || []).filter((item) => safeSlug(item.slug)).map((item) => ({ ...item, titles: [item.title, item.title_en, item.title_ja].filter(Boolean) }));
  });
  const provider = {
    id: "kickassanime", name: "KickAssAnime", audio: ["sub", "dub"], languages: ["all"], implemented: true,
    siteHosts: new Set(["kaa.lt", "krussdomi.com"]),
    async resolve(input, context) {
      const show = await match(input, context.signal);
      const requestedLang = input.audio === "dub" ? "en-US" : "ja-JP";
      // Some episodes store a bilingual HLS master on just the Japanese row.
      // A fallback is only accepted if the master explicitly lists requested audio.
      for (const lang of input.audio === "dub" ? [requestedLang, "ja-JP"] : [requestedLang]) {
        const first = (await client.json(`${base}/api/show/${show.slug}/episodes?ep=${input.episode}&lang=${lang}`, context.signal)).value;
        let row = (first.result || []).find((item) => item.episode_number === input.episode && safeSlug(item.slug));
        if (!row) {
          const page = (first.pages || []).find((item) => item.eps?.[0] <= input.episode && item.eps?.at(-1) >= input.episode);
          if (page) {
            const next = (await client.json(`${base}/api/show/${show.slug}/episodes?ep=${page.eps[0]}&lang=${lang}`, context.signal)).value;
            row = (next.result || []).find((item) => item.episode_number === input.episode && safeSlug(item.slug));
          }
        }
        if (!row) continue;
        const detail = (await client.json(`${base}/api/show/${show.slug}/episode/ep-${input.episode}-${row.slug}`, context.signal)).value;
        if (detail.episode_number !== input.episode || detail.language && detail.language !== lang) continue;
        const sources = [];
        for (const server of detail.servers || []) {
          let url;
          try { url = new URL(server.src); } catch { continue; }
          if (url.protocol !== "https:" || url.hostname !== "krussdomi.com") continue;
          const id = url.searchParams.get("id");
          if (id && /^[a-z\d-]{8,100}$/i.test(id)) sources.push({ url: `https://hls.krussdomi.com/manifest/${id}/master.m3u8` });
        }
        if (!sources.length) continue;
        try {
          return await finishStream(provider, sources, "https://krussdomi.com/", [], input, { ...context, requireAudioEvidence: lang !== requestedLang }, options);
        } catch (error) { if (context.signal?.aborted) throw error; }
      }
      throw noStream();
    },
  };
  return provider;
}
