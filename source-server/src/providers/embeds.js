import { createClient, attributes, absoluteUrl, decodeEntities, sourceItems, trackItems, noStream, HTML_ACCEPT } from "./support.js";
import { assertSafeUrl } from "../security.js";

// Reviewed player families only. Remote HTML/JavaScript is parsed, never executed.
export const EMBED_HOSTS = new Set(["play.echovideo.ru", "play2.echovideo.ru", "voe.sx", "loritrainingstate.com", "uqload.vc", "filemoon.sx", "filemoon.to", "bysevepoin.com", "krussdomi.com"]);

function decodeLiteral(value) {
  return value.slice(1, -1).replace(/\\(?:u([\da-f]{4})|x([\da-f]{2})|([\s\S]))/gi, (_m, unicode, hex, char) => {
    if (unicode || hex) return String.fromCodePoint(parseInt(unicode || hex, 16));
    return ({ n: "\n", r: "\r", t: "\t" })[char] || char;
  });
}

// Decode the standard dictionary packer as data; never eval remote scripts.
export function unpackPlayerScripts(html) {
  const views = [];
  const packed = /}\s*\(\s*('(?:[^'\\]|\\.)*'|"(?:[^"\\]|\\.)*")\s*,\s*(\d+)\s*,\s*(\d+)\s*,\s*('(?:[^'\\]|\\.)*'|"(?:[^"\\]|\\.)*")\.split\(\s*['"]\|['"]\s*\)/g;
  for (const match of String(html).matchAll(packed)) {
    if (views.length >= 3 || match[1].length > 500_000 || match[4].length > 500_000) break;
    const base = Number(match[2]);
    const count = Number(match[3]);
    if (base < 2 || base > 62 || count > 20_000) continue;
    const dictionary = decodeLiteral(match[4]).split("|");
    const digits = "0123456789abcdefghijklmnopqrstuvwxyzABCDEFGHIJKLMNOPQRSTUVWXYZ";
    const text = decodeLiteral(match[1]).replace(/\b[\da-zA-Z]+\b/g, (token) => {
      let number = 0;
      for (const char of token) {
        const digit = digits.indexOf(char);
        if (digit < 0 || digit >= base) return token;
        number = number * base + digit;
        if (number >= count) return token;
      }
      return dictionary[number] || token;
    });
    views.push(text);
  }
  return views;
}

