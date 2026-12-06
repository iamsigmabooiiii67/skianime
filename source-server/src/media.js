import { AppError } from "./errors.js";
import { safeFetch, readResponseBody } from "./http.js";
import { assertSafeUrl } from "./security.js";
import { expiresAtFromUrl, qualityListFromHls, selectHlsVariant } from "./providers/common.js";
import { fixedHeaders, noStream } from "./providers/support.js";
import { selectHlsAudio, markAudioPage } from "./hls-audio.js";

export function mediaSignature(buffer) {
  if (buffer.length >= 8 && ["ftyp", "styp", "moov", "moof", "mdat"].includes(buffer.toString("ascii", 4, 8))) return "mp4";
  if (buffer.length >= 4 && buffer.readUInt32BE(0) === 0x1a45dfa3) return "webm";
  if (buffer.length >= 188 && buffer[0] === 0x47 && (buffer.length < 377 || buffer[188] === 0x47)) return "mpegts";
  if (buffer.length >= 4 && buffer.toString("ascii", 0, 4) === "OggS") return "ogg";
  if (buffer.length >= 12 && buffer.toString("ascii", 0, 4) === "RIFF" && buffer.toString("ascii", 8, 12) === "AVI ") return "avi";
  return null;
}

export async function readPrefix(response, limit = 4096) {
  if (!response.body) return Buffer.alloc(0);
  const reader = response.body.getReader();
  const chunks = [];
  let size = 0;
  try {
    while (size < limit) {
      const { value, done } = await reader.read();
      if (done) break;
      const chunk = Buffer.from(value).subarray(0, limit - size);
      chunks.push(chunk); size += chunk.length;
    }
  } finally { await reader.cancel().catch(() => {}); reader.releaseLock(); }
  return Buffer.concat(chunks, size);
}

