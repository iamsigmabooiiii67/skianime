import test from "node:test";
import assert from "node:assert/strict";
import { playlistChildUrls, rewriteHlsPlaylist, fetchRelayResource, copyUpstreamHeaders } from "../src/relay.js";
import { AppError } from "../src/errors.js";

const mediaHosts = new Set(["media.example"]);
const config = {
  mediaHosts,
  providerHosts: new Set(["provider.example"]),
  publicBaseUrl: "https://relay.example",
  maxRedirects: 2,
  playlistLimit: 100_000,
};

test("rewrites relative playlists, keys, maps, renditions, I-frames and segments", () => {
  const input = [
    "#EXTM3U",
    "#EXT-X-MEDIA:TYPE=AUDIO,GROUP-ID=\"a\",URI=\"audio/en/prog.m3u8\"",
    "#EXT-X-I-FRAME-STREAM-INF:BANDWIDTH=100,URI=\"iframes/i.m3u8\"",
    "#EXT-X-KEY:METHOD=AES-128,URI=\"../keys/key.bin\"",
    "#EXT-X-MAP:URI=\"init.mp4\"",
    "#EXT-X-SESSION-DATA:DATA-ID=\"com.example\",URI=\"metadata.json\"",
    "#EXT-X-STREAM-INF:BANDWIDTH=100,RESOLUTION=1280x720",
    "../video/720.m3u8",
    "#EXT-X-RENDITION-REPORT:URI=\"../video/720.m3u8\",LAST-MSN=7",
    "#EXTINF:4,",
    "segments/one.ts",
  ].join("\n");
  const children = playlistChildUrls(input, "https://media.example/path/master.m3u8");
  assert.deepEqual(children, [
    "https://media.example/path/audio/en/prog.m3u8",
    "https://media.example/path/iframes/i.m3u8",
    "https://media.example/keys/key.bin",
    "https://media.example/path/init.mp4",
    "https://media.example/path/metadata.json",
    "https://media.example/video/720.m3u8",
    "https://media.example/path/segments/one.ts",
  ]);
  const output = rewriteHlsPlaylist(input, "https://media.example/path/master.m3u8", {
    proxyBaseUrl: config.publicBaseUrl,
    referer: "https://provider.example/anime/example/1",
    validateUrl: (url) => new URL(url).hostname === "media.example",
  });
  assert.match(output, /https%3A%2F%2Fmedia\.example/);
  assert.equal((output.match(/\/api\/proxy\?/g) || []).length, 8);
  assert.match(output, /#EXT-X-KEY:METHOD=AES-128,URI="https:\/\/relay\.example\/api\/proxy\?/);
});

test("rejects unsafe HLS children before returning a playlist", () => {
  assert.throws(() => rewriteHlsPlaylist("#EXTM3U\nhttps://evil.example/segment.ts", "https://media.example/master.m3u8", {
    proxyBaseUrl: "https://relay.example",
    referer: "https://provider.example/page",
    validateUrl: (url) => new URL(url).hostname === "media.example",
  }), AppError);
});

test("passes byte ranges and preserves media headers", async () => {
  let received;
  const fetchImpl = async (url, options) => {
    received = { url: String(url), options };
    return new Response(Buffer.from("bytes"), {
      status: 206,
      headers: {
        "content-type": "video/mp4",
        "content-range": "bytes 10-14/100",
        "content-length": "5",
        "accept-ranges": "bytes",
      },
    });
  };
  const result = await fetchRelayResource({
    url: "https://media.example/video.mp4",
    referer: "https://provider.example/watch/1",
    range: "bytes=10-14",
    ifRange: "etag-value",
    config,
    providers: new Map(),
    fetchImpl,
    resolveDns: false,
  });
  assert.equal(received.options.headers.Range, "bytes=10-14");
  assert.equal(received.options.headers["If-Range"], "etag-value");
  assert.equal(result.response.headers.get("content-range"), "bytes 10-14/100");
  assert.equal(result.isPlaylist, false);
});

test("preserves unsatisfiable ranges so downloads can restart a changed resource", async () => {
  const result = await fetchRelayResource({
    url: "https://media.example/video.mp4", referer: "https://provider.example/watch/1",
    range: "bytes=1000-", config, providers: new Map(), resolveDns: false,
    fetchImpl: async () => new Response("range unavailable", { status: 416,
      headers: { "content-range": "bytes */100", etag: "changed", "content-type": "text/html" } })
  });
  assert.equal(result.response.status, 416);
  assert.equal(result.response.headers.get("content-range"), "bytes */100");
  assert.equal(result.response.body, null);
});

test("preserves 416 target metadata even when its discarded error body is compressed", async () => {
  const result = await fetchRelayResource({
    url: "https://media.example/video.mp4", referer: "https://provider.example/watch/1",
    range: "bytes=1000-", config, providers: new Map(), resolveDns: false,
    fetchImpl: async () => new Response("discarded error", { status: 416, headers: {
      "content-encoding": "gzip", "content-range": "bytes */100", "content-length": "15", etag: '"changed"',
    } }),
  });
  assert.equal(result.response.status, 416);
  assert.equal(result.response.headers.get("content-range"), "bytes */100");
  assert.equal(result.response.headers.get("etag"), '"changed"');
  assert.equal(result.response.headers.get("content-encoding"), null);
  assert.equal(result.response.headers.get("content-length"), null);
  assert.equal(result.response.body, null);
});

test("validates every redirect target", async () => {
  const fetchImpl = async () => new Response(null, { status: 302, headers: { location: "https://evil.example/video.mp4" } });
  await assert.rejects(() => fetchRelayResource({
    url: "https://media.example/video.mp4",
    referer: "https://provider.example/watch/1",
    config,
    providers: new Map(),
    fetchImpl,
    resolveDns: false,
  }), /not allowed/);
});

test("sniffs and rewrites extensionless image-labelled HLS in one request", async () => {
  let calls = 0;
  const resource = await fetchRelayResource({
    url: "https://media.example/opaque", referer: "https://provider.example/watch/1", config, providers: new Map(), resolveDns: false,
    fetchImpl: async () => { calls++; return new Response("#EXTM3U\n#EXT-X-TARGETDURATION:4\n#EXTINF:4,\nseg.ts\n", { headers: { "content-type": "image/jpeg" } }); },
  });
  assert.equal(calls, 1);
  assert.equal(resource.isPlaylist, true);
  assert.match(resource.body.toString(), /https:\/\/relay\.example\/api\/proxy\?/);
});

test("relay selects requested HLS audio and never sends its private selection marker upstream", async () => {
  let received;
  const resource = await fetchRelayResource({
    url: "https://media.example/master.m3u8", referer: "https://provider.example/?__skiaudio=dub", config, providers: new Map(), resolveDns: false,
    fetchImpl: async (_url, options) => {
      received = options.headers;
      return new Response([
        "#EXTM3U",
        '#EXT-X-MEDIA:TYPE=AUDIO,GROUP-ID="a",LANGUAGE="ja",NAME="Japanese",DEFAULT=YES,URI="ja.m3u8"',
        '#EXT-X-MEDIA:TYPE=AUDIO,GROUP-ID="a",LANGUAGE="en",NAME="English",DEFAULT=NO,URI="en.m3u8"',
        '#EXT-X-STREAM-INF:BANDWIDTH=1,AUDIO="a"',
        "video.m3u8",
      ].join("\n"));
    },
  });
  const output = resource.body.toString();
  assert.equal(received.Referer, "https://provider.example/");
  assert.match(output, /LANGUAGE="en"/);
  assert.doesNotMatch(output, /LANGUAGE="ja"/);
  assert.match(output, /__skiaudio%3Ddub/);
});

test("rejects an HTML player hidden behind a media Content-Type", async () => {
  await assert.rejects(() => fetchRelayResource({
    url: "https://media.example/video.mp4", referer: "https://provider.example/", config, providers: new Map(), resolveDns: false,
    fetchImpl: async () => new Response("<!doctype html><html>player</html>", { headers: { "content-type": "video/mp4" } }),
  }), (error) => error.code === "NO_STREAM");
});

test("unwraps ANV PNG segments into TS and translates subsequent byte ranges", async () => {
  const png = Buffer.concat([Buffer.from("89504e470d0a1a0a", "hex"), Buffer.alloc(62)]);
  const ts = Buffer.alloc(188 * 8, 0x11);
  for (let index = 0; index < 8; index++) ts[index * 188] = 0x47;
  const wrapped = Buffer.concat([png, ts]);
  const ranges = [];
  const fetchImpl = async (_url, options) => {
    ranges.push(options.headers.Range);
    const start = ranges.length === 1 ? 0 : png.length;
    return new Response(wrapped.subarray(start), { status: 206, headers: { "content-type": "image/png", "content-length": String(wrapped.length - start), "content-range": `bytes ${start}-${wrapped.length - 1}/${wrapped.length}` } });
  };
  const argumentsForRelay = {
    url: "https://anv.to/stream/fixture-wrapped-segment.png", referer: "https://provider.example/", range: "bytes=0-4095",
    config: { ...config, mediaHosts: new Set(["anv.to"]) }, providers: new Map(), resolveDns: false, fetchImpl,
  };
  for (let attempt = 0; attempt < 2; attempt++) {
    const resource = await fetchRelayResource(argumentsForRelay);
    assert.deepEqual(Buffer.from(await resource.response.arrayBuffer()), ts);
    assert.equal(resource.response.headers.get("content-type"), "video/mp2t");
    assert.equal(resource.response.headers.get("content-length"), String(ts.length));
    assert.equal(resource.response.headers.get("content-range"), `bytes 0-${ts.length - 1}/${ts.length}`);
  }
  assert.deepEqual(ranges, ["bytes=0-4095", "bytes=70-4165"]);
});

test("copies upstream headers to the actual Node ServerResponse interface", () => {
  const headers = {};
  copyUpstreamHeaders(new Response(null, { headers: { "content-type": "video/mp4", "accept-ranges": "bytes", "content-range": "bytes 0-9/100" } }), { setHeader(name, value) { headers[name] = value; } });
  assert.equal(headers["content-type"], "video/mp4");
  assert.equal(headers["accept-ranges"], "bytes");
  assert.equal(headers["content-range"], "bytes 0-9/100");
});

test("does not copy encoded representation metadata after native fetch decodes a body", () => {
  for (const encoding of ["gzip", "deflate", "br"]) {
    const headers = new Headers();
    copyUpstreamHeaders(new Response(null, { headers: {
      "content-type": "text/vtt", "content-encoding": encoding, "content-length": "100",
      "content-range": "bytes 0-99/100", "accept-ranges": "bytes", etag: '"encoded"',
    } }), headers);
    assert.equal(headers.get("content-type"), "text/vtt");
    for (const name of ["content-encoding", "content-length", "content-range", "accept-ranges", "etag"]) {
      assert.equal(headers.has(name), false, `${encoding}: ${name}`);
    }
  }
});

test("accepts real TS bytes with a false HTML Content-Type while rejecting actual HTML", async () => {
  const ts = Buffer.alloc(188 * 8, 0x11);
  for (let index = 0; index < 8; index++) ts[index * 188] = 0x47;
  const result = await fetchRelayResource({
    url: "https://media.example/segment.jpg", referer: "https://provider.example/", config, providers: new Map(), resolveDns: false,
    fetchImpl: async () => new Response(ts, { headers: { "content-type": "text/html" } }),
  });
  assert.equal(result.response.headers.get("content-type"), "video/mp2t");
  assert.deepEqual(Buffer.from(await result.response.arrayBuffer()), ts);
});