export function decodeVoePayload(raw) {
  const rot = raw.replace(/[a-z]/gi, (c) => String.fromCharCode(c.charCodeAt(0) + (c.toLowerCase() <= "m" ? 13 : -13)))
    .replace(/@\$|\^\^|~@|%\?|\*~|!!|#&|_/g, "");
  const bytes = Buffer.from(rot, "base64");
  const shifted = [...bytes].reverse().map((n) => String.fromCharCode(n - 3)).join("");
  return JSON.parse(Buffer.from(shifted, "base64").toString("utf8"));
}

export function scanMediaPage(html, pageUrl) {
  const views = [html, html.replace(/\\\//g, "/").replace(/\\u0026/gi, "&").replace(/\\x26/gi, "&"), ...unpackPlayerScripts(html)];
  let bytes = 0;
  for (const m of html.matchAll(/[A-Za-z\d+/]{120,}={0,2}/g)) {
    if (m[0].length > 400_000 || bytes + m[0].length > 512_000 || views.length >= 8) continue;
    bytes += m[0].length;
    const text = Buffer.from(m[0], "base64").toString("utf8");
    if (/\.m3u8?|\.mp4|\.webm/i.test(text)) views.push(text);
  }
  const sources = new Map();
  const tracks = [];
  for (const text of views) {
    for (const m of text.matchAll(/https:\/\/[^\s"'<>\\)]+?\.(?:m3u8?|mp4|m4v|webm|mkv)(?:[^\s"'<>\\)]*)/gi)) {
      const url = decodeEntities(m[0]);
      if (!/\/ads?\/|adserver/i.test(url)) sources.set(url, { url });
    }
    for (const m of text.matchAll(/<(?:source|video)\b([^>]*)>/gi)) {
      const attr = attributes(m[1]);
      if (attr.src && !/^(?:blob|data|javascript):/.test(attr.src)) sources.set(absoluteUrl(attr.src, pageUrl), { url: absoluteUrl(attr.src, pageUrl) });
    }
    for (const m of text.matchAll(/<track\b([^>]*)>/gi)) {
      const attr = attributes(m[1]);
      tracks.push({ ...attr, url: attr.src, language: attr.srclang });
    }
    for (const m of text.matchAll(/\{[^{}]*?\.vtt[^{}]*?\}/gi)) {
      const block = m[0];
      const file = block.match(/["'](?:file|src|url)["']\s*:\s*["']([^"']+)["']/i)?.[1];
      if (file) tracks.push({ file, label: block.match(/["']label["']\s*:\s*["']([^"']+)["']/i)?.[1] });
    }
  }
  return { sources: [...sources.values()].sort((a, b) => Number(/\.m3u8?/i.test(b.url)) - Number(/\.m3u8?/i.test(a.url))), subtitles: trackItems(tracks, pageUrl), pageUrl };
}

export function createEmbedResolver(options = {}) {
  const client = createClient(options, EMBED_HOSTS, "https://anihq.cc/");
  return async function resolve(value, referer, context, depth = 0, visited = new Set()) {
    if (depth > 2 || visited.has(value)) throw noStream();
    visited.add(value);
    const url = await assertSafeUrl(value, EMBED_HOSTS, { resolveDns: options.resolveDns !== false });
    if (url.hostname === "play.echovideo.ru" || url.hostname === "play2.echovideo.ru") {
      const m = url.pathname.match(/^\/(embed-[01]|hs)\/([^/]+)\/?$/i);
      if (m) {
        try {
          const { value: payload } = await client.json(`${url.origin}/${m[1]}/getSources?id=${encodeURIComponent(m[2])}`, context.signal, { referer: url.toString(), headers: { "X-Requested-With": "XMLHttpRequest" } });
          const sources = sourceItems(payload);
          if (sources.length) return { sources, pageUrl: url.toString(), subtitles: trackItems(payload.tracks, url) };
        } catch (error) { if (context.signal?.aborted) throw error; }
      }
    }
    const page = await client.text(url, context.signal, { referer, headers: { Accept: HTML_ACCEPT } });
    if (url.hostname === "voe.sx" && /<title>Redirecting/i.test(page.text)) {
      const host = page.text.match(/\.hostname\s*=\s*["']([^"']+)["']/)?.[1];
      const target = page.text.match(/window\.location\.href\s*=\s*["'](https:\/\/[^"']+)["']/)?.[1];
      if (target) return resolve(target, url.toString(), context, depth + 1, visited);
      if (host && EMBED_HOSTS.has(host)) {
        const next = new URL(url); next.hostname = host;
        return resolve(next.toString(), url.toString(), context, depth + 1, visited);
      }
    }
    if (url.hostname === "voe.sx" || url.hostname === "loritrainingstate.com") {
      const raw = page.text.match(/<script\b(?=[^>]*type\s*=\s*["']application\/json["'])[^>]*>\s*(\[[\s\S]*?\])\s*<\/script>/i)?.[1];
      try {
        const config = decodeVoePayload(JSON.parse(raw)[0]);
        if (config.source) return { sources: [{ url: config.source }], pageUrl: url.toString(), subtitles: trackItems(config.captions, url) };
      } catch { /* Try directly exposed media below. */ }
    }
    const direct = scanMediaPage(page.text, url.toString());
    if (direct.sources.length) return direct;
    for (const m of page.text.matchAll(/<iframe\b([^>]*)>/gi)) {
      const attr = attributes(m[1]);
      const next = attr.src || attr["data-src"] || attr["data-lazy-src"];
      if (!next || /^(?:javascript|data|about):/i.test(next)) continue;
      try { return await resolve(absoluteUrl(next, url), url.toString(), context, depth + 1, visited); } catch (error) { if (context.signal?.aborted) throw error; }
    }
    throw noStream();
  };
}
