import test from "node:test";
import assert from "node:assert/strict";
import http from "node:http";
import dns from "node:dns/promises";
import { once } from "node:events";
import { brotliCompressSync, deflateSync, gzipSync } from "node:zlib";
import { createServer } from "../src/server.js";
import { loadConfig } from "../src/config.js";
import { clearDnsCacheForTests } from "../src/security.js";

const TOKEN = "fixture-relay-token";
const APP_USER_AGENT = "ski-animeapp/1.1";
const PAGE = "https://provider.example/watch/1";
const config = loadConfig({
  SOURCE_PROXY_TOKEN: TOKEN,
  PUBLIC_BASE_URL: "https://relay.example",
  MEDIA_HOST_ALLOWLIST: "media.example,cdn.media.example",
});
const provider = { id: "fixture", siteHosts: new Set(["provider.example"]), implemented: true };
const appHeaders = { "User-Agent": APP_USER_AGENT, Authorization: `Bearer ${TOKEN}` };

async function listen(t, server) {
  server.listen(0, "127.0.0.1");
  await once(server, "listening");
  t.after(() => new Promise((resolve) => {
    server.closeAllConnections();
    server.close(resolve);
  }));
  return `http://127.0.0.1:${server.address().port}`;
}

async function start(t, options = {}) {
  const logs = [];
  const server = createServer({
    config,
    providers: new Map([[provider.id, provider]]),
    logger: { info: (value) => logs.push(JSON.parse(value)) },
    relayOptions: { resolveDns: false },
    ...options,
  });
  return { base: await listen(t, server), logs };
}

async function fixture(t, handler, options = {}) {
  const requests = [];
  const upstream = await listen(t, http.createServer((request, response) => {
    requests.push({ url: request.url, method: request.method, headers: request.headers });
    handler(request, response);
  }));
  const fetches = [];
  const app = await start(t, {
    fetchImpl: (url, init) => {
      fetches.push({ url: String(url), ...init });
      // Keep real fetch decoding and streaming, but route every approved host
      // to a loopback fixture after the relay's URL/redirect checks have run.
      return fetch(new URL(`${url.pathname}${url.search}`, upstream), init);
    },
    ...options,
  });
  return { ...app, requests, fetches };
}

function proxyUrl(base, upstream = "https://media.example/video.mp4", referer = PAGE) {
  const url = new URL("/api/proxy", base);
  url.searchParams.set("url", upstream);
  url.searchParams.set("referer", referer);
  return url;
}

function open(url, { method = "GET", headers = appHeaders } = {}) {
  let request;
  const response = new Promise((resolve, reject) => {
    request = http.request(url, { method, headers, agent: false }, resolve);
    request.on("error", reject);
    request.end();
  });
  return { request, response };
}

async function collect(response) {
  const chunks = [];
  for await (const chunk of response) chunks.push(chunk);
  return { status: response.statusCode, headers: response.headers, body: Buffer.concat(chunks) };
}

async function request(url, options) {
  return collect(await open(url, options).response);
}

function manualTimers() {
  const pending = new Set();
  return {
    pending,
    setTimeout(fn, ms) {
      const timer = { fn, ms };
      pending.add(timer);
      return timer;
    },
    clearTimeout(timer) { pending.delete(timer); },
    fire(ms) {
      const timer = [...pending].find((item) => item.ms === ms);
      assert.ok(timer, `no pending ${ms}ms timer`);
      pending.delete(timer);
      timer.fn();
    },
  };
}

