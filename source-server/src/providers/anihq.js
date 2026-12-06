import { createClient, attributes, stripTags, decodeEntities, seriesMatcher, noStream, notFound, safeSlug } from "./support.js";
import { createEmbedResolver, EMBED_HOSTS, scanMediaPage } from "./embeds.js";
import { finishStream } from "../media.js";
import { TtlCache } from "../cache.js";
import { titleScore } from "./common.js";

const cleanTitle = (value) => String(value).replace(/\s+english\s+(?:subbed|dubbed)\s*$/i, "");
export function parseHqSearch(html) {
  const candidates = new Map();
  for (const m of String(html).matchAll(/<a\b([^>]*)>([\s\S]*?)<\/a>/gi)) {
    const attr = attributes(m[1]);
    const slug = attr.href?.match(/\/anime-show\/([^/?#]+)/)?.[1];
    if (!slug || !safeSlug(slug)) continue;
    const baseSlug = slug.replace(/-english-(?:subbed|dubbed)$/i, "");
    const titles = [attr.title, ...[...m[2].matchAll(/<span\b([^>]*)>([\s\S]*?)<\/span>/gi)].filter((span) => /group-data-\[language/.test(span[1])).map((span) => stripTags(span[2])), baseSlug.replaceAll("-", " ")].filter(Boolean).map(cleanTitle);
    candidates.set(slug, { slug, baseSlug, titles, audio: /-english-dubbed$/i.test(slug) ? "dub" : /-english-subbed$/i.test(slug) ? "sub" : null });
  }
  return [...candidates.values()];
}

export function parseHqEmbeds(html) {
  const found = [];
  for (const m of String(html).matchAll(/data-embed-id=["']([^"']+)["']/gi)) {
    const [label64, url64] = decodeEntities(m[1]).split(":", 2);
    if (!label64 || !url64) continue;
    const label = Buffer.from(label64, "base64").toString("utf8");
    const url = Buffer.from(url64, "base64").toString("utf8");
    if (!url.startsWith("https://")) continue;
    found.push({ url, audio: /dub/i.test(label) ? "dub" : /sub/i.test(label) ? "sub" : null });
  }
  return found.filter((item, index) => found.findIndex((other) => other.url === item.url) === index);
}

export function createAniHqAdapter(options = {}) {
  const base = "https://anihq.cc";
  const client = createClient({ ...options, userAgent: "Mozilla/5.0 (Windows NT 10.0; Win64; x64) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/157.0.0.0 Safari/537.36" }, new Set(["anihq.cc"]), `${base}/`);
  const metadata = createClient(options, new Set(["graphql.anilist.co"]), "https://anilist.co/");
  const safeCache = new TtlCache(300);
  const embed = createEmbedResolver(options);
  const xhr = { headers: { "X-Requested-With": "XMLHttpRequest" } };
  let nonce;
  let nonceUntil = 0;
  const match = seriesMatcher(async (query, signal) => {
    if (!nonce || nonceUntil < Date.now()) {
      const home = await client.text(`${base}/`, signal);
      nonce = home.text.match(/search_actions\\?["']?\s*:\s*\\?["']([a-z\d_-]+)/i)?.[1];
      nonceUntil = Date.now() + 5 * 60_000;
    }
    if (!nonce) throw noStream();
    try {
      const { value } = await client.json(`${base}/wp-admin/admin-ajax.php?${new URLSearchParams({ action: "instant_search", query, nonce })}`, signal, xhr);
      return value.success ? parseHqSearch(value.data?.html) : [];
    } catch (error) { nonce = null; throw error; }
  });
  const provider = {
    id: "anihq", name: "AniHQ", audio: ["sub", "dub"], languages: ["all"], implemented: true,
    siteHosts: new Set(["anihq.cc", ...EMBED_HOSTS]),
    async resolve(input, context) {
      // Preserve the existing non-adult restriction using authoritative title metadata.
      if (!input.anime.anilistId) throw noStream();
      const key = input.anime.anilistId;
      if (!safeCache.get(key)) {
        const { value } = await metadata.post("https://graphql.anilist.co", { query: "query($id:Int!){Media(id:$id,type:ANIME){id idMal isAdult title{romaji english native}}}", variables: { id: key } }, context.signal);
        const media = value.data?.Media;
        if (media?.id !== key || media.isAdult !== false || input.anime.malId && media.idMal !== input.anime.malId) throw noStream();
        safeCache.set(key, media, 60 * 60_000);
      }
      const safeMedia = safeCache.get(key);
      if (input.anime.malId && safeMedia.idMal !== input.anime.malId) throw noStream();
      const show = await match(input, context.signal);
      if (titleScore(show.titles, Object.values(safeMedia.title || {}).filter(Boolean)) < 0.78) throw noStream();
      if (show.audio && show.audio !== input.audio) throw notFound();
      // Current search links omit the audio suffix; those generic pages can
      // be blocked while the site's canonical subbed/dubbed pages work.
      let seriesUrl = `${base}/anime-show/${show.baseSlug}-english-${input.audio === "dub" ? "dubbed" : "subbed"}/`;
      let postPage;
      try { postPage = await client.text(seriesUrl, context.signal); }
      catch (error) {
        if (context.signal?.aborted) throw error;
        seriesUrl = `${base}/anime-show/${show.slug}/`;
        postPage = await client.text(seriesUrl, context.signal);
      }
      const postId = postPage.text.match(/\bpostid-(\d+)\b/)?.[1] || postPage.text.match(/data-post-id=["'](\d+)["']/)?.[1];
      if (!postId) throw noStream();
      let episode;
      for (let page = 1; page <= 20; page++) {
        const { value } = await client.json(`${base}/wp-admin/admin-ajax.php?${new URLSearchParams({ action: "get_episodes", anime_id: postId, page: String(page), order: "asc" })}`, context.signal, { ...xhr, referer: seriesUrl });
        if (!value.success) throw notFound();
        episode = value.data?.episodes?.find((item) => Number(item.meta_number || item.number) === input.episode);
        if (episode || page >= (value.data?.max_episodes_page || 1)) break;
      }
      if (!episode?.url) throw notFound();
      const watch = await client.text(decodeEntities(episode.url), context.signal, { referer: seriesUrl });
      const embeds = parseHqEmbeds(watch.text).filter((item) => (item.audio || show.audio) === input.audio);
      for (const item of embeds.slice(0, 6)) {
        context.signal?.throwIfAborted();
        try {
          const resolved = /\.(?:m3u8?|mp4|webm)(?:$|\?)/i.test(item.url) ? { sources: [{ url: item.url }], pageUrl: watch.url.toString(), subtitles: [] } : await embed(item.url, watch.url.toString(), context);
          return await finishStream(provider, resolved.sources, resolved.pageUrl, resolved.subtitles, input, context, options);
        } catch (error) { if (context.signal?.aborted) throw error; }
      }
      if (show.audio === input.audio) {
        const direct = scanMediaPage(watch.text, watch.url.toString());
        if (direct.sources.length) return finishStream(provider, direct.sources, direct.pageUrl, direct.subtitles, input, context, options);
      }
      throw noStream();
    },
  };
  return provider;
}
