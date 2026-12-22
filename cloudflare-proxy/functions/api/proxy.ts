interface Env {
  PROXY_TOKEN?: string;
  EXTRA_ALLOWED_HOSTS?: string;
  FETCH_DECODES_CONTENT_ENCODING?: string;
}

interface Context {
  request: Request;
  env: Env;
}

const BASE_ALLOWED_HOSTS = [
  "anihq.cc",
  "anizone.to",
  "vid-cdn.xyz",
  "anilight.live",
  "anikoto.cz",
  "anikototv.to",
  "anikototv.bz",
  "anicrush.su",
  "megaplay.buzz",
  "kaa.lt",
  "krussdomi.com",
  "anv.to",
  "123animehub.cc",
  "echovideo.ru",
  "voe.sx",
  "vidmoly.to",
  "vidmoly.net",
  "byse.sx",
];

const CORS_HEADERS = {
  "Access-Control-Allow-Origin": "*",
  "Access-Control-Allow-Methods": "GET, HEAD, OPTIONS",
  "Access-Control-Allow-Headers": "Authorization, Accept, Range, If-Range, If-None-Match, If-Modified-Since",
  "Access-Control-Expose-Headers": "Accept-Ranges, Content-Length, Content-Range, Content-Type, ETag, Last-Modified",
  "Access-Control-Max-Age": "86400",
  "X-Content-Type-Options": "nosniff",
};

const MAX_URL_LENGTH = 12_000;
const MAX_REFERER_LENGTH = 4_096;
const MAX_PLAYLIST_BYTES = 1_500_000;
const MAX_REWRITTEN_PLAYLIST_BYTES = 6_000_000;
const MAX_PLAYLIST_RESOURCES = 10_000;
const MAX_MEDIA_BYTES = 20 * 1024 * 1024 * 1024;
const MAX_REDIRECTS = 5;
const MAX_CONCURRENT_REQUESTS = 16;
const HEADER_TIMEOUT_MS = 20_000;
const STREAM_IDLE_TIMEOUT_MS = 30_000;
const REDIRECT_STATUSES = new Set([301, 302, 303, 307, 308]);
const DECODED_ENCODINGS = new Set(["gzip", "x-gzip", "deflate", "br"]);
const REPRESENTATION_HEADERS = new Set(["Content-Length", "Content-Range", "Accept-Ranges", "ETag"]);
const ATTRIBUTE_TAGS = new Set([
  "EXT-X-MEDIA", "EXT-X-STREAM-INF", "EXT-X-I-FRAME-STREAM-INF", "EXT-X-IMAGE-STREAM-INF",
  "EXT-X-KEY", "EXT-X-SESSION-KEY", "EXT-X-SESSION-DATA", "EXT-X-MAP", "EXT-X-START",
  "EXT-X-DATERANGE", "EXT-X-SERVER-CONTROL", "EXT-X-PART-INF", "EXT-X-PART",
  "EXT-X-PRELOAD-HINT", "EXT-X-RENDITION-REPORT", "EXT-X-SKIP",
]);
const REQUIRED_URI_TAGS = new Set([
  "EXT-X-I-FRAME-STREAM-INF", "EXT-X-IMAGE-STREAM-INF", "EXT-X-SESSION-KEY", "EXT-X-MAP",
  "EXT-X-PART", "EXT-X-PRELOAD-HINT", "EXT-X-RENDITION-REPORT",
]);
const USER_AGENT =
  "Mozilla/5.0 (Windows NT 10.0; Win64; x64) AppleWebKit/537.36 " +
  "(KHTML, like Gecko) Chrome/137.0.0.0 Safari/537.36";
let activeRequests = 0;

class RelayError extends Error {}