for (const [path, type, body] of [
  ["video.mp4", "video/mp4", Buffer.alloc(16_384, 0x11)],
  ["captions.vtt", "text/vtt; charset=utf-8", Buffer.from("WEBVTT\n\n00:00.000 --> 00:01.000\nA subtitle\n")],
]) {
  test(`HTTP proxy relays ${path} with matching identity headers and bytes`, { timeout: 5_000 }, async (t) => {
    const { base, requests } = await fixture(t, (_req, res) => {
      res.writeHead(200, {
        "Content-Type": type, "Content-Length": body.length, "Accept-Ranges": "bytes",
        ETag: '"identity"', "Last-Modified": "Wed, 01 Jan 2025 00:00:00 GMT",
        "Cache-Control": "public, max-age=60", Expires: "Wed, 01 Jan 2031 00:00:00 GMT",
        "Set-Cookie": "upstream-private=value", "X-Upstream-Private": "hidden",
      });
      res.end(body);
    });
    const result = await request(proxyUrl(base, `https://media.example/${path}`), {
      headers: { ...appHeaders, "X-Request-ID": "fixture-request", Origin: "https://client.example" },
    });
    assert.equal(result.status, 200);
    assert.deepEqual(result.body, body);
    assert.equal(result.headers["content-length"], String(body.length));
    assert.equal(result.headers["content-type"], type);
    assert.equal(result.headers["accept-ranges"], "bytes");
    assert.equal(result.headers.etag, '"identity"');
    assert.equal(result.headers["last-modified"], "Wed, 01 Jan 2025 00:00:00 GMT");
    assert.equal(result.headers["cache-control"], "public, max-age=60");
    assert.equal(result.headers.expires, "Wed, 01 Jan 2031 00:00:00 GMT");
    assert.equal(result.headers["x-content-type-options"], "nosniff");
    assert.equal(result.headers["x-request-id"], "fixture-request");
    assert.equal(result.headers["set-cookie"], undefined);
    assert.equal(result.headers["x-upstream-private"], undefined);
    assert.equal(requests[0].headers.authorization, undefined);
    assert.equal(requests[0].headers.referer, PAGE);
    assert.equal(requests[0].headers.origin, "https://provider.example");
    assert.equal(requests[0].headers["accept-encoding"], "identity");
  });
}

for (const [encoding, compress] of [["gzip", gzipSync], ["deflate", deflateSync], ["br", brotliCompressSync]]) {
  for (const [path, type, body] of [
    ["video.mp4", "video/mp4", Buffer.alloc(5_200, 0x11)],
    ["captions.vtt", "text/vtt", Buffer.from(`WEBVTT\n\n${"subtitle text\n".repeat(400)}`)],
  ]) {
    test(`HTTP proxy strips ${encoding} wire metadata from decoded ${path}`, { timeout: 5_000 }, async (t) => {
      const encoded = compress(body);
      const { base, requests } = await fixture(t, (_req, res) => {
        res.writeHead(200, {
          "Content-Type": type, "Content-Encoding": encoding, "Content-Length": encoded.length,
          "Content-Range": `bytes 0-${encoded.length - 1}/${encoded.length}`,
          "Accept-Ranges": "bytes", ETag: '"encoded"',
        });
        res.end(encoded);
      });
      const result = await request(proxyUrl(base, `https://media.example/${path}`));
      assert.equal(result.status, 200);
      assert.deepEqual(result.body, body);
      assert.equal(result.headers["content-type"], type);
      for (const name of ["content-encoding", "content-length", "content-range", "accept-ranges", "etag"]) {
        assert.equal(result.headers[name], undefined, name);
      }
      assert.equal(requests[0].headers["accept-encoding"], "identity");
    });
  }
}

test("HTTP proxy streams media before upstream EOF", { timeout: 5_000 }, async (t) => {
  const started = Promise.withResolvers();
  const first = Buffer.alloc(8_192, 0x11);
  const tail = Buffer.from("tail");
  const { base } = await fixture(t, (_req, res) => {
    res.writeHead(200, { "Content-Type": "video/mp4" });
    res.write(first);
    started.resolve(res);
  });
  const response = await open(proxyUrl(base)).response;
  const firstChunk = once(response, "data");
  const body = collect(response);
  const [chunk] = await firstChunk;
  assert.ok(chunk.length > 0);
  assert.deepEqual(chunk, first.subarray(0, chunk.length));
  (await started.promise).end(tail);
  assert.deepEqual((await body).body, Buffer.concat([first, tail]));
});

test("HTTP proxy forwards identity 206 and HEAD range metadata", { timeout: 5_000 }, async (t) => {
  const bytes = Buffer.from("56789");
  const { base, requests } = await fixture(t, (_req, res) => {
    res.writeHead(206, {
      "Content-Type": "video/mp4", "Content-Length": bytes.length,
      "Content-Range": "bytes 5-9/20", "Accept-Ranges": "bytes", ETag: '"version"',
    });
    res.end(bytes);
  });
  for (const method of ["GET", "HEAD"]) {
    const result = await request(proxyUrl(base), {
      method, headers: { ...appHeaders, Range: "bytes=5-9", "If-Range": '"version"' },
    });
    assert.equal(result.status, 206);
    assert.equal(result.headers["content-length"], "5");
    assert.equal(result.headers["content-range"], "bytes 5-9/20");
    assert.equal(result.headers["accept-ranges"], "bytes");
    assert.equal(result.headers.etag, '"version"');
    assert.deepEqual(result.body, method === "GET" ? bytes : Buffer.alloc(0));
  }
  assert.deepEqual(requests.map((item) => item.method), ["GET", "HEAD"]);
  for (const item of requests) {
    assert.equal(item.headers.range, "bytes=5-9");
    assert.equal(item.headers["if-range"], '"version"');
    assert.match(item.headers["accept-encoding"], /^identity(?:, identity)?$/);
  }
});

