import { createClient, attributes, stripTags, absoluteUrl, seriesMatcher, notFound, noStream } from "./support.js";
import { createMegaPlayResolver, MEGA_HOSTS } from "./megaplay.js";
import { createEmbedResolver, EMBED_HOSTS } from "./embeds.js";
import { finishStream } from "../media.js";

export function parseKotoSearch(html) {
  return String(html).split(/<div\s+class="item\s*"[^>]*>/i).slice(1).flatMap((chunk) => {
    const id = Number(chunk.match(/\bdata-tip\s*=\s*"(\d+)"/i)?.[1]);
    const anchor = chunk.match(/<a\b([^>]*\bclass\s*=\s*"[^"]*\bname\b[^"]*"[^>]*)>([\s\S]*?)<\/a>/i);
    if (!id || !anchor) return [];
    const attrs = attributes(anchor[1]);
    if (!attrs.href) return [];
    return [{ id, url: absoluteUrl(attrs.href, "https://anikoto.cz"), titles: [stripTags(anchor[2]), attrs["data-jp"]].filter(Boolean) }];
  });
}

export function parseKotoServers(html) {
  const servers = [];
  for (const group of String(html).matchAll(/<div\b[^>]*\bdata-type="(sub|dub|softsub)"[^>]*>([\s\S]*?)<\/div>/gi)) {
    const audio = group[1].toLowerCase() === "dub" ? "dub" : "sub";
    for (const item of group[2].matchAll(/<li\b([^>]*)>([\s\S]*?)<\/li>/gi)) {
      const attrs = attributes(item[1]);
      if (attrs["data-link-id"]) servers.push({ id: attrs["data-link-id"], audio, name: stripTags(item[2]) });
    }
  }
  return servers;
}

export function createAnikotoAdapter(options = {}) {
  const base = "https://anikoto.cz";
  const client = createClient(options, new Set(["anikoto.cz"]), `${base}/`);
  const mega = createMegaPlayResolver(options);
  const embed = createEmbedResolver(options);
  const match = seriesMatcher(async (query, signal) => parseKotoSearch((await client.text(`${base}/filter?keyword=${encodeURIComponent(query)}`, signal)).text));
  const xhr = { headers: { "X-Requested-With": "XMLHttpRequest" } };
  const provider = {
    id: "anikoto", name: "Anikoto", audio: ["sub", "dub"], languages: ["all"], implemented: true,
    siteHosts: new Set(["anikoto.cz", ...MEGA_HOSTS, ...EMBED_HOSTS]),
    async resolve(input, context) {
      const show = await match(input, context.signal);
      const episodes = (await client.json(`${base}/ajax/episode/list/${show.id}?style=&vrf=`, context.signal, { ...xhr, referer: show.url })).value;
      if (episodes.status !== 200) throw notFound();
      const row = [...String(episodes.result).matchAll(/<a\b([^>]*)>/gi)].map((m) => attributes(m[1]))
        .find((attrs) => Number(attrs["data-num"] || attrs["data-slug"]) === input.episode && attrs["data-ids"]);
      if (!row) throw notFound();
      const list = (await client.json(`${base}/ajax/server/list?servers=${encodeURIComponent(row["data-ids"])}`, context.signal, { ...xhr, referer: show.url })).value;
      const servers = parseKotoServers(list.result).filter((server) => server.audio === input.audio);
      for (const server of servers.slice(0, 5)) {
        context.signal?.throwIfAborted();
        try {
          const payload = (await client.json(`${base}/ajax/server?get=${encodeURIComponent(server.id)}`, context.signal, { ...xhr, referer: show.url })).value;
          const target = payload.result?.url;
          if (!target) continue;
          if (/\.m3u8?(?:$|\?)|\.(?:mp4|webm|mkv)(?:$|\?)/i.test(target)) return await finishStream(provider, [{ url: target }], `${base}/`, [], input, context, options);
          const resolved = MEGA_HOSTS.has(new URL(target).hostname) ? await mega(target, `${base}/`, context.signal) : await embed(target, `${base}/`, context);
          return await finishStream(provider, resolved.sources, resolved.pageUrl, resolved.subtitles, input, context, options);
        } catch (error) { if (context.signal?.aborted) throw error; }
      }
      throw noStream();
    },
  };
  return provider;
}