export function hlsChildren(text, base) {
  const urls = [];
  for (const raw of text.split(/\r?\n/)) {
    const line = raw.trim();
    if (line && !line.startsWith("#")) urls.push(new URL(line, base).toString());
    if (/^#EXT/i.test(line)) for (const m of line.matchAll(/\bURI="([^"]+)"/gi)) urls.push(new URL(m[1], base).toString());
  }
  return [...new Set(urls)];
}

export function assertHlsAudio(text, audio) {
  const groups = new Map();
  for (const line of text.split(/\r?\n/)) {
    if (!/^#EXT-X-MEDIA:.*\bTYPE=AUDIO\b/i.test(line)) continue;
    const attrs = Object.fromEntries([...line.matchAll(/([A-Z-]+)=(?:"([^"]*)"|([^,]*))/gi)].map((m) => [m[1].toUpperCase(), m[2] ?? m[3]]));
    const language = `${attrs.LANGUAGE || ""} ${attrs.NAME || ""}`;
    const kind = /\b(?:ja(?:-jp)?|jpn|japanese|original)\b/i.test(language) ? "sub" : /\b(?:en(?:-us)?|eng|english)\b/i.test(language) ? "dub" : null;
    const tracks = groups.get(attrs["GROUP-ID"]) || [];
    tracks.push({ kind, default: attrs.DEFAULT === "YES" });
    groups.set(attrs["GROUP-ID"], tracks);
  }
  for (const tracks of groups.values()) {
    const selected = tracks.filter((item) => item.default);
    if (selected.length && selected.some((item) => item.kind && item.kind !== audio)) throw noStream();
    if (tracks.every((item) => item.kind && item.kind !== audio)) throw noStream();
  }
}

// Validate bytes, not a URL suffix or a host's claimed Content-Type.
export async function probeDirectMedia(value, pageUrl, input, context, options = {}) {
  const { signal, mediaHosts, maxRedirects = 3 } = context;
  const { fetchImpl = fetch, resolveDns = true, headers = {} } = options;
  const url = await assertSafeUrl(value, mediaHosts, { resolveDns });
  const suspectedPlaylist = /\.m3u8?(?:$|\?)/i.test(url.pathname);
  const result = await safeFetch(url, { allowedHosts: mediaHosts, fetchImpl, resolveDns, signal, maxRedirects,
    headers: fixedHeaders(pageUrl, { ...headers, ...(!suspectedPlaylist ? { Range: "bytes=0-4095" } : {}) }),
  });
  const response = result.response;
  if (!response.ok) { await response.body?.cancel().catch(() => {}); throw noStream(); }
  const type = response.headers.get("content-type") || "";
  const playlist = suspectedPlaylist || /mpegurl/i.test(type);
  if (playlist) {
    const body = await readResponseBody(response, 2 * 1024 * 1024);
    let text = body.toString("utf8");
    if (!/^\uFEFF?\s*#EXTM3U(?:\s|$)/.test(text) || !/#EXT(?:INF|-X-STREAM-INF):/i.test(text)) throw noStream();
    const selection = selectHlsAudio(text, input.audio, { requireEvidence: context.requireAudioEvidence });
    text = selection.text;
    for (const child of hlsChildren(text, result.url)) await assertSafeUrl(child, mediaHosts, { resolveDns });
    const qualities = qualityListFromHls(text);
    // A video rendition alone loses audio/subtitles when a master uses separate tracks.
    const variant = !/\b(?:AUDIO|SUBTITLES)="/i.test(text) && input.quality && input.quality !== "default" ? selectHlsVariant(text, result.url, input.quality) : null;
    let final = result.url.toString();
    if (variant) {
      await assertSafeUrl(variant.url, mediaHosts, { resolveDns });
      final = variant.url;
    }
    return { url: final, pageUrl: selection.selected ? markAudioPage(pageUrl, input.audio) : pageUrl, kind: "hls", audio: input.audio, qualities, expiresAt: expiresAtFromUrl(final) };
  }
  const prefix = await readPrefix(response);
  if (/^\uFEFF?\s*#EXTM3U(?:\s|$)/.test(prefix.toString("utf8"))) {
    // Extensionless manifests sometimes use application/octet-stream.
    const retry = await safeFetch(result.url, { allowedHosts: mediaHosts, fetchImpl, resolveDns, signal, maxRedirects, headers: fixedHeaders(pageUrl, headers) });
    if (!retry.response.ok) { await retry.response.body?.cancel().catch(() => {}); throw noStream(); }
    let text = (await readResponseBody(retry.response, 2 * 1024 * 1024)).toString("utf8");
    if (!/^\uFEFF?\s*#EXTM3U(?:\s|$)/.test(text) || !/#EXT(?:INF|-X-STREAM-INF):/i.test(text)) throw noStream();
    const selection = selectHlsAudio(text, input.audio, { requireEvidence: context.requireAudioEvidence });
    text = selection.text;
    for (const child of hlsChildren(text, retry.url)) await assertSafeUrl(child, mediaHosts, { resolveDns });
    return { url: retry.url.toString(), pageUrl: selection.selected ? markAudioPage(pageUrl, input.audio) : pageUrl, kind: "hls", audio: input.audio, qualities: qualityListFromHls(text), expiresAt: expiresAtFromUrl(retry.url) };
  }
  if (!mediaSignature(prefix)) throw noStream();
  if (context.requireAudioEvidence) throw noStream();
  return { url: result.url.toString(), pageUrl, kind: "progressive", audio: input.audio, qualities: [], expiresAt: expiresAtFromUrl(result.url) };
}

export async function finishStream(provider, sources, pageUrl, subtitles, input, context, options) {
  for (const source of sources.slice(0, 6)) {
    context.signal?.throwIfAborted();
    try {
      const stream = await probeDirectMedia(source.url, pageUrl, input, context, options);
      const tracks = [];
      for (const track of subtitles || []) {
        try { await assertSafeUrl(track.url, context.mediaHosts, { resolveDns: options?.resolveDns !== false }); tracks.push(track); } catch { /* Optional track. */ }
      }
      return { provider: { id: provider.id, name: provider.name }, stream: { ...stream, subtitles: tracks } };
    } catch (error) {
      if (context.signal?.aborted) throw error;
      if (error instanceof AppError && error.code === "UNSAFE_URL") continue;
    }
  }
  throw noStream();
}