test("HTTP proxy preserves 416 restart metadata without relaying its HTML error body", { timeout: 5_000 }, async (t) => {
  const { base, requests } = await fixture(t, (_req, res) => {
    res.writeHead(416, {
      "Content-Type": "text/html", "Content-Range": "bytes */20", ETag: '"changed"',
      "Last-Modified": "Wed, 01 Jan 2025 00:00:00 GMT",
    });
    res.end("<html>private error details</html>");
  });
  const result = await request(proxyUrl(base), { headers: { ...appHeaders, Range: "bytes=100-" } });
  assert.equal(result.status, 416);
  assert.equal(result.headers["content-range"], "bytes */20");
  assert.equal(result.headers.etag, '"changed"');
  assert.equal(result.headers["last-modified"], "Wed, 01 Jan 2025 00:00:00 GMT");
  assert.equal(result.headers["content-type"], undefined);
  assert.equal(result.body.length, 0);
  assert.equal(requests[0].headers.range, "bytes=100-");
});

test("HTTP proxy preserves 416 target metadata when its discarded error body is compressed", { timeout: 5_000 }, async (t) => {
  for (const [encoding, compress] of [["gzip", gzipSync], ["deflate", deflateSync], ["br", brotliCompressSync]]) {
    const encoded = compress("<html>range error details</html>");
    const { base } = await fixture(t, (_req, res) => {
      res.writeHead(416, {
        "Content-Type": "text/html", "Content-Encoding": encoding, "Content-Length": encoded.length,
        "Content-Range": "bytes */20", ETag: '"changed"',
      });
      res.end(encoded);
    });
    const result = await request(proxyUrl(base), { headers: { ...appHeaders, Range: "bytes=100-" } });
    assert.equal(result.status, 416);
    assert.equal(result.headers["content-range"], "bytes */20");
    assert.equal(result.headers.etag, '"changed"');
    assert.equal(result.headers["content-encoding"], undefined);
    assert.equal(result.headers["content-length"], "0");
    assert.equal(result.body.length, 0);
  }
});

test("HTTP proxy rejects compressed partial responses instead of inventing decoded offsets", { timeout: 5_000 }, async (t) => {
  const encoded = gzipSync(Buffer.alloc(5_200, 0x11));
  const { base } = await fixture(t, (_req, res) => {
    res.writeHead(206, {
      "Content-Type": "video/mp4", "Content-Encoding": "gzip", "Content-Length": encoded.length,
      "Content-Range": `bytes 0-${encoded.length - 1}/1000`,
    });
    res.end(encoded);
  });
  const result = await request(proxyUrl(base), { headers: { ...appHeaders, Range: "bytes=0-99" } });
  assert.equal(result.status, 502);
  assert.equal(JSON.parse(result.body).error.code, "UPSTREAM_ENCODING");
  assert.equal(result.headers["content-range"], undefined);
  assert.equal(result.headers["content-encoding"], undefined);
  assert.equal(result.headers["content-length"], String(result.body.length));
});

test("HTTP HEAD omits encoded lengths and rewritten playlist metadata without reading bodies", { timeout: 5_000 }, async (t) => {
  const { base, requests } = await fixture(t, (req, res) => {
    res.writeHead(200, {
      "Content-Type": req.url.endsWith("m3u8") ? "application/x-mpegurl" : "text/vtt",
      "Content-Encoding": "br", "Content-Length": "100", "Accept-Ranges": "bytes", ETag: '"encoded"',
    });
    res.end();
  });
  for (const path of ["captions.vtt", "master.m3u8"]) {
    const result = await request(proxyUrl(base, `https://media.example/${path}`), { method: "HEAD" });
    assert.equal(result.status, 200);
    assert.equal(result.body.length, 0);
    for (const name of ["content-length", "content-encoding", "accept-ranges", "etag"]) {
      assert.equal(result.headers[name], undefined, name);
    }
    if (path.endsWith("m3u8")) {
      assert.equal(result.headers["content-type"], "application/vnd.apple.mpegurl; charset=utf-8");
      assert.equal(result.headers["cache-control"], "no-store");
    }
  }
  assert.ok(requests.every((item) => item.method === "HEAD"));
});

