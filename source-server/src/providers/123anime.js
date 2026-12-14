import { assertSafeUrl } from "../security.js";
import { TtlCache } from "../cache.js";
import { finishStream } from "../media.js";
import { requestTitles, titleScore } from "./common.js";
import { createClient, attributes, stripTags, sourceItems, trackItems, safeSlug, notFound, noStream } from "./support.js";

const PLAYERS = new Set(["play2.echovideo.ru", "play.echovideo.ru"]);
export function parse123Episodes(html, slug, episode) {
  const ids = [];
  for (const m of String(html).matchAll(/<a\b([^>]*)>([\s\S]*?)<\/a>/gi)) {
    const attrs = attributes(m[1]);
    if (Number(attrs["data-base"]) !== episode) continue;
    const id = String(attrs["data-id"] || "").trim();
    if (id.startsWith(`${slug}/`) && !ids.includes(id)) ids.push(id);
  }
  return ids;
}

export function parse123Search(html) {
  const found = new Map();
  for (const m of String(html).matchAll(/<a\b([^>]*)>([\s\S]*?)<\/a>/gi)) {
    const attrs = attributes(m[1]);
    const slug = attrs.href?.match(/\/anime\/([^/?#]+)/)?.[1];
    if (!safeSlug(slug) || !slug) continue;
    const title = attrs["data-jtitle"] || attrs.title || stripTags(m[2]);
    const titles = [title.replace(/\s*\((?:dub|sub)\)\s*$/i, ""), slug.replace(/-dub$/i, "").replaceAll("-", " ")];
    found.set(slug, { slug, titles, audio: /-dub$/i.test(slug) ? "dub" : "sub" });
  }
  return [...found.values()];
}

export function create123AnimeAdapter(options = {}) {
  const base = "https://123animehub.cc";
  const site = createClient(options, new Set(["123animehub.cc"]), `${base}/`);
  const player = createClient(options, PLAYERS, "https://play2.echovideo.ru/");
  const xhr = { headers: { "X-Requested-With": "XMLHttpRequest" } };
  const searches = new TtlCache(128);
  const listings = new TtlCache(64);
  const provider = {
    id: "123anime", name: "123Anime", audio: ["sub", "dub"], languages: ["all"], implemented: true,
    siteHosts: new Set(["123animehub.cc", ...PLAYERS]),
    async resolve(input, context) {
      const candidates = new Map();
      for (const query of requestTitles(input).slice(0, 3)) {
        let matches = searches.get(query);
        if (!matches) {
          const { value } = await site.json(`${base}/ajax/film/search?${new URLSearchParams({ keyword: query, _: String(Date.now()) })}`, context.signal, xhr);
          matches = parse123Search(value.html).slice(0, 50);
          if (matches.length) searches.set(query, matches, 180_000);
        }
        for (const candidate of matches) {
          if (candidate.audio !== input.audio) continue;
          const score = titleScore(requestTitles(input), candidate.titles);
          if (score >= 0.78) candidates.set(candidate.slug, { ...candidate, score });
        }
        if ([...candidates.values()].some((candidate) => candidate.score === 1)) break;
      }
      if (!candidates.size) throw notFound();
      let listedEpisodes = false;
      let foundEpisode = false;
      for (const candidate of [...candidates.values()].sort((a, b) => b.score - a.score).slice(0, 3)) {
        let episodeIds;
        try {
          let html = listings.get(candidate.slug);
          if (!html) {
            const { value } = await site.json(`${base}/ajax/film/sv?${new URLSearchParams({ id: candidate.slug })}`, context.signal, { ...xhr, referer: `${base}/anime/${candidate.slug}` });
            html = value.html;
            if (typeof html !== "string" || !html.includes("data-base")) continue;
            if (html.length <= 256_000) listings.set(candidate.slug, html, 120_000);
          }
          listedEpisodes = true;
          episodeIds = parse123Episodes(html, candidate.slug, input.episode);
        } catch (error) {
          if (context.signal?.aborted) throw error;
          continue;
        }
        if (!episodeIds.length) continue;
        foundEpisode = true;
        for (const variant of episodeIds.slice(0, 4)) {
          context.signal?.throwIfAborted();
          try {
            const { value } = await site.json(`${base}/ajax/episode/info?${new URLSearchParams({ epr: variant, ts: "1", _: String(Date.now()) })}`, context.signal, { ...xhr, referer: `${base}/anime/${candidate.slug}` });
            if (!value.target) continue;
            const target = await assertSafeUrl(value.target, PLAYERS, { resolveDns: options.resolveDns !== false });
            const token = target.pathname.split("/").filter(Boolean).at(-1);
            if (!token) continue;
            const endpoint = `${target.origin}/hs/getSources?id=${encodeURIComponent(token)}`;
            let cookie;
            for (let attempt = 0; attempt < 2; attempt++) {
              try {
                const payload = (await player.json(endpoint, context.signal, { referer: target.toString(), headers: cookie ? { Cookie: cookie } : {} })).value;
                const sources = sourceItems(payload);
                if (sources.length) return await finishStream(provider, sources, `${target.origin}/`, trackItems(payload.tracks, target.origin), input, context, options);
              } catch (error) { if (context.signal?.aborted) throw error; }
              if (!attempt) {
                const page = await player.text(target, context.signal);
                cookie = page.response.headers.getSetCookie().map((line) => line.split(";", 1)[0]).join("; ");
              }
            }
          } catch (error) { if (context.signal?.aborted) throw error; }
        }
      }
      throw listedEpisodes && !foundEpisode ? notFound() : noStream();
    },
  };
  return provider;
}
