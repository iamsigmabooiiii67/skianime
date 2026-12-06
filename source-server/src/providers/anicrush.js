import { createClient, seriesMatcher, sourceItems, notFound } from "./support.js";
import { createMegaPlayResolver, MEGA_HOSTS } from "./megaplay.js";
import { finishStream } from "../media.js";

export function createAniCrushAdapter(options = {}) {
  const base = "https://anicrush.su";
  const client = createClient(options, new Set(["api.anicrush.su"]), `${base}/`);
  const mega = createMegaPlayResolver(options);
  const match = seriesMatcher(async (query, signal) => {
    const { value } = await client.json(`https://api.anicrush.su/api/v4/anime?${new URLSearchParams({ q: query, limit: "20", sfw: "" })}`, signal);
    return (value.data || []).filter((item) => item.mal_id > 0 && !item.explicit_genres?.length).map((item) => ({
      id: item.mal_id, malId: item.mal_id, year: item.year, episodes: item.episodes,
      titles: [item.title, item.title_english, item.title_japanese, ...(item.titles || []).map((t) => t.title), ...(item.title_synonyms || [])].filter(Boolean),
    }));
  });
  const provider = {
    id: "anicrush", name: "AniCrush", audio: ["sub", "dub"], languages: ["all"], implemented: true,
    siteHosts: new Set(["anicrush.su", ...MEGA_HOSTS]),
    async resolve(input, context) {
      const show = await match(input, context.signal);
      if (show.episodes && input.episode > show.episodes) throw notFound();
      const result = await mega(`https://megaplay.buzz/stream/mal/${show.malId}/${input.episode}/${input.audio}`, `${base}/`, context.signal);
      return finishStream(provider, sourceItems(result.sources), result.pageUrl, result.subtitles, input, context, options);
    },
  };
  return provider;
}
