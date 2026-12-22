import { AppError } from "./errors.js";
import { readResponseBody, safeFetch } from "./http.js";
import { assertSafeUrl, providerPageUrl } from "./security.js";
import { USER_AGENT } from "./providers/common.js";
import { selectHlsAudio, upstreamPage } from "./hls-audio.js";
import { mediaSignature } from "./media.js";
import { mpegTsOffset, shiftedRange, mediaHeaders } from "./transport.js";
import { TtlCache } from "./cache.js";

const wrapperOffsets = new TtlCache(512);

const copiedHeaders = [
  "content-type",
  "content-length",
  "content-range",
  "accept-ranges",
  "etag",
  "last-modified",
  "cache-control",
  "expires",
];
const decodedEncodings = new Set(["gzip", "x-gzip", "deflate", "br"]);

function decodedHeaders(headers) {
  const output = new Headers(headers);
  const encoding = output.get("content-encoding")?.trim().toLowerCase();
  // Native fetch decodes these bodies but leaves the encoded representation's
  // metadata intact. Its lengths, ranges and strong validators cannot be reused.
  if (encoding && encoding !== "identity") {
    for (const name of ["content-length", "content-range", "accept-ranges", "etag"]) output.delete(name);
  }
  output.delete("content-encoding");
  return output;
}

function isUriAttribute(line) {
  return /^#EXT[^\r\n]*\bURI="/i.test(line);
}

export function playlistChildUrls(text, playlistUrl) {
  const values = [];
  for (const line of String(text).split(/\r?\n/)) {
    const trimmed = line.trim();
    if (trimmed && !trimmed.startsWith("#")) values.push(new URL(trimmed, playlistUrl).toString());
    if (isUriAttribute(trimmed)) {
      for (const match of trimmed.matchAll(/\bURI="([^"]+)"/gi)) values.push(new URL(match[1], playlistUrl).toString());
    }
  }
  return [...new Set(values)];
}