test("HTTP proxy rewrites compressed HLS children and computes the delivered playlist length", { timeout: 5_000 }, async (t) => {
  const playlist = [
    "#EXTM3U", '#EXT-X-KEY:METHOD=AES-128,URI="keys/key.bin"',
    '#EXT-X-MAP:URI="init.mp4"', '#EXT-X-MEDIA:TYPE=SUBTITLES,GROUP-ID="s",URI="subs.m3u8"',
    "#EXTINF:4,", "segment.ts", "#EXT-X-ENDLIST", "",
  ].join("\n");
  const encoded = gzipSync(playlist);
  const { base, requests } = await fixture(t, (req, res) => {
    if (req.url === "/hls/keys/key.bin") {
      res.writeHead(200, { "Content-Type": "application/octet-stream" });
      res.end(Buffer.alloc(16, 0x11));
      return;
    }
    res.writeHead(200, {
      "Content-Type": "application/x-mpegurl", "Content-Encoding": "gzip", "Content-Length": encoded.length,
      "Accept-Ranges": "bytes", ETag: '"upstream-playlist"',
    });
    res.end(encoded);
  });
  const result = await request(proxyUrl(base, "https://media.example/hls/master.m3u8"), {
    headers: { ...appHeaders, Range: "bytes=0-10", "If-Range": '"upstream-playlist"' },
  });
  assert.equal(result.status, 200);
  assert.equal(result.headers["content-type"], "application/vnd.apple.mpegurl; charset=utf-8");
  assert.equal(result.headers["content-length"], String(result.body.length));
  assert.equal(result.headers["cache-control"], "no-store");
  for (const name of ["content-encoding", "content-range", "accept-ranges", "etag"]) assert.equal(result.headers[name], undefined);
  const text = result.body.toString();
  const children = [...text.matchAll(/https:\/\/relay\.example\/api\/proxy\?[^"\s]+/g)].map(([value]) => new URL(value));
  assert.equal(children.length, 4);
  assert.deepEqual(children.map((url) => url.searchParams.get("url")), [
    "https://media.example/hls/keys/key.bin", "https://media.example/hls/init.mp4",
    "https://media.example/hls/subs.m3u8", "https://media.example/hls/segment.ts",
  ]);
  assert.ok(children.every((url) => url.searchParams.get("referer") === PAGE));
  assert.doesNotMatch(text, new RegExp(TOKEN));
  assert.equal(requests[0].headers.range, undefined);
  assert.equal(requests[0].headers["if-range"], undefined);
  const key = await request(new URL(`${children[0].pathname}${children[0].search}`, base));
  assert.equal(key.status, 200);
  assert.deepEqual(key.body, Buffer.alloc(16, 0x11));
});

test("HTTP proxy rejects partial HLS, including extensionless sniffed playlists", { timeout: 5_000 }, async (t) => {
  const { base } = await fixture(t, (_req, res) => {
    res.writeHead(206, { "Content-Type": "image/jpeg", "Content-Range": "bytes 0-50/100" });
    res.end("#EXTM3U\n#EXTINF:4,\nsegment.ts\n");
  });
  for (const path of ["master.m3u8", "opaque"]) {
    const result = await request(proxyUrl(base, `https://media.example/${path}`));
    assert.equal(result.status, 502);
    assert.equal(JSON.parse(result.body).error.code, "NO_STREAM");
    assert.equal(result.headers["content-range"], undefined);
  }
});

test("HTTP proxy rejects authorization, client and query violations before any upstream work", { timeout: 5_000 }, async (t) => {
  let calls = 0;
  const { base } = await start(t, { fetchImpl: async () => { calls++; throw new Error("unexpected fetch"); } });
  for (const [headers, status, code] of [
    [{ "User-Agent": APP_USER_AGENT }, 401, "UNAUTHORIZED"],
    [{ ...appHeaders, Authorization: "Bearer wrong" }, 401, "UNAUTHORIZED"],
    [{ ...appHeaders, "User-Agent": "browser" }, 403, "CLIENT_NOT_ALLOWED"],
  ]) {
    const result = await request(proxyUrl(base), { headers });
    assert.equal(result.status, status);
    assert.equal(JSON.parse(result.body).error.code, code);
  }
  const url = proxyUrl(base);
  url.searchParams.set("token", TOKEN);
  const result = await request(url);
  assert.equal(result.status, 400);
  assert.equal(JSON.parse(result.body).error.code, "INVALID_INPUT");
  assert.equal(calls, 0);
});

test("HTTP proxy validates inputs and releases its slot after rejected requests", { timeout: 5_000 }, async (t) => {
  let calls = 0;
  const { base } = await start(t, { fetchImpl: async () => { calls++; return new Response("media"); } });
  for (let i = 0; i < 17; i++) {
    const result = await request(new URL("/api/proxy", base));
    assert.equal(result.status, 400);
    assert.equal(JSON.parse(result.body).error.code, "INVALID_INPUT");
  }
  for (const [url, referer] of [
    ["http://media.example/video", PAGE], ["https://127.0.0.1/video", PAGE],
    ["https://media.example/video", "https://evil.example/page"],
  ]) {
    const result = await request(proxyUrl(base, url, referer));
    assert.equal(result.status, 400);
    assert.equal(JSON.parse(result.body).error.code, "UNSAFE_URL");
  }
  assert.equal(calls, 0);
  assert.equal((await request(proxyUrl(base))).body.toString(), "media");
  assert.equal(calls, 1);
});

test("HTTP proxy validates unsafe redirect targets without contacting them", { timeout: 5_000 }, async (t) => {
  for (const target of ["https://evil.example/video", "http://media.example/video", "https://127.0.0.1/video"]) {
    const { base, requests, fetches } = await fixture(t, (_req, res) => {
      res.writeHead(302, { Location: target });
      res.end();
    });
    const result = await request(proxyUrl(base));
    assert.equal(result.status, 400);
    assert.equal(JSON.parse(result.body).error.code, "UNSAFE_URL");
    assert.equal(requests.length, 1);
    assert.equal(fetches.length, 1);
  }
});

test("HTTP proxy drops provider credentials on approved cross-origin redirects", { timeout: 5_000 }, async (t) => {
  const privateProvider = { ...provider, headersFor: async () => ({
    Cookie: "session=private", Authorization: "Bearer upstream-private", "X-Source-Session": "private",
    "accept-encoding": "gzip",
  }) };
  const { base, requests } = await fixture(t, (req, res) => {
    if (req.url === "/video.mp4") {
      res.writeHead(302, { Location: "https://cdn.media.example/final.mp4" });
      res.end();
      return;
    }
    res.writeHead(200, { "Content-Type": "video/mp4" });
    res.end("media");
  }, { providers: new Map([[privateProvider.id, privateProvider]]) });
  const result = await request(proxyUrl(base));
  assert.equal(result.status, 200);
  assert.equal(result.body.toString(), "media");
  assert.equal(requests[0].headers.authorization, "Bearer upstream-private");
  assert.equal(requests[0].headers.cookie, "session=private");
  assert.equal(requests[0].headers["accept-encoding"], "identity");
  for (const name of ["authorization", "cookie", "x-source-session"]) assert.equal(requests[1].headers[name], undefined);
});

test("HTTP proxy rejects unsafe HLS segment and URI-attribute children atomically", { timeout: 5_000 }, async (t) => {
  for (const child of [
    "https://evil.example/segment.ts", '//evil.example/segment.ts',
    '#EXT-X-KEY:METHOD=AES-128,URI="https://evil.example/key.bin"',
    '#EXT-X-MAP:URI="http://media.example/init.mp4"',
    '#EXT-X-MEDIA:TYPE=SUBTITLES,URI="https://127.0.0.1/subs.m3u8"',
    "https://user:password@media.example/segment.ts",
  ]) {
    const { base, requests } = await fixture(t, (_req, res) => {
      res.writeHead(200, { "Content-Type": "application/x-mpegurl" });
      res.end(`#EXTM3U\n#EXTINF:4,\n${child}\n`);
    });
    const result = await request(proxyUrl(base, "https://media.example/master.m3u8"));
    assert.equal(result.status, 400);
    assert.equal(JSON.parse(result.body).error.code, "UNSAFE_URL");
    assert.equal(requests.length, 1);
    assert.doesNotMatch(result.body.toString(), /evil|password|api\/proxy/);
  }
});

test("HTTP proxy replaces unavailable, unsupported and invalid upstream responses with safe errors", { timeout: 5_000 }, async (t) => {
  for (const [path, status, type, body, code] of [
    ["video.mp4", 503, "text/plain", "private upstream diagnostics", "UPSTREAM_UNAVAILABLE"],
    ["video.mpd", 200, "application/dash+xml", "<MPD/>", "NO_STREAM"],
    ["video.mp4", 200, "video/mp4", "<html>private player</html>", "NO_STREAM"],
    ["master.m3u8", 200, "application/x-mpegurl", "not a playlist", "NO_STREAM"],
  ]) {
    const { base } = await fixture(t, (_req, res) => {
      res.writeHead(status, { "Content-Type": type });
      res.end(body);
    });
    const result = await request(proxyUrl(base, `https://media.example/${path}`));
    assert.equal(result.status, 502);
    assert.equal(JSON.parse(result.body).error.code, code);
    assert.equal(result.headers["content-length"], String(result.body.length));
    assert.doesNotMatch(result.body.toString(), /private|diagnostics|<html>/);
  }
});

test("HTTP proxy bounds declared media and decoded playlist sizes", { timeout: 5_000 }, async (t) => {
  const playlist = gzipSync(`#EXTM3U\n${"#fixture\n".repeat(1_000)}`);
  const { base } = await fixture(t, (req, res) => {
    if (req.url.endsWith("m3u8")) {
      res.writeHead(200, { "Content-Type": "application/x-mpegurl", "Content-Encoding": "gzip" });
      res.end(playlist);
      return;
    }
    res.writeHead(200, { "Content-Type": "video/mp4", "Content-Length": "256" });
    res.end(Buffer.alloc(256, 0x11));
  }, { config: { ...config, maxMediaBytes: 128, playlistLimit: 128 } });
  for (const path of ["video.mp4", "master.m3u8"]) {
    const result = await request(proxyUrl(base, `https://media.example/${path}`));
    assert.equal(result.status, 502);
    assert.equal(JSON.parse(result.body).error.code, "UPSTREAM_TOO_LARGE");
  }
});

test("HTTP proxy converts a body failure before sniffing completes into safe JSON", { timeout: 5_000 }, async (t) => {
  const { base } = await fixture(t, (_req, res) => {
    res.writeHead(200, { "Content-Type": "video/mp4", "Content-Length": "1000", Connection: "close" });
    res.end(Buffer.alloc(16, 0x11));
  });
  const result = await request(proxyUrl(base));
  assert.equal(result.status, 502);
  assert.equal(JSON.parse(result.body).error.code, "PROVIDER_FAILURE");
  assert.equal(result.headers["content-length"], String(result.body.length));
  assert.doesNotMatch(result.body.toString(), /terminated|socket|stack/);
});

test("HTTP proxy destroys a partial downstream response when the upstream body fails", { timeout: 5_000 }, async (t) => {
  const started = Promise.withResolvers();
  const { base } = await fixture(t, (_req, res) => {
    res.writeHead(200, { "Content-Type": "video/mp4", "Content-Length": "20000" });
    res.write(Buffer.alloc(8_192, 0x11));
    started.resolve(res);
  });
  const response = await open(proxyUrl(base)).response;
  const first = once(response, "data");
  const body = collect(response);
  const failed = assert.rejects(body, /aborted|reset|terminated/i);
  await first;
  (await started.promise).destroy();
  await failed;
  assert.equal(response.statusCode, 200);
  assert.equal(response.complete, false);
});

test("HTTP client disconnect aborts a pending upstream fetch", { timeout: 5_000 }, async (t) => {
  const reached = Promise.withResolvers();
  const closed = Promise.withResolvers();
  const { base, fetches } = await fixture(t, (req, _res) => {
    req.once("close", closed.resolve);
    reached.resolve();
  });
  const client = open(proxyUrl(base));
  const failed = assert.rejects(client.response, /socket hang up|reset/i);
  await reached.promise;
  const signal = fetches[0].signal;
  const aborted = once(signal, "abort");
  client.request.destroy();
  await aborted;
  await closed.promise;
  await failed;
  assert.equal(signal.aborted, true);
});

test("HTTP client disconnect cancels a streamed upstream body", { timeout: 5_000 }, async (t) => {
  const closed = Promise.withResolvers();
  const { base, fetches } = await fixture(t, (_req, res) => {
    res.once("close", closed.resolve);
    res.writeHead(200, { "Content-Type": "video/mp4" });
    res.write(Buffer.alloc(8_192, 0x11));
  });
  const response = await open(proxyUrl(base)).response;
  const signal = fetches[0].signal;
  const aborted = once(signal, "abort");
  response.destroy();
  await aborted;
  await closed.promise;
  assert.equal(signal.aborted, true);
});

test("HTTP upstream header deadline aborts fetch and returns 504 without waiting on a real timer", { timeout: 5_000 }, async (t) => {
  const timers = manualTimers();
  const reached = Promise.withResolvers();
  const { base, logs } = await start(t, {
    relayOptions: { resolveDns: false, timers },
    fetchImpl: async (_url, { signal }) => {
      reached.resolve(signal);
      return new Promise((_, reject) => signal.addEventListener("abort", () => reject(signal.reason), { once: true }));
    },
  });
  const pending = request(proxyUrl(base));
  const signal = await reached.promise;
  timers.fire(20_000);
  const result = await pending;
  assert.equal(signal.aborted, true);
  assert.equal(result.status, 504);
  assert.equal(JSON.parse(result.body).error.code, "TIMEOUT");
  assert.equal(logs.at(-1).outcome, "TIMEOUT");
  assert.equal(timers.pending.size, 0);
});

test("HTTP sniff deadline aborts a stalled prefix read and returns 504", { timeout: 5_000 }, async (t) => {
  const timers = manualTimers();
  const reached = Promise.withResolvers();
  const closed = Promise.withResolvers();
  const { base } = await fixture(t, (_req, res) => {
    res.once("close", closed.resolve);
    res.writeHead(200, { "Content-Type": "video/mp4" });
    res.write(Buffer.alloc(16, 0x11));
    reached.resolve();
  }, { relayOptions: { resolveDns: false, timers } });
  const pending = request(proxyUrl(base));
  await reached.promise;
  timers.fire(20_000);
  const result = await pending;
  assert.equal(result.status, 504);
  assert.equal(JSON.parse(result.body).error.code, "TIMEOUT");
  await closed.promise;
  assert.equal(timers.pending.size, 0);
});

test("HTTP idle deadline aborts and destroys a stalled media stream", { timeout: 5_000 }, async (t) => {
  const timers = manualTimers();
  const closed = Promise.withResolvers();
  const { base, fetches } = await fixture(t, (_req, res) => {
    res.once("close", closed.resolve);
    res.writeHead(200, { "Content-Type": "video/mp4" });
    res.write(Buffer.alloc(8_192, 0x11));
  }, { relayOptions: { resolveDns: false, timers } });
  const response = await open(proxyUrl(base)).response;
  const first = once(response, "data");
  const failed = assert.rejects(collect(response), /aborted|reset/i);
  await first;
  assert.ok([...timers.pending].every((timer) => timer.ms === 30_000));
  timers.fire(30_000);
  await failed;
  await closed.promise;
  assert.equal(fetches[0].signal.aborted, true);
  assert.equal(fetches[0].signal.reason.code, "TIMEOUT");
  assert.equal(timers.pending.size, 0);
});

test("HTTP proxy decodes stacked supported content encodings", { timeout: 5_000 }, async (t) => {
  const body = Buffer.alloc(5_200, 0x11);
  const encoded = brotliCompressSync(gzipSync(body));
  const { base } = await fixture(t, (_req, res) => {
    res.writeHead(200, {
      "Content-Type": "video/mp4", "Content-Encoding": "gzip, br", "Content-Length": encoded.length,
    });
    res.end(encoded);
  });
  const result = await request(proxyUrl(base));
  assert.equal(result.status, 200);
  assert.deepEqual(result.body, body);
  assert.equal(result.headers["content-length"], undefined);
  assert.equal(result.headers["content-encoding"], undefined);
});

test("HTTP proxy rejects unsupported encodings and malformed compressed bodies", { timeout: 5_000 }, async (t) => {
  for (const [encoding, code] of [["fixture-unsupported", "UPSTREAM_ENCODING"], ["gzip", "PROVIDER_FAILURE"]]) {
    const { base } = await fixture(t, (_req, res) => {
      res.writeHead(200, { "Content-Type": "video/mp4", "Content-Encoding": encoding });
      res.end("not an encoded media body");
    });
    const result = await request(proxyUrl(base));
    assert.equal(result.status, 502);
    assert.equal(JSON.parse(result.body).error.code, code);
    assert.equal(result.headers["content-length"], String(result.body.length));
    assert.equal(result.headers["content-encoding"], undefined);
  }
});

test("HTTP proxy enforces media limits after decoding a small compressed response", { timeout: 5_000 }, async (t) => {
  const encoded = gzipSync(Buffer.alloc(16_384, 0x11));
  const { base, fetches } = await fixture(t, (_req, res) => {
    res.writeHead(200, {
      "Content-Type": "video/mp4", "Content-Encoding": "gzip", "Content-Length": encoded.length,
    });
    res.end(encoded);
  }, { config: { ...config, maxMediaBytes: 8_192 } });
  assert.ok(encoded.length < 8_192);
  await assert.rejects(request(proxyUrl(base)), /socket hang up|reset|aborted/i);
  assert.equal(fetches[0].signal.aborted, true);
});

test("HTTP proxy enforces streaming limits after sending an allowed prefix", { timeout: 5_000 }, async (t) => {
  const started = Promise.withResolvers();
  const closed = Promise.withResolvers();
  const { base, fetches } = await fixture(t, (_req, res) => {
    res.once("close", closed.resolve);
    res.writeHead(200, { "Content-Type": "video/mp4" });
    res.write(Buffer.alloc(8_192, 0x11));
    started.resolve(res);
  }, { config: { ...config, maxMediaBytes: 8_192 } });
  const response = await open(proxyUrl(base)).response;
  const first = once(response, "data");
  const failed = assert.rejects(collect(response), /aborted|reset/i);
  await first;
  (await started.promise).write(Buffer.from("overflow"));
  await failed;
  await closed.promise;
  assert.equal(fetches[0].signal.aborted, true);
  assert.equal(response.complete, false);
});

for (const [name, lookup, status, code] of [
  ["mixed public/private answers", async () => [{ address: "8.8.8.8", family: 4 }, { address: "127.0.0.1", family: 4 }], 400, "UNSAFE_URL"],
  ["empty DNS answers", async () => [], 400, "UNSAFE_URL"],
  ["failed DNS lookup", async () => { throw new Error("fixture DNS failure"); }, 502, "UPSTREAM_UNAVAILABLE"],
]) {
  test(`HTTP proxy defaults to DNS validation and rejects ${name}`, { timeout: 5_000 }, async (t) => {
    clearDnsCacheForTests();
    t.after(clearDnsCacheForTests);
    const lookupMock = t.mock.method(dns, "lookup", lookup);
    let calls = 0;
    const { base } = await start(t, {
      relayOptions: {},
      fetchImpl: async () => { calls++; throw new Error("unexpected fetch"); },
    });
    const result = await request(proxyUrl(base));
    assert.equal(result.status, status);
    assert.equal(JSON.parse(result.body).error.code, code);
    assert.equal(calls, 0);
    assert.equal(lookupMock.mock.calls.length, 1);
    assert.equal(lookupMock.mock.calls[0].arguments[0], "media.example");
    assert.deepEqual(lookupMock.mock.calls[0].arguments[1], { all: true, verbatim: true });
  });
}

for (const kind of ["redirect", "playlist child"]) {
  test(`HTTP proxy checks DNS on an allowlisted ${kind} before contacting it`, { timeout: 5_000 }, async (t) => {
    clearDnsCacheForTests();
    t.after(clearDnsCacheForTests);
    const lookupMock = t.mock.method(dns, "lookup", async (host) => [{
      address: host === "media.example" ? "8.8.8.8" : "127.0.0.1", family: 4,
    }]);
    let calls = 0;
    const { base } = await start(t, {
      relayOptions: {},
      fetchImpl: async () => {
        calls++;
        if (kind === "redirect") return new Response(null, { status: 302, headers: { location: "https://cdn.media.example/video.mp4" } });
        return new Response('#EXTM3U\n#EXT-X-MAP:URI="https://cdn.media.example/init.mp4"\nsegment.ts\n', {
          headers: { "content-type": "application/x-mpegurl" },
        });
      },
    });
    const result = await request(proxyUrl(base));
    assert.equal(result.status, 400);
    assert.equal(JSON.parse(result.body).error.code, "UNSAFE_URL");
    assert.equal(calls, 1);
    assert.deepEqual(lookupMock.mock.calls.map((call) => call.arguments[0]), ["media.example", "cdn.media.example"]);
  });
}
