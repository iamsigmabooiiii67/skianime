import { assertSafeUrl } from "../security.js";
import { createClient, HTML_ACCEPT, noStream, sourceItems, trackItems } from "./support.js";

export const MEGA_HOSTS = new Set(["megaplay.buzz", "megaplay.cc", "megaplay.top"]);

export function createMegaPlayResolver(options = {}) {
  const client = createClient(options, MEGA_HOSTS, "https://megaplay.buzz/");
  const decoder = createClient(options, new Set(["enc-dec.app"]), "https://megaplay.buzz/");
  return async (embedUrl, referer, signal) => {
    const embed = await assertSafeUrl(embedUrl, MEGA_HOSTS, { resolveDns: options.resolveDns !== false });
    const origin = embed.origin;
    const page = await client.text(embed, signal, { referer, headers: { Accept: HTML_ACCEPT } });
    const id = page.text.match(/<title>File (\d+) - MegaPlay<\/title>/i)?.[1] || page.text.match(/\bdata-id\s*=\s*["'](\d+)["']/i)?.[1] || page.text.match(/\bfileId["']?\s*[:=]\s*["']?(\d+)/i)?.[1];
    if (!id) throw noStream();
    const query = new URLSearchParams({ id, platform: "OTHER", _: String(Date.now()) });
    const st = embed.searchParams.get("s");
    if (st && st !== "other") query.set("st", st);
    let payload;
    for (let attempt = 0; attempt < 2; attempt++) {
      const { value } = await client.json(`${origin}/stream/getSources?${query}`, signal, { referer: embed.toString(), headers: { "X-Requested-With": "XMLHttpRequest" } });
      if (value?.enc || value?.sources || value?.file) { payload = value; break; }
      query.delete("st");
    }
    if (!payload) throw noStream();
    let decoded = payload;
    if (payload.enc) {
      if (typeof payload.enc !== "string" || payload.enc.length > 500_000) throw noStream();
      const { value } = await decoder.post("https://enc-dec.app/api/dec-megaplay", { text: payload.enc }, signal);
      if (value?.status !== 200 || !value.result || typeof value.result !== "object") throw noStream();
      decoded = value.result;
    }
    const sources = sourceItems(decoded).map((source) => ({ ...source, url: new URL(source.url, origin).toString() }));
    if (!sources.length) throw noStream();
    return { sources, pageUrl: `${origin}/`, subtitles: trackItems([...(payload.tracks || []), ...(decoded === payload ? [] : decoded.tracks || [])], origin) };
  };
}