export function rewriteHlsPlaylist(text, playlistUrl, { proxyBaseUrl, referer, validateUrl }) {
  const proxyBase = new URL(`${proxyBaseUrl.replace(/\/$/, "")}/api/proxy`);
  const rewrite = (raw) => {
    const absolute = new URL(raw, playlistUrl).toString();
    if (validateUrl && !validateUrl(absolute)) {
      throw new AppError("UNSAFE_URL", "The playlist contains an unsafe URL", 502, false);
    }
    const output = new URL(proxyBase);
    output.searchParams.set("url", absolute);
    output.searchParams.set("referer", referer);
    return output.toString();
  };

  return String(text).split(/\r?\n/).map((line) => {
    const trimmed = line.trim();
    if (!trimmed || trimmed.startsWith("#")) {
      if (!isUriAttribute(trimmed)) return line;
      return line.replace(/(\bURI=")([^"]+)(")/gi, (_, start, value, end) => `${start}${rewrite(value)}${end}`);
    }
    return rewrite(trimmed);
  }).join("\n");
}

function copyUpstreamHeaders(response, output) {
  const headers = decodedHeaders(response.headers);
  for (const name of copiedHeaders) {
    const value = headers.get(name);
    if (value) {
      if (typeof output.setHeader === "function") output.setHeader(name, value);
      else output.set(name, value);
    }
  }
}

function originHeaders(pageUrl, extra = {}) {
  const page = new URL(pageUrl);
  return {
    "User-Agent": USER_AGENT,
    Accept: "*/*",
    "Accept-Language": "en-US,en;q=0.9",
    Referer: page.toString(),
    Origin: page.origin,
    ...extra,
  };
}

export async function fetchRelayResource({
  url,
  referer,
  method = "GET",
  range,
  ifRange,
  config,
  providers,
  signal,
  fetchImpl = fetch,
  resolveDns = true,
}) {
  const upstream = await assertSafeUrl(url, config.mediaHosts, { resolveDns });
  const page = await providerPageUrl(referer, config.providerHosts);
  const preference = upstreamPage(page.toString());
  const headers = originHeaders(preference.url.toString());
  const rememberedOffset = wrapperOffsets.get(upstream.toString()) || 0;
  if (range) headers.Range = shiftedRange(range, rememberedOffset);
  if (ifRange) headers["If-Range"] = ifRange;
  for (const provider of providers.values()) {
    if (!provider.siteHosts.has(page.hostname.toLowerCase())) continue;
    if (typeof provider.headersFor === "function") {
      Object.assign(headers, await provider.headersFor(upstream.toString(), { signal }).catch(() => ({})));
    }
  }
  for (const name of Object.keys(headers)) if (/^accept-encoding$/i.test(name)) delete headers[name];
  headers["Accept-Encoding"] = "identity";
  if (/\.m3u8?$/i.test(upstream.pathname)) {
    delete headers.Range;
    delete headers["If-Range"];
  }

  const upstreamResult = await safeFetch(upstream, {
    allowedHosts: config.mediaHosts,
    signal,
    headers,
    method,
    maxRedirects: config.maxRedirects,
    fetchImpl,
    resolveDns,
  });
  let response = upstreamResult.response;
  if (response.status === 416) {
    await response.body?.cancel?.().catch(() => {});
    const headers = new Headers();
    for (const name of ["content-range", "etag", "last-modified"]) {
      const value = response.headers.get(name);
      if (value) headers.set(name, value);
    }
    return { response: new Response(null, { status: 416, headers }), url: upstreamResult.url, isPlaylist: false };
  }
  if (!response.ok && response.status !== 206) {
    await response.body?.cancel?.().catch(() => {});
    throw new AppError("UPSTREAM_UNAVAILABLE", "The media provider is unavailable", 502, true);
  }
  const encoding = response.headers.get("content-encoding")?.trim().toLowerCase();
  if (encoding && encoding !== "identity") {
    const supported = encoding.split(/\s*,\s*/).every((name) => decodedEncodings.has(name));
    if (!supported || response.status === 206) {
      await response.body?.cancel?.().catch(() => {});
      throw new AppError("UPSTREAM_ENCODING", "The media provider returned an unsupported encoded response", 502, true);
    }
    response = new Response(response.body, { status: response.status, headers: decodedHeaders(response.headers) });
  }

  const contentType = response.headers.get("content-type") || "";
  const playlistByUrl = /\.m3u8?(?:$|\?)/i.test(upstreamResult.url.pathname);
  const playlistByType = /mpegurl|m3u8/i.test(contentType);
  let isPlaylist = playlistByUrl || playlistByType;
  if (/\.mpd(?:$|\?)/i.test(upstreamResult.url.pathname) || /application\/dash\+xml/i.test(contentType)) {
    await response.body?.cancel?.().catch(() => {});
    throw new AppError("NO_STREAM", "No compatible stream was found", 502, true);
  }
  if (isPlaylist && response.status === 206) {
    await response.body?.cancel?.().catch(() => {});
    throw new AppError("NO_STREAM", "The upstream response was a partial HLS playlist", 502, true);
  }
  if (method === "HEAD") return { response, url: upstreamResult.url, isPlaylist };
  // Several providers disguise extensionless HLS as image/jpeg. Inspect a
  // bounded prefix and preserve it in the original stream without refetching.
  const reader = response.body?.getReader();
  const chunks = [];
  let prefixBytes = 0;
  if (reader) {
    try {
      while (prefixBytes < 4096) {
        const part = await reader.read();
        if (part.done) break;
        chunks.push(part.value); prefixBytes += part.value.byteLength;
      }
      const prefixBuffer = Buffer.concat(chunks.map((chunk) => Buffer.from(chunk)), prefixBytes);
      const prefix = prefixBuffer.toString("utf8", 0, 512);
      if (/^\uFEFF?\s*(?:<!doctype\s+html|<html\b|<head\b|<body\b|<\?xml|<MPD\b)/i.test(prefix)) {
        throw new AppError("NO_STREAM", "The upstream response was not playable media", 502, true);
      }
      isPlaylist ||= /^\uFEFF?\s*#EXTM3U(?:\s|$)/i.test(prefix);
      if (isPlaylist && response.status === 206) {
        throw new AppError("NO_STREAM", "The upstream response was a partial HLS playlist", 502, true);
      }
      let skipped = 0;
      let offset = rememberedOffset;
      // ANV currently wraps MPEG-TS segments with a PNG header. Returning those
      // bytes unchanged makes native players decode an image instead of video.
      if (!isPlaylist && upstreamResult.url.hostname === "anv.to" && prefixBuffer.subarray(0, 8).equals(Buffer.from("89504e470d0a1a0a", "hex"))) {
        skipped = mpegTsOffset(prefixBuffer);
        if (skipped < 0) {
          throw new AppError("NO_STREAM", "The upstream segment has no valid video payload", 502, true);
        }
        offset = skipped;
        wrapperOffsets.set(upstream.toString(), offset, 5 * 60_000);
      }
      const signature = mediaSignature(prefixBuffer.subarray(skipped));
      if (!isPlaylist && /^(?:text\/html|application\/json)\b/i.test(contentType) && !signature) {
        throw new AppError("NO_STREAM", "The upstream response was not playable media", 502, true);
      }
      const normalizedType = !isPlaylist && /^(?:image\/|text\/html|application\/json)/i.test(contentType) ? ({ mpegts: "video/mp2t", mp4: "video/mp4", webm: "video/webm", ogg: "application/ogg" })[signature] : null;
      const outputHeaders = mediaHeaders(response.headers, { offset, skipped, contentType: normalizedType });
      response = new Response(new ReadableStream({
        start(controller) { controller.enqueue(prefixBuffer.subarray(skipped)); },
        async pull(controller) {
          try { const next = await reader.read(); if (next.done) { reader.releaseLock(); controller.close(); } else controller.enqueue(next.value); }
          catch (error) { reader.releaseLock(); controller.error(error); }
        },
        async cancel(reason) {
          try { await reader.cancel(reason); }
          finally { reader.releaseLock(); }
        },
      }), { status: response.status, headers: outputHeaders });
    } catch (error) {
      await reader.cancel(error).catch(() => {});
      reader.releaseLock();
      throw error;
    }
  }
  if (!isPlaylist) return { response, url: upstreamResult.url, isPlaylist: false };
  let text = (await readResponseBody(response, config.playlistLimit)).toString("utf8");
  if (!/^\uFEFF?\s*#EXTM3U(?:\s|$)/i.test(text)) {
    throw new AppError("NO_STREAM", "The upstream response was not a playable HLS playlist", 502, true);
  }
  if (preference.audio) text = selectHlsAudio(text, preference.audio).text;
  const allowed = (candidate) => {
    try {
      const parsed = new URL(candidate);
      return parsed.protocol === "https:" && config.mediaHosts.has(parsed.hostname.toLowerCase());
    } catch {
      return false;
    }
  };
  const childUrls = playlistChildUrls(text, upstreamResult.url);
  for (const child of childUrls) await assertSafeUrl(child, config.mediaHosts, { resolveDns });
  const rewritten = rewriteHlsPlaylist(text, upstreamResult.url, {
    proxyBaseUrl: config.publicBaseUrl || "https://localhost",
    referer: page.toString(),
    validateUrl: allowed,
  });
  return {
    response,
    url: upstreamResult.url,
    isPlaylist: true,
    body: Buffer.from(rewritten, "utf8"),
  };
}

export { copyUpstreamHeaders };