export async function onRequest({ request, env }: Context): Promise<Response> {
  if (request.method === "OPTIONS") return new Response(null, { status: 204, headers: CORS_HEADERS });
  if (request.method !== "GET" && request.method !== "HEAD") {
    return json({ error: "Method not allowed" }, 405, { Allow: "GET, HEAD, OPTIONS" });
  }

  if (!env.PROXY_TOKEN) return json({ error: "Relay is not configured" }, 503);
  if (!authorized(request, env.PROXY_TOKEN)) return json({ error: "Unauthorized" }, 401);

  const incoming = new URL(request.url);
  const allowedHosts = getAllowedHosts(env.EXTRA_ALLOWED_HOSTS);
  const target = parseAllowedUrl(incoming.searchParams.get("url"), allowedHosts);
  if (!target || target.origin === incoming.origin) return json({ error: "URL is missing or not allowed" }, 400);

  const referer = parseReferer(incoming.searchParams.get("referer"), target, allowedHosts);
  if (!referer) return json({ error: "Referer is not allowed" }, 400);
  if (activeRequests >= MAX_CONCURRENT_REQUESTS) {
    return json({ error: "Too many concurrent media requests" }, 429, { "Retry-After": "1" });
  }

  const transfer = openTransfer(request.signal);
  let reader: ReadableStreamDefaultReader<Uint8Array> | undefined;
  let response: Response | undefined;
  try {
    const headers = upstreamHeaders(request, referer);
    const upstream = await fetchFollowingRedirects(target, request.method, headers, allowedHosts, incoming.origin, transfer.signal);
    response = upstream.response;
    if (!response.ok && response.status !== 304 && response.status !== 416) {
      throw new RelayError("The media provider is unavailable");
    }
    if (response.status === 416) {
      cancelBody(response);
      transfer.finish();
      return passthrough(response, null);
    }
    if (/\.mpd$/i.test(upstream.url.pathname) || /application\/dash\+xml/i.test(response.headers.get("Content-Type") || "")) {
      throw new RelayError("DASH manifests are not supported by this relay");
    }
    if (Number(response.headers.get("Content-Length")) > MAX_MEDIA_BYTES) {
      throw new RelayError("Media response is too large");
    }
    if (hasContentEncoding(response)) {
      if (response.status === 206) throw new RelayError("Encoded byte ranges are not supported");
      const supported = contentEncoding(response).split(/\s*,\s*/).every((encoding) => DECODED_ENCODINGS.has(encoding));
      if (!supported) throw new RelayError("The media provider returned an unsupported content encoding");
      if (env.FETCH_DECODES_CONTENT_ENCODING !== "true") {
        throw new RelayError("Upstream content decoding has not been verified for this relay");
      }
    }
    if (request.method === "HEAD" || response.status === 204 || response.status === 205 || response.status === 304 || !response.body) {
      cancelBody(response);
      transfer.finish();
      return passthrough(response, null);
    }

    reader = response.body.getReader();
    let playlist = isPlaylist(upstream.url, response);
    let prefix: Uint8Array[] = [];
    if (!playlist) {
      const peek = await peekBody(reader, transfer.signal);
      playlist = peek.playlist;
      prefix = peek.chunks;
    }
    if (playlist) {
      if (response.status !== 200) throw new RelayError("Partial playlists are not supported");
      const body = await readPlaylist(response, reader, prefix, transfer.signal);
      const playlist = rewritePlaylist(body, upstream.url, referer, incoming, allowedHosts);
      const responseHeaders = new Headers(CORS_HEADERS);
      responseHeaders.set("Content-Type", "application/vnd.apple.mpegurl; charset=utf-8");
      responseHeaders.set("Cache-Control", "no-store");
      transfer.finish();
      return new Response(playlist, { status: 200, headers: responseHeaders });
    }

    return passthrough(response, streamMedia(reader, prefix, transfer));
  } catch (error) {
    if (reader) cancelReader(reader);
    else if (response) cancelBody(response);
    transfer.abort();
    return json({ error: error instanceof RelayError ? error.message : "Upstream request failed" }, 502);
  }
}

function openTransfer(clientSignal: AbortSignal) {
  activeRequests++;
  const controller = new AbortController();
  let timer: ReturnType<typeof setTimeout>;
  let finished = false;
  const onClientAbort = () => controller.abort(new RelayError("Request cancelled"));
  const finish = () => {
    if (finished) return;
    finished = true;
    clearTimeout(timer);
    clientSignal.removeEventListener("abort", onClientAbort);
    controller.signal.removeEventListener("abort", finish);
    activeRequests--;
  };
  const arm = (ms: number) => {
    clearTimeout(timer);
    timer = setTimeout(() => controller.abort(new RelayError("Upstream request timed out")), ms);
  };
  const abort = () => {
    controller.abort(new RelayError("Upstream request cancelled"));
    finish();
  };
  controller.signal.addEventListener("abort", finish, { once: true });
  clientSignal.addEventListener("abort", onClientAbort, { once: true });
  arm(HEADER_TIMEOUT_MS);
  if (clientSignal.aborted) onClientAbort();
  return { signal: controller.signal, arm, finish, abort };
}

function withSignal<T>(work: Promise<T>, signal: AbortSignal): Promise<T> {
  return new Promise((resolve, reject) => {
    const onAbort = () => {
      signal.removeEventListener("abort", onAbort);
      reject(signal.reason);
    };
    signal.addEventListener("abort", onAbort, { once: true });
    work.then(resolve, reject).finally(() => signal.removeEventListener("abort", onAbort));
    if (signal.aborted) onAbort();
  });
}

function cancelReader(reader: ReadableStreamDefaultReader<Uint8Array>): void {
  // Cancellation is best effort; a stalled upstream must not retain a relay slot.
  void reader.cancel().catch(() => {});
}

function cancelBody(response: Response): void {
  void response.body?.cancel().catch(() => {});
}

function authorized(request: Request, secret: string): boolean {
  const authorization = request.headers.get("Authorization");
  return authorization === `Bearer ${secret}`;
}

function getAllowedHosts(extra = ""): string[] {
  const additional = extra
    .split(",")
    .map((host) => host.trim().toLowerCase().replace(/^\.+|\.+$/g, ""))
    .filter(isAllowedHostConfig);
  return [...BASE_ALLOWED_HOSTS, ...additional];
}

function isAllowedHostConfig(host: string): boolean {
  if (host.length > 253 || !host.includes(".") || /^(?:\d{1,3}\.){3}\d{1,3}$/.test(host)) return false;
  return host.split(".").every((label) =>
    label.length > 0 && label.length <= 63 &&
    /^[a-z0-9](?:[a-z0-9-]*[a-z0-9])?$/.test(label)
  );
}

function parseAllowedUrl(raw: string | null, allowedHosts: string[]): URL | null {
  if (!raw || raw.length > MAX_URL_LENGTH || /[\u0000-\u0020\u007f\\]/.test(raw)) return null;
  let url: URL;
  try {
    url = new URL(raw);
  } catch {
    return null;
  }
  if (
    url.protocol !== "https:" ||
    url.username ||
    url.password ||
    url.port ||
    !hostAllowed(url.hostname, allowedHosts)
  ) {
    return null;
  }
  url.hostname = url.hostname.replace(/\.$/, "");
  url.hash = "";
  return url;
}

function parseReferer(raw: string | null, target: URL, allowedHosts: string[]): URL | null {
  if (!raw) return new URL(`${target.origin}/`);
  if (raw.length > MAX_REFERER_LENGTH) return null;
  return parseAllowedUrl(raw, allowedHosts);
}

function hostAllowed(hostname: string, allowedHosts: string[]): boolean {
  const host = hostname.toLowerCase().replace(/\.$/, "");
  return allowedHosts.some((allowed) => host === allowed || host.endsWith(`.${allowed}`));
}

function upstreamHeaders(request: Request, referer: URL): Headers {
  const headers = new Headers({
    "User-Agent": USER_AGENT,
    Accept: request.headers.get("Accept") || "*/*",
    "Accept-Encoding": "identity",
    Referer: referer.href,
    Origin: referer.origin,
  });
  for (const name of ["Range", "If-Range", "If-None-Match", "If-Modified-Since"]) {
    const value = request.headers.get(name);
    if (value) headers.set(name, value);
  }
  return headers;
}

async function fetchFollowingRedirects(
  initial: URL,
  method: string,
  headers: Headers,
  allowedHosts: string[],
  relayOrigin: string,
  signal: AbortSignal
): Promise<{ response: Response; url: URL }> {
  let current = initial;
  for (let redirects = 0; redirects <= MAX_REDIRECTS; redirects++) {
    signal.throwIfAborted();
    const pending = fetch(current, { method, headers, redirect: "manual", credentials: "omit", signal }).then((response) => {
      if (signal.aborted) cancelBody(response);
      return response;
    });
    const response = await withSignal(pending, signal);
    if (response.status === 304 || response.status < 300 || response.status > 399) return { response, url: current };
    const location = response.headers.get("Location");
    cancelBody(response);
    if (!REDIRECT_STATUSES.has(response.status) || !location || redirects === MAX_REDIRECTS) {
      throw new RelayError("The upstream redirect chain is not allowed");
    }
    let next: URL | null = null;
    if (location.length <= MAX_URL_LENGTH && !/[\u0000-\u0020\u007f\\]/.test(location)) {
      try {
        next = parseAllowedUrl(new URL(location, current).href, allowedHosts);
      } catch {
        throw new RelayError("The upstream redirect destination is not allowed");
      }
    }
    if (!next || next.origin === relayOrigin) throw new RelayError("The upstream redirect destination is not allowed");
    current = next;
  }
  throw new RelayError("The upstream redirect chain is not allowed");
}

function isPlaylist(url: URL, response: Response): boolean {
  const contentType = response.headers.get("Content-Type")?.toLowerCase() || "";
  return /\.m3u8?$/i.test(url.pathname) || /mpegurl|m3u8/.test(contentType);
}

async function peekBody(reader: ReadableStreamDefaultReader<Uint8Array>, signal: AbortSignal): Promise<{ playlist: boolean; chunks: Uint8Array[] }> {
  const chunks: Uint8Array[] = [];
  const prefix = new Uint8Array(512);
  let length = 0;
  while (length < prefix.length) {
    const part = await withSignal(reader.read(), signal);
    if (part.done) break;
    chunks.push(part.value);
    const take = Math.min(part.value.byteLength, prefix.length - length);
    prefix.set(part.value.subarray(0, take), length);
    length += take;
    const text = new TextDecoder().decode(prefix.subarray(0, length)).replace(/^\uFEFF/, "").trimStart();
    if (/^#EXTM3U(?:\s|$)/i.test(text)) return { playlist: true, chunks };
    if (text && !"#EXTM3U".startsWith(text.toUpperCase()) && !/^\uFFFD+$/.test(text)) return { playlist: false, chunks };
  }
  if (length === prefix.length) throw new RelayError("The upstream response has an unsupported prefix");
  return { playlist: false, chunks };
}

async function readPlaylist(
  response: Response,
  reader: ReadableStreamDefaultReader<Uint8Array>,
  prefix: Uint8Array[],
  signal: AbortSignal
): Promise<string> {
  if (Number(response.headers.get("Content-Length")) > MAX_PLAYLIST_BYTES) throw new RelayError("Playlist is too large");
  let length = 0;
  const text: string[] = [];
  const decoder = new TextDecoder("utf-8", { fatal: true });
  const append = (chunk: Uint8Array) => {
    length += chunk.byteLength;
    if (length > MAX_PLAYLIST_BYTES) throw new RelayError("Playlist is too large");
    text.push(decoder.decode(chunk, { stream: true }));
  };
  for (const chunk of prefix) append(chunk);
  while (true) {
    const part = await withSignal(reader.read(), signal);
    if (part.done) break;
    append(part.value);
  }
  reader.releaseLock();
  text.push(decoder.decode());
  const body = text.join("");
  if (!/^\uFEFF?\s*#EXTM3U(?:\s|$)/i.test(body)) throw new RelayError("The upstream response is not an HLS playlist");
  if (/[\u0000-\u0008\u000b\u000c\u000e-\u001f\u007f-\u009f\u2028\u2029]/.test(body)) {
    throw new RelayError("Playlist contains unsupported control characters");
  }
  return body;
}

function rewritePlaylist(
  body: string,
  playlistUrl: URL,
  referer: URL,
  requestUrl: URL,
  allowedHosts: string[]
): string {
  let resources = 0;
  let outputBytes = 0;
  const encoder = new TextEncoder();
  const rewrite = (raw: string) => {
    if (++resources > MAX_PLAYLIST_RESOURCES) throw new RelayError("Playlist has too many resources");
    return proxyUrl(raw, playlistUrl, referer, requestUrl, allowedHosts);
  };
  return body.split(/\r\n|\r|\n/).map((line) => {
    const trimmed = line.trim();
    const output = !trimmed ? line : trimmed.startsWith("#") ? rewriteAttributes(line, rewrite) : rewrite(trimmed);
    outputBytes += encoder.encode(output).byteLength + 1;
    if (outputBytes > MAX_REWRITTEN_PLAYLIST_BYTES) throw new RelayError("Rewritten playlist is too large");
    return output;
  }).join("\n");
}

interface Attribute {
  name: string;
  value: string;
  start: number;
  end: number;
  quoted: boolean;
}

function rewriteAttributes(line: string, rewrite: (raw: string) => string): string {
  const match = line.match(/^\s*#(EXT[^:\s]*):(.*)$/i);
  if (!match) {
    if (/^\s*#EXT/i.test(line) && /URI\s*=/i.test(line)) throw new RelayError("Playlist attributes are malformed");
    return line;
  }
  const tag = match[1].toUpperCase();
  // Variables and steering can introduce new destinations after this rewrite.
  if (tag === "EXT-X-DEFINE" || tag === "EXT-X-CONTENT-STEERING") throw new RelayError("Playlist URL indirection is not supported");
  const payload = match[2];
  if (!ATTRIBUTE_TAGS.has(tag) && !/^\s*[A-Z0-9-]+\s*=/i.test(payload)) {
    if (tag.startsWith("EXT-X-") && /URI\s*=/i.test(payload)) throw new RelayError("Playlist attributes are malformed");
    return line;
  }
  const attributes = parseAttributes(payload);
  if (attributes.some((attribute) => attribute.name === "X-ASSET-LIST")) throw new RelayError("Playlist URL indirection is not supported");
  const uri = attributes.find((attribute) => attribute.name === "URI");
  const method = attributes.find((attribute) => attribute.name === "METHOD")?.value.toUpperCase();
  if ((REQUIRED_URI_TAGS.has(tag) || tag === "EXT-X-KEY" && method !== "NONE") && !uri) {
    throw new RelayError("Playlist resource URI is missing");
  }
  let output = payload;
  for (const attribute of attributes.reverse()) {
    // Some HLS clients search for URI= without checking its attribute boundary.
    if (!attribute.name.endsWith("URI")) continue;
    if (!attribute.quoted) throw new RelayError("Playlist resource URI must be quoted");
    output = output.slice(0, attribute.start) + rewrite(attribute.value) + output.slice(attribute.end);
  }
  return line.slice(0, line.length - payload.length) + output;
}

function parseAttributes(payload: string): Attribute[] {
  const attributes: Attribute[] = [];
  const names = new Set<string>();
  let offset = 0;
  while (offset < payload.length) {
    const head = payload.slice(offset).match(/^\s*([A-Z0-9-]+)\s*=\s*/i);
    if (!head) throw new RelayError("Playlist attributes are malformed");
    const name = head[1].toUpperCase();
    if (names.has(name)) throw new RelayError("Playlist attributes are ambiguous");
    names.add(name);
    offset += head[0].length;
    const quote = payload[offset] === '"' || payload[offset] === "'" ? payload[offset++] : "";
    const start = offset;
    const delimiter = payload.indexOf(quote || ",", offset);
    if (quote && delimiter < 0) throw new RelayError("Playlist attributes are malformed");
    const end = delimiter < 0 ? payload.length : delimiter;
    const value = payload.slice(start, end);
    if (!value.length && !quote) throw new RelayError("Playlist attributes are empty");
    if ((!quote && /["']/.test(value)) || (quote === "'" && !name.endsWith("URI"))) {
      throw new RelayError("Playlist attribute quoting is ambiguous");
    }
    attributes.push({ name, value, start, end, quoted: Boolean(quote) });
    offset = end + (quote ? 1 : 0);
    while (/\s/.test(payload[offset] || "") && offset < payload.length) offset++;
    if (offset === payload.length) break;
    if (payload[offset++] !== "," || offset === payload.length) throw new RelayError("Playlist attributes are malformed");
  }
  if (!attributes.length) throw new RelayError("Playlist attributes are empty");
  return attributes;
}

function proxyUrl(
  raw: string,
  playlistUrl: URL,
  referer: URL,
  requestUrl: URL,
  allowedHosts: string[]
): string {
  if (!raw || raw.startsWith("#") || raw.length > MAX_URL_LENGTH || /[\u0000-\u0020\u007f\\]/.test(raw) || raw.includes("{$")) {
    throw new RelayError("Playlist contains an unsafe resource URI");
  }
  let target: URL;
  try {
    target = new URL(raw, playlistUrl);
  } catch {
    throw new RelayError("Playlist contains an unsafe resource URI");
  }
  target.hostname = target.hostname.replace(/\.$/, "");
  if (target.origin === requestUrl.origin) {
    if (target.pathname !== "/api/proxy" || target.username || target.password ||
      target.searchParams.getAll("url").length !== 1 || target.searchParams.getAll("referer").length > 1 ||
      [...target.searchParams.keys()].some((key) => key !== "url" && key !== "referer")) {
      throw new RelayError("Playlist contains an unsafe relay URI");
    }
    const wrapped = parseAllowedUrl(target.searchParams.get("url"), allowedHosts);
    const wrappedReferer = target.searchParams.get("referer");
    if (!wrapped || wrapped.origin === requestUrl.origin ||
      wrappedReferer !== null && !parseReferer(wrappedReferer, wrapped, allowedHosts)) {
      throw new RelayError("Playlist contains an unsafe relay URI");
    }
    target = wrapped;
  }
  const allowed = parseAllowedUrl(target.href, allowedHosts);
  if (!allowed) throw new RelayError("Playlist contains an unsafe resource URI");
  const proxy = new URL("/api/proxy", requestUrl.origin);
  proxy.searchParams.set("url", allowed.href);
  proxy.searchParams.set("referer", referer.href);
  return proxy.href;
}

function streamMedia(
  reader: ReadableStreamDefaultReader<Uint8Array>,
  prefix: Uint8Array[],
  transfer: ReturnType<typeof openTransfer>
): ReadableStream<Uint8Array> {
  let length = 0;
  let index = 0;
  let closed = false;
  let onAbort: () => void;
  const finish = () => {
    if (closed) return;
    closed = true;
    transfer.signal.removeEventListener("abort", onAbort);
    transfer.finish();
  };
  return new ReadableStream<Uint8Array>({
    start(controller) {
      onAbort = () => {
        if (closed) return;
        controller.error(transfer.signal.reason);
        cancelReader(reader);
        finish();
      };
      transfer.signal.addEventListener("abort", onAbort, { once: true });
      transfer.arm(STREAM_IDLE_TIMEOUT_MS);
      if (transfer.signal.aborted) onAbort();
    },
    async pull(controller) {
      if (closed) return;
      try {
        const part = index < prefix.length ? { done: false, value: prefix[index++] } : await withSignal(reader.read(), transfer.signal);
        if (closed) return;
        if (part.done) {
          reader.releaseLock();
          finish();
          controller.close();
          return;
        }
        length += part.value.byteLength;
        if (length > MAX_MEDIA_BYTES) throw new RelayError("Media response is too large");
        controller.enqueue(part.value);
        transfer.arm(STREAM_IDLE_TIMEOUT_MS);
      } catch (error) {
        if (closed) return;
        controller.error(error);
        cancelReader(reader);
        finish();
        transfer.abort();
      }
    },
    cancel() {
      cancelReader(reader);
      finish();
      transfer.abort();
    },
  });
}

function hasContentEncoding(response: Response): boolean {
  const encoding = contentEncoding(response);
  return Boolean(encoding && encoding !== "identity");
}

function contentEncoding(response: Response): string {
  return response.headers.get("Content-Encoding")?.trim().toLowerCase() || "";
}

function passthrough(upstream: Response, body: ReadableStream<Uint8Array> | null): Response {
  const headers = new Headers(CORS_HEADERS);
  const encoded = hasContentEncoding(upstream);
  const names = upstream.status === 416 ? ["Content-Range", "ETag", "Last-Modified"] : [
    "Accept-Ranges",
    "Content-Length",
    "Content-Range",
    "Content-Type",
    "ETag",
    "Last-Modified",
  ];
  for (const name of names) {
    const value = upstream.headers.get(name);
    const unsatisfiedRange = upstream.status === 416 && name === "Content-Range";
    if (unsatisfiedRange && !/^bytes \*\/\d+$/i.test(value || "")) continue;
    // Decoding changes byte offsets and validators. A discarded 416 error body
    // does not change its valid unsatisfied range for the selected resource.
    if (encoded && REPRESENTATION_HEADERS.has(name) && !unsatisfiedRange) continue;
    if (value) headers.set(name, value);
  }
  headers.set("Cache-Control", "no-store");
  return new Response(body, {
    status: upstream.status,
    headers,
  });
}

function json(data: { error: string }, status: number, extraHeaders: Record<string, string> = {}): Response {
  const headers = new Headers(CORS_HEADERS);
  headers.set("Content-Type", "application/json; charset=utf-8");
  headers.set("Cache-Control", "no-store");
  for (const [name, value] of Object.entries(extraHeaders)) headers.set(name, value);
  return new Response(JSON.stringify(data), { status, headers });
}
