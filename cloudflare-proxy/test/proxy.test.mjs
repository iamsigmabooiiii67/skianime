import assert from "node:assert/strict";
import { afterEach, beforeEach, test } from "node:test";
import { onRequest } from "../functions/api/proxy.ts";

const TOKEN = "fixture-relay-secret";
const ORIGIN = "https://relay.example";
const TARGET = "https://cdn.vid-cdn.xyz/show/master.m3u8";
const REFERER = "https://anizone.to/watch/fixture";
const encoder = new TextEncoder();
const originalFetch = globalThis.fetch;

beforeEach(() => {
  globalThis.fetch = async () => {
    throw new Error("Unexpected fetch: network is disabled in this suite");
  };
});

afterEach(() => {
  globalThis.fetch = originalFetch;
});

function mockFetch(handler) {
  const calls = [];
  globalThis.fetch = async (input, init) => {
    const call = { url: String(input), ...init, headers: new Headers(init.headers) };
    calls.push(call);
    return handler(call, calls.length);
  };
  return calls;
}

function request({ target = TARGET, referer = REFERER, headers = {}, method = "GET", signal, origin = ORIGIN } = {}) {
  const url = new URL("/api/proxy", origin);
  if (target !== null) url.searchParams.set("url", target);
  if (referer !== null) url.searchParams.set("referer", referer);
  return new Request(url, { method, headers: { Authorization: `Bearer ${TOKEN}`, ...headers }, signal });
}

function invoke(options = {}, env = {}) {
  return onRequest({ request: request(options), env: { PROXY_TOKEN: TOKEN, ...env } });
}

function playlist(text = "#EXTM3U\nsegment.ts\n", init = {}) {
  return new Response(text, { headers: { "Content-Type": "application/vnd.apple.mpegurl" }, ...init });
}

function stream(chunks, { cancel = () => {}, pull = () => {} } = {}) {
  let i = 0;
  return new ReadableStream({
    pull(controller) {
      pull(i);
      if (i === chunks.length) controller.close();
      else {
        const chunk = chunks[i++];
        controller.enqueue(typeof chunk === "string" ? encoder.encode(chunk) : chunk);
      }
    },
    cancel,
  }, { highWaterMark: 0 });
}

function relayUrl(target, referer = REFERER) {
  const url = new URL("/api/proxy", ORIGIN);
  url.searchParams.set("url", target);
  url.searchParams.set("referer", referer);
  return url.href;
}

function deferred() {
  let resolve;
  const promise = new Promise((done) => { resolve = done; });
  return { promise, resolve };
}

test("auth and method gates never fetch an upstream resource", async () => {
  const calls = mockFetch(() => { throw new Error("Must not fetch"); });
  assert.equal((await invoke({ method: "OPTIONS", headers: { Authorization: "" } }, { PROXY_TOKEN: undefined })).status, 204);
  const post = await invoke({ method: "POST" });
  assert.equal(post.status, 405);
  assert.equal(post.headers.get("Allow"), "GET, HEAD, OPTIONS");
  assert.equal((await invoke({}, { PROXY_TOKEN: undefined })).status, 503);
  for (const auth of ["", "Bearer wrong", TOKEN, `bearer ${TOKEN}`, `Bearer ${TOKEN} extra`]) {
    assert.equal((await invoke({ headers: { Authorization: auth } })).status, 401);
  }
  assert.equal(calls.length, 0);
});

const invalidTargets = [
  null, "", "not-a-url", "http://anizone.to/a", "https://unapproved.example/a",
  "https://anizone.to.attacker.example/a", "https://evilanizone.to/a", "https://anizone.to@attacker.example/a",
  "https://name:password@anizone.to/a", "https://anizone.to:8443/a", "https://127.0.0.1/a", "https://[::1]/a",
  "https://anizone.to/a\\b", "https://anizone.to/a\nb", `https://anizone.to/${"x".repeat(12_000)}`,
];

for (const [i, target] of invalidTargets.entries()) {
  test(`rejects unsafe top-level URL ${i + 1} before fetch`, async () => {
    const calls = mockFetch(() => { throw new Error("Must not fetch"); });
    assert.equal((await invoke({ target })).status, 400);
    assert.equal(calls.length, 0);
  });
}

test("referer validation is bounded and fails before fetch", async () => {
  const calls = mockFetch(() => { throw new Error("Must not fetch"); });
  for (const referer of ["http://anizone.to/", "https://unsafe.example/", "https://u:p@anizone.to/", "https://anizone.to:8000/", "broken", `https://anizone.to/${"r".repeat(4_096)}`]) {
    assert.equal((await invoke({ referer })).status, 400);
  }
  assert.equal(calls.length, 0);
});

test("extra host config accepts reviewed parents and ignores malformed entries and IPs", async () => {
  const calls = mockFetch(() => new Response("media"));
  const response = await invoke({ target: "https://leaf.fixture.example/movie.mp4", referer: null }, {
    EXTRA_ALLOWED_HOSTS: " .Fixture.Example.,127.0.0.1,localhost,https://wrong.example,*.wild.example,bad..example,-bad.example",
  });
  assert.equal(response.status, 200);
  assert.equal(await response.text(), "media");
  assert.equal(calls[0].headers.get("Referer"), "https://leaf.fixture.example/");
  assert.equal((await invoke({ target: "https://127.0.0.1/a" }, { EXTRA_ALLOWED_HOSTS: "127.0.0.1" })).status, 400);
});

test("rewrites HLS attributes and resource lines to the exact relay origin", async () => {
  const lines = [
    "#EXTM3U", "#EXT-X-VERSION:9", "# comment URI=\"https://not-a-resource.example/\"",
    '#EXT-X-MAP:URI="init.mp4",BYTERANGE="80@0"',
    '#EXT-X-KEY:METHOD=AES-128,URI="keys/key.bin?signature=a,b",IV=0x00',
    '#EXT-X-SESSION-KEY:URI="https://anizone.to/session.key",METHOD=AES-128',
    '#EXT-X-SESSION-DATA:DATA-ID="fixture",URI="metadata.json"',
    '#EXT-X-MEDIA:TYPE=AUDIO,NAME="Sub, URI=\'literal\'",GROUP-ID="audio",URI="//cdn.vid-cdn.xyz/audio/list.m3u8",DEFAULT=YES',
    '#EXT-X-MEDIA:TYPE=CLOSED-CAPTIONS,GROUP-ID="cc",NAME="None",INSTREAM-ID="CC1"',
    '#EXT-X-I-FRAME-STREAM-INF:URI="../iframe.m3u8",BANDWIDTH=100',
    '#EXT-X-IMAGE-STREAM-INF:BANDWIDTH=100,URI="thumbs.m3u8"',
    '#EXT-X-PART:DURATION=0.3,URI="part.m4s",INDEPENDENT=YES',
    '#EXT-X-PRELOAD-HINT:TYPE=PART,URI="next.m4s",BYTERANGE-START=20',
    '#EXT-X-RENDITION-REPORT:URI="../low.m3u8",LAST-MSN=10',
    '#EXT-X-DATERANGE:ID="marker",X-ASSET-URI="asset.json"',
    "#EXT-X-KEY:METHOD=NONE", "#EXT-X-STREAM-INF:BANDWIDTH=100,CODECS=\"avc1.4d401f,mp4a.40.2\"",
    "../variants/720.m3u8?signature=a%2Bb", "#EXTINF:6,Title URI=literal", "#EXT-X-BYTERANGE:100@0",
    "segment.ts#not-sent-to-upstream", "https://anilight.live/media/segment.ts", "",
  ];
  const calls = mockFetch(() => playlist(lines.join("\r\n")));
  const response = await invoke({ headers: { Cookie: "private-cookie", "X-Source-Session": "private-session" } });
  assert.equal(response.status, 200);
  assert.equal(response.headers.get("Cache-Control"), "no-store");
  assert.match(response.headers.get("Content-Type"), /mpegurl/);
  const output = await response.text();
  for (const target of [
    "https://cdn.vid-cdn.xyz/show/init.mp4", "https://cdn.vid-cdn.xyz/show/keys/key.bin?signature=a,b",
    "https://anizone.to/session.key", "https://cdn.vid-cdn.xyz/show/metadata.json", "https://cdn.vid-cdn.xyz/audio/list.m3u8",
    "https://cdn.vid-cdn.xyz/iframe.m3u8", "https://cdn.vid-cdn.xyz/show/thumbs.m3u8", "https://cdn.vid-cdn.xyz/show/part.m4s",
    "https://cdn.vid-cdn.xyz/show/next.m4s", "https://cdn.vid-cdn.xyz/low.m3u8", "https://cdn.vid-cdn.xyz/show/asset.json",
    "https://cdn.vid-cdn.xyz/variants/720.m3u8?signature=a%2Bb", "https://cdn.vid-cdn.xyz/show/segment.ts", "https://anilight.live/media/segment.ts",
  ]) assert.ok(output.includes(relayUrl(target)), target);
  assert.ok(output.includes('NAME="Sub, URI=\'literal\'"'));
  assert.ok(output.includes("#EXTINF:6,Title URI=literal"));
  assert.ok(output.includes("#EXT-X-KEY:METHOD=NONE"));
  assert.ok(output.includes("# comment URI=\"https://not-a-resource.example/\""));
  assert.ok(!output.includes(TOKEN));
  assert.ok(!output.includes("not-sent-to-upstream"));
  assert.equal(calls.length, 1);
  for (const name of ["Authorization", "Cookie", "X-Source-Session", "Proxy-Authorization"]) assert.equal(calls[0].headers.get(name), null);
  assert.equal(calls[0].headers.get("Accept-Encoding"), "identity");
  assert.equal(calls[0].credentials, "omit");
  assert.equal(calls[0].redirect, "manual");
});

test("URI attribute matching respects quotes, case, whitespace and first-after-colon positions", async () => {
  mockFetch(() => playlist("#EXTM3U\n  #EXT-X-MAP: uri = 'init.mp4' , BYTERANGE=\"80@0\"\n#EXT-X-SESSION-DATA:DATA-ID=\"fixture\",VALUE=\"literal,URI='https://text.example/'\"\n#EXT-X-SESSION-DATA:DATA-ID=\"empty\",VALUE=\"\"\nsegment.ts\n"));
  const response = await invoke();
  assert.equal(response.status, 200);
  const output = await response.text();
  assert.ok(output.includes(`uri = '${relayUrl("https://cdn.vid-cdn.xyz/show/init.mp4")}'`));
  assert.ok(output.includes('VALUE="literal,URI=\'https://text.example/\'"'));
  assert.ok(output.includes('DATA-ID="empty",VALUE=""'));
});

const unsafeChildren = [
  "https://unsafe.example/segment.ts", "http://anizone.to/segment.ts", "//unsafe.example/segment.ts",
  "data:text/plain;base64,AAAA", "skd://license.example/key", "javascript:alert(1)", "file:///segment.ts",
  "https://u:p@anizone.to/segment.ts", "https://anizone.to:8443/segment.ts", "https://anizone.to.attacker.example/segment.ts",
  "https://anizone.to@attacker.example/segment.ts", "https://127.0.0.1/a", "https://[::1]/a", "https://[broken",
  "https://anizone.to/a\\b", "{$cdn}/segment.ts", "https://unsafe.example/segment.ts#https://anizone.to/",
];

for (const [i, child] of unsafeChildren.entries()) {
  test(`rejects unsafe HLS resource ${i + 1} without emitting a bypass URL`, async () => {
    for (const line of [child, `#EXT-X-MAP:URI="${child}"`]) {
      const calls = mockFetch(() => playlist(`#EXTM3U\nvalid.ts\n${line}\n`));
      const response = await invoke();
      assert.equal(response.status, 502);
      assert.equal(response.headers.get("Location"), null);
      const output = await response.text();
      assert.ok(!output.includes(child));
      assert.ok(!output.includes(TOKEN));
      assert.equal(calls.length, 1);
    }
  });
}

for (const line of [
  '#EXT-X-KEY:METHOD=AES-128,URI="https://unsafe.example/key"',
  '#EXT-X-SESSION-KEY:URI="skd://key",METHOD=SAMPLE-AES',
  '#EXT-X-SESSION-DATA:DATA-ID="fixture",URI="https://unsafe.example/data"',
  '#EXT-X-MEDIA:TYPE=AUDIO,GROUP-ID="audio",URI="//unsafe.example/list.m3u8"',
  '#EXT-X-I-FRAME-STREAM-INF:URI="https://unsafe.example/iframe.m3u8",BANDWIDTH=100',
  '#EXT-X-IMAGE-STREAM-INF:URI="https://unsafe.example/thumbs.m3u8",BANDWIDTH=100',
  '#EXT-X-PART:DURATION=0.3,URI="https://unsafe.example/part.m4s"',
  '#EXT-X-PRELOAD-HINT:TYPE=PART,URI="https://unsafe.example/next.m4s"',
  '#EXT-X-RENDITION-REPORT:URI="https://unsafe.example/list.m3u8"',
  '#EXT-X-DATERANGE:ID="fixture",X-ASSET-URI="https://unsafe.example/asset.json"',
]) {
  test(`rejects unsafe ${line.split(":", 1)[0]} attributes`, async () => {
    mockFetch(() => playlist(`#EXTM3U\n${line}\n`));
    assert.equal((await invoke()).status, 502);
  });
}

test("malformed, ambiguous and indirect URI attributes fail closed", async () => {
  for (const line of [
    '#EXT-X-MAP:URI=""', '#EXT-X-MAP:URI="#fragment-only"', "#EXT-X-MAP:URI=init.mp4",
    '#EXT-X-MAP:URI="init.mp4', '#EXT-X-MAP:URI="init.mp4",URI="https://unsafe.example/a"',
    '#EXT-X-MAP:URI="init.mp4",', '#EXT-X-MAP:BYTERANGE="80@0"', "#EXT-X-MAP:",
    '#EXT-X-MAP :URI="https://unsafe.example/init.mp4"', '#EXT-X-MAP URI="https://unsafe.example/init.mp4"',
    '#EXT-X-MAP-UNKNOWN:invalid URI="https://unsafe.example/init.mp4"',
    '#EXT-X-MEDIA:TYPE=AUDIO,NAME=xxURI="https://unsafe.example/audio.m3u8"',
    '#EXT-X-MEDIA:TYPE=AUDIO,NAME=\'literal,URI="https://unsafe.example/audio.m3u8"\'',
    '#EXT-X-KEY:METHOD=AES-128', '#EXT-X-DEFINE:NAME="cdn",VALUE="https://anizone.to"',
    '#EXT-X-CONTENT-STEERING:SERVER-URI="https://anizone.to/steer.json"',
    '#EXT-X-DATERANGE:ID="interstitial",X-ASSET-LIST="https://unsafe.example/assets.json"',
    `#EXT-X-MAP:URI="https://anizone.to/${"a".repeat(12_000)}"`,
  ]) {
    mockFetch(() => playlist(`#EXTM3U\n${line}\n`));
    assert.equal((await invoke()).status, 502, line.slice(0, 120));
  }
});

test("URI-suffixed attributes cannot fool clients with unanchored URI matching", async () => {
  for (const name of ["XURI", "X-ASSET-URI"]) {
    mockFetch(() => playlist(`#EXTM3U\n#EXT-X-MEDIA:TYPE=AUDIO,${name}="audio.m3u8"\n`));
    const response = await invoke();
    assert.equal(response.status, 200);
    assert.ok((await response.text()).includes(`${name}="${relayUrl("https://cdn.vid-cdn.xyz/show/audio.m3u8")}"`));
    mockFetch(() => playlist(`#EXTM3U\n#EXT-X-MEDIA:TYPE=AUDIO,${name}="https://unsafe.example/audio.m3u8"\n`));
    assert.equal((await invoke()).status, 502);
  }
});

test("existing same-origin relay children are validated and normalized without nesting", async () => {
  const wrapped = relayUrl("https://anilight.live/media/segment.ts#discard", "https://anikoto.cz/old-page");
  mockFetch(() => playlist(`#EXTM3U\n${wrapped}\n#EXT-X-MAP:URI="${wrapped.replace(ORIGIN, "//relay.example")}"\n`));
  const response = await invoke();
  assert.equal(response.status, 200);
  const output = await response.text();
  assert.equal(output.split(relayUrl("https://anilight.live/media/segment.ts")).length - 1, 2);
  assert.ok(!output.includes("old-page"));
  assert.ok(!output.includes("discard"));
});

test("poisoned, recursive, off-origin or non-proxy relay children are rejected", async () => {
  for (const child of [
    relayUrl("https://unsafe.example/segment.ts"), relayUrl(relayUrl("https://anizone.to/segment.ts")),
    `${relayUrl("https://anizone.to/segment.ts")}&token=must-not-escape`,
    `${relayUrl("https://anizone.to/segment.ts")}&url=https%3A%2F%2Fanizone.to%2Fsecond.ts`,
    relayUrl("https://anizone.to/segment.ts", "https://unsafe.example/page"),
    `${ORIGIN}/other-route?url=https://anizone.to/segment.ts`,
    relayUrl("https://anizone.to/segment.ts").replace(ORIGIN, "https://other-relay.example"),
  ]) {
    mockFetch(() => playlist(`#EXTM3U\n${child}\n`));
    assert.equal((await invoke({}, { EXTRA_ALLOWED_HOSTS: "relay.example" })).status, 502);
  }
});

test("the relay cannot fetch itself even when its hostname is explicitly allowed", async () => {
  const calls = mockFetch(() => { throw new Error("Must not fetch"); });
  assert.equal((await invoke({ target: relayUrl(TARGET) }, { EXTRA_ALLOWED_HOSTS: "relay.example" })).status, 400);
  assert.equal(calls.length, 0);
});

test("nested playlists are rewritten and each subsequent request requires authorization", async () => {
  const calls = mockFetch(({ url }) => {
    if (url === TARGET) return playlist("#EXTM3U\n#EXT-X-STREAM-INF:BANDWIDTH=100\nchild/list.m3u8\n");
    if (url.endsWith("child/list.m3u8")) return playlist('#EXTM3U\n#EXT-X-MAP:URI="init.mp4"\n../segment.ts\n');
    return new Response("video-bytes");
  });
  const first = await invoke();
  const child = (await first.text()).trim().split("\n").at(-1);
  const unauthorized = await onRequest({ request: new Request(child), env: { PROXY_TOKEN: TOKEN } });
  assert.equal(unauthorized.status, 401);
  const second = await onRequest({ request: new Request(child, { headers: { Authorization: `Bearer ${TOKEN}` } }), env: { PROXY_TOKEN: TOKEN } });
  const secondBody = await second.text();
  assert.ok(secondBody.includes(relayUrl("https://cdn.vid-cdn.xyz/show/child/init.mp4")));
  const segment = secondBody.trim().split("\n").at(-1);
  const third = await onRequest({ request: new Request(segment, { headers: { Authorization: `Bearer ${TOKEN}` } }), env: { PROXY_TOKEN: TOKEN } });
  assert.equal(await third.text(), "video-bytes");
  assert.equal(calls.length, 3);
  assert.ok(calls.every((call) => !call.headers.has("Authorization")));
});

test("unsafe children in a nested playlist fail on the nested request", async () => {
  mockFetch(({ url }) => playlist(url === TARGET ? "#EXTM3U\nchild.m3u8\n" : "#EXTM3U\nhttps://unsafe.example/segment.ts\n"));
  const first = await invoke();
  const child = (await first.text()).trim().split("\n").at(-1);
  const second = await onRequest({ request: new Request(child, { headers: { Authorization: `Bearer ${TOKEN}` } }), env: { PROXY_TOKEN: TOKEN } });
  assert.equal(second.status, 502);
  assert.ok(!(await second.text()).includes("unsafe.example"));
});

test("manual redirects validate every hop, cancel discarded bodies and use the final playlist base", async () => {
  let cancelled = 0;
  const calls = mockFetch((call, n) => {
    if (n === 1) return new Response(stream(["ignored"], { cancel: () => cancelled++ }), { status: 302, headers: { Location: "../redirected/list.m3u8" } });
    if (n === 2) return new Response(stream(["ignored"], { cancel: () => cancelled++ }), { status: 307, headers: { Location: "//media.anilight.live/final/list.m3u8#discard" } });
    return playlist("#EXTM3U\nsegment.ts\n");
  });
  const response = await invoke({ headers: { Authorization: `Bearer ${TOKEN}`, Cookie: "private-cookie", "Proxy-Authorization": "private-proxy" } });
  assert.equal(response.status, 200);
  assert.ok((await response.text()).includes(relayUrl("https://media.anilight.live/final/segment.ts")));
  assert.equal(cancelled, 2);
  assert.deepEqual(calls.map((call) => call.url), [TARGET, "https://cdn.vid-cdn.xyz/redirected/list.m3u8", "https://media.anilight.live/final/list.m3u8"]);
  for (const call of calls) {
    for (const name of ["Authorization", "Cookie", "Proxy-Authorization"]) assert.equal(call.headers.get(name), null);
    assert.equal(call.redirect, "manual");
    assert.equal(call.headers.get("Referer"), REFERER);
    assert.equal(call.headers.get("Origin"), "https://anizone.to");
  }
});

test("unsafe or malformed redirect destinations never escape to the client", async () => {
  for (const destination of [
    "https://unsafe.example/secret", "http://anizone.to/a", "//unsafe.example/a", "https://u:p@anizone.to/a",
    "https://anizone.to:8443/a", "https://[broken", "https://anizone.to/a\\b", `${ORIGIN}/api/proxy`,
    `https://anizone.to/${"a".repeat(12_000)}`,
  ]) {
    let cancelled = false;
    const calls = mockFetch(() => new Response(stream(["redirect body"], { cancel: () => { cancelled = true; } }), { status: 302, headers: { Location: destination } }));
    const response = await invoke({}, { EXTRA_ALLOWED_HOSTS: "relay.example" });
    assert.equal(response.status, 502);
    assert.equal(response.headers.get("Location"), null);
    assert.ok(!(await response.text()).includes(destination));
    assert.equal(calls.length, 1);
    assert.equal(cancelled, true);
  }
});

test("redirect loops, missing locations and unsupported 3xx statuses fail closed", async () => {
  const calls = mockFetch(() => new Response(null, { status: 302, headers: { Location: "/loop" } }));
  assert.equal((await invoke()).status, 502);
  assert.equal(calls.length, 6);
  for (const status of [301, 302, 303, 307, 308, 300, 305]) {
    mockFetch(() => new Response(null, { status, headers: status === 300 || status === 305 ? { Location: "https://anizone.to/a" } : {} }));
    assert.equal((await invoke()).status, 502, String(status));
  }
});

test("five approved redirects are allowed, including HEAD redirects", async () => {
  const calls = mockFetch((call, n) => n <= 5 ? new Response(null, { status: 303, headers: { Location: `/hop-${n}` } }) : new Response(null, { headers: { "Content-Type": "video/mp4", "Content-Length": "100" } }));
  const response = await invoke({ target: "https://anizone.to/video.mp4", method: "HEAD" });
  assert.equal(response.status, 200);
  assert.equal(response.body, null);
  assert.equal(response.headers.get("Content-Length"), "100");
  assert.equal(calls.length, 6);
  assert.ok(calls.every((call) => call.method === "HEAD"));
});

test("preserves media bytes, range requests and range response metadata", async () => {
  const bytes = new Uint8Array([0, 255, 1, 2, 128, 0]);
  const calls = mockFetch(() => new Response(stream([bytes.subarray(0, 1), bytes.subarray(1, 4), bytes.subarray(4)]), {
    status: 206,
    headers: {
      "Content-Type": "video/mp4", "Content-Length": "6", "Content-Range": "bytes 20-25/100", "Accept-Ranges": "bytes",
      ETag: '"media"', "Last-Modified": "Wed, 01 Jan 2025 00:00:00 GMT", "Set-Cookie": "must-not-forward", Location: "https://unsafe.example/",
    },
  }));
  const response = await invoke({ target: "https://anizone.to/media.mp4", headers: { Range: "bytes=20-25", "If-Range": '"media"', Accept: "video/*" } });
  assert.equal(response.status, 206);
  assert.deepEqual(new Uint8Array(await response.arrayBuffer()), bytes);
  for (const [name, value] of [["Content-Length", "6"], ["Content-Range", "bytes 20-25/100"], ["Accept-Ranges", "bytes"], ["ETag", '"media"']]) assert.equal(response.headers.get(name), value);
  assert.equal(response.headers.get("Set-Cookie"), null);
  assert.equal(response.headers.get("Location"), null);
  assert.equal(calls[0].headers.get("Range"), "bytes=20-25");
  assert.equal(calls[0].headers.get("If-Range"), '"media"');
  assert.equal(calls[0].headers.get("Accept"), "video/*");
  assert.equal(response.headers.get("Access-Control-Allow-Origin"), "*");
  assert.match(response.headers.get("Access-Control-Expose-Headers"), /Content-Range/);
});

test("empty non-playlist media streams complete without retaining a transfer", async () => {
  mockFetch(() => new Response("", { headers: { "Content-Type": "video/mp4", "Content-Length": "0" } }));
  const response = await invoke({ target: "https://anizone.to/empty.mp4" });
  assert.equal(response.status, 200);
  assert.equal(await response.text(), "");
  assert.equal(response.headers.get("Content-Length"), "0");
});

test("304, 416, no-content and HEAD responses preserve metadata without reading bodies", async () => {
  const calls = mockFetch(() => new Response(null, { status: 304, headers: { ETag: '"cached"' } }));
  const conditional = await invoke({ headers: { "If-None-Match": '"cached"', "If-Modified-Since": "Wed, 01 Jan 2025 00:00:00 GMT" } });
  assert.equal(conditional.status, 304);
  assert.equal(conditional.body, null);
  assert.equal(conditional.headers.get("ETag"), '"cached"');
  assert.equal(calls[0].headers.get("If-None-Match"), '"cached"');
  assert.ok(calls[0].headers.has("If-Modified-Since"));
  let cancelled = false;
  mockFetch(() => new Response(stream(["not returned"], { cancel: () => { cancelled = true; } }), { status: 416, headers: { "Content-Range": "bytes */100" } }));
  const unsatisfied = await invoke();
  assert.equal(unsatisfied.status, 416);
  assert.equal(unsatisfied.body, null);
  assert.equal(unsatisfied.headers.get("Content-Range"), "bytes */100");
  assert.equal(cancelled, true);
  for (const status of [204, 205]) {
    mockFetch(() => new Response(null, { status }));
    assert.equal((await invoke()).status, status);
  }
  mockFetch(() => playlist(stream(["do not read"], { pull: () => assert.fail("HEAD read upstream body") })));
  const head = await invoke({ method: "HEAD" });
  assert.equal(head.status, 200);
  assert.equal(head.body, null);
});

test("verified decoded text and media discard encoded representation metadata", async () => {
  for (const encoding of ["gzip", "x-gzip", "deflate", "br", "GZip, Br"]) {
    for (const contentType of ["text/vtt", "video/mp4"]) {
      mockFetch(() => new Response("decoded bytes", { headers: {
        "Content-Type": contentType, "Content-Encoding": encoding, "Content-Length": "3", "Content-Range": "bytes 0-2/3",
        "Accept-Ranges": "bytes", ETag: '"encoded-representation"', "Last-Modified": "Wed, 01 Jan 2025 00:00:00 GMT",
      } }));
      const response = await invoke({ target: "https://anizone.to/resource" }, { FETCH_DECODES_CONTENT_ENCODING: "true" });
      assert.equal(response.status, 200);
      assert.equal(await response.text(), "decoded bytes");
      for (const name of ["Content-Encoding", "Content-Length", "Content-Range", "Accept-Ranges", "ETag"]) assert.equal(response.headers.get(name), null, name);
      assert.equal(response.headers.get("Content-Type"), contentType);
      assert.equal(response.headers.get("Last-Modified"), "Wed, 01 Jan 2025 00:00:00 GMT");
    }
  }
});

test("encoded HEAD and 304 responses cannot advertise encoded validators or byte metadata", async () => {
  for (const [method, status] of [["HEAD", 200], ["GET", 304]]) {
    mockFetch(() => new Response(null, { status, headers: {
      "Content-Encoding": "gzip", "Content-Length": "3", "Content-Range": "bytes 0-2/3", "Accept-Ranges": "bytes", ETag: 'W/"encoded"',
    } }));
    const response = await invoke({ target: "https://anizone.to/media.mp4", method }, { FETCH_DECODES_CONTENT_ENCODING: "true" });
    assert.equal(response.status, status);
    assert.equal(response.body, null);
    for (const name of ["Content-Encoding", "Content-Length", "Content-Range", "Accept-Ranges", "ETag"]) assert.equal(response.headers.get(name), null, name);
  }
});

test("compressed responses fail closed until runtime decoding is explicitly verified", async () => {
  for (const optIn of [undefined, "false", "TRUE", "1"]) {
    let cancelled = false;
    let reads = 0;
    mockFetch(() => new Response(stream([new Uint8Array([31, 139, 8, 0])], { cancel: () => { cancelled = true; }, pull: () => reads++ }), {
      headers: { "Content-Encoding": "gzip", ETag: '"encoded"' },
    }));
    const response = await invoke({ target: "https://anizone.to/resource" }, { FETCH_DECODES_CONTENT_ENCODING: optIn });
    assert.equal(response.status, 502);
    assert.equal(response.headers.get("ETag"), null);
    assert.equal(cancelled, true);
    assert.equal(reads, 0);
  }
});

test("unsupported or ambiguous content encodings are rejected before reading even with decoding opt-in", async () => {
  for (const encoding of ["compress", "zstd", "gzip, zstd", "gzip,", ",gzip", "identity, gzip", "gzip; level=9"]) {
    let cancelled = false;
    let reads = 0;
    mockFetch(() => new Response(stream(["opaque encoded bytes"], { cancel: () => { cancelled = true; }, pull: () => reads++ }), { headers: { "Content-Encoding": encoding } }));
    const response = await invoke({ target: "https://anizone.to/resource" }, { FETCH_DECODES_CONTENT_ENCODING: "true" });
    assert.equal(response.status, 502, encoding);
    assert.equal(cancelled, true);
    assert.equal(reads, 0);
  }
});

test("encoded 206 responses are rejected before reading for both GET and HEAD", async () => {
  for (const encoding of ["gzip", "br", "deflate", "gzip, br"]) {
    for (const method of ["GET", "HEAD"]) {
      let cancelled = false;
      let reads = 0;
      mockFetch(() => new Response(stream(["partial"], { cancel: () => { cancelled = true; }, pull: () => reads++ }), { status: 206, headers: {
        "Content-Type": "video/mp4", "Content-Encoding": encoding, "Content-Range": "bytes 0-6/10", "Accept-Ranges": "bytes", ETag: '"encoded"',
      } }));
      const response = await invoke({ target: "https://anizone.to/resource", method }, { FETCH_DECODES_CONTENT_ENCODING: "true" });
      assert.equal(response.status, 502);
      for (const name of ["Content-Encoding", "Content-Range", "Accept-Ranges", "ETag"]) assert.equal(response.headers.get(name), null, name);
      assert.equal(cancelled, true);
      assert.equal(reads, 0);
    }
  }
});

test("identity 206 responses retain validators and byte metadata without decoding opt-in", async () => {
  for (const method of ["GET", "HEAD"]) {
    const calls = mockFetch(() => new Response("123", { status: 206, headers: {
      "Content-Encoding": " Identity ", "Content-Type": "video/mp4", "Content-Length": "3", "Content-Range": "bytes 5-7/10", "Accept-Ranges": "bytes", ETag: '"identity"',
    } }));
    const response = await invoke({ target: "https://anizone.to/media.mp4", method, headers: { Range: "bytes=5-7", "If-Range": '"identity"' } });
    assert.equal(response.status, 206);
    if (method === "GET") assert.equal(await response.text(), "123");
    else assert.equal(response.body, null);
    for (const [name, value] of [["Content-Length", "3"], ["Content-Range", "bytes 5-7/10"], ["Accept-Ranges", "bytes"], ["ETag", '"identity"']]) assert.equal(response.headers.get(name), value, name);
    assert.equal(response.headers.get("Content-Encoding"), null);
    assert.equal(calls[0].headers.get("Range"), "bytes=5-7");
    assert.equal(calls[0].headers.get("If-Range"), '"identity"');
  }
});

test("discarded 416 bodies retain valid unsatisfied ranges without advertising error-body metadata", async () => {
  for (const encoding of ["identity", "gzip", "compress"]) {
    let cancelled = false;
    let reads = 0;
    mockFetch(() => new Response(stream(["error bytes"], { cancel: () => { cancelled = true; }, pull: () => reads++ }), { status: 416, headers: {
      "Content-Encoding": encoding, "Content-Type": "text/plain", "Content-Length": String(20 * 1024 * 1024 * 1024 + 1),
      "Content-Range": "bytes */100", "Accept-Ranges": "bytes", ETag: '"selected-resource"', "Last-Modified": "Wed, 01 Jan 2025 00:00:00 GMT",
    } }));
    const response = await invoke({ target: "https://anizone.to/media.mp4", headers: { Range: "bytes=100-" } });
    assert.equal(response.status, 416);
    assert.equal(response.body, null);
    assert.equal(response.headers.get("Content-Range"), "bytes */100");
    assert.equal(response.headers.get("ETag"), encoding === "identity" ? '"selected-resource"' : null);
    assert.equal(response.headers.get("Last-Modified"), "Wed, 01 Jan 2025 00:00:00 GMT");
    for (const name of ["Content-Encoding", "Content-Length", "Content-Type", "Accept-Ranges"]) assert.equal(response.headers.get(name), null, name);
    assert.equal(cancelled, true);
    assert.equal(reads, 0);
  }
});

test("416 preserves decimal unsatisfied ranges and omits malformed or satisfied range values", async () => {
  for (const range of ["bytes */0", "BYTES */00100", "bytes */9007199254740993", "bytes 0-3/100", "bytes */*", "invalid", null]) {
    mockFetch(() => new Response("error body", { status: 416, headers: range === null ? {} : { "Content-Range": range } }));
    const response = await invoke();
    assert.equal(response.status, 416);
    assert.equal(response.body, null);
    assert.equal(response.headers.get("Content-Range"), /^bytes \*\/\d+$/i.test(range || "") ? range : null);
  }
});

test("verified decoded playlists still rewrite safely without upstream representation metadata", async () => {
  mockFetch(() => playlist("#EXTM3U\nsegment.ts\n", { headers: {
    "Content-Encoding": "gzip", "Content-Length": "3", "Content-Range": "bytes 0-2/3", "Accept-Ranges": "bytes", ETag: '"encoded"',
  } }));
  const response = await invoke({}, { FETCH_DECODES_CONTENT_ENCODING: "true" });
  assert.equal(response.status, 200);
  assert.ok((await response.text()).includes(relayUrl("https://cdn.vid-cdn.xyz/show/segment.ts")));
  for (const name of ["Content-Encoding", "Content-Length", "Content-Range", "Accept-Ranges", "ETag"]) assert.equal(response.headers.get(name), null, name);
});

test("disguised extensionless playlists and chunk-split UTF-8 BOMs cannot bypass rewriting", async () => {
  const body = encoder.encode('\uFEFF#EXTM3U\n#EXT-X-MAP:URI="init.mp4"\nsegment.ts\n');
  mockFetch(() => new Response(stream([...body].map((byte) => new Uint8Array([byte]))), { headers: { "Content-Type": "image/jpeg" } }));
  const response = await invoke({ target: "https://anizone.to/opaque" });
  assert.equal(response.status, 200);
  assert.match(response.headers.get("Content-Type"), /mpegurl/);
  const output = await response.text();
  assert.ok(output.includes(relayUrl("https://anizone.to/init.mp4")));
  assert.ok(output.includes(relayUrl("https://anizone.to/segment.ts")));
  mockFetch(() => new Response("#EXTM3U\nhttps://unsafe.example/segment.ts\n", { headers: { "Content-Type": "application/octet-stream" } }));
  assert.equal((await invoke({ target: "https://anizone.to/opaque" })).status, 502);
});

test("HLS classification accepts m3u and MIME manifests and refuses partial playlists", async () => {
  for (const [target, type] of [["https://anizone.to/list.m3u", "text/plain"], ["https://anizone.to/opaque", "application/x-mpegURL"]]) {
    mockFetch(() => new Response("#EXTM3U\nsegment.ts\n", { headers: { "Content-Type": type } }));
    const response = await invoke({ target });
    assert.equal(response.status, 200);
    assert.ok((await response.text()).includes(relayUrl("https://anizone.to/segment.ts")));
  }
  for (const target of [TARGET, "https://anizone.to/opaque"]) {
    mockFetch(() => new Response("#EXTM3U\nsegment.ts\n", { status: 206 }));
    assert.equal((await invoke({ target })).status, 502);
  }
});

test("rejects oversized declared and chunked playlists before buffering the full response", async () => {
  let cancelled = 0;
  let reads = 0;
  mockFetch(() => playlist(stream(["#EXTM3U\n"], { cancel: () => cancelled++, pull: () => reads++ }), { headers: { "Content-Length": "1500001" } }));
  assert.equal((await invoke()).status, 502);
  assert.equal(reads, 0);
  assert.equal(cancelled, 1);
  const chunk = new Uint8Array(600_000).fill(32);
  mockFetch(() => playlist(stream(["#EXTM3U\n", chunk, chunk, chunk, "must not read"], { cancel: () => cancelled++, pull: () => reads++ })));
  assert.equal((await invoke()).status, 502);
  assert.equal(reads, 4);
  assert.equal(cancelled, 2);
});

test("playlist size uses UTF-8 bytes and also applies after prefix sniffing", async () => {
  for (const [target, body, headers] of [
    [TARGET, `#EXTM3U\n#${"é".repeat(750_000)}`, {}],
    ["https://anizone.to/opaque", `#EXTM3U\n#${"x".repeat(1_500_000)}`, { "Content-Type": "image/jpeg" }],
  ]) {
    mockFetch(() => new Response(body, { headers }));
    assert.equal((await invoke({ target })).status, 502);
  }
});

test("resource count and rewritten output size are bounded", async () => {
  mockFetch(() => playlist(`#EXTM3U\n${"s.ts\n".repeat(10_001)}`));
  assert.equal((await invoke()).status, 502);
  mockFetch(() => playlist(`#EXTM3U\n${"s.ts\n".repeat(2_000)}`));
  assert.equal((await invoke({ referer: `https://anizone.to/${"r".repeat(4_000)}` })).status, 502);
});

test("invalid HLS headers and UTF-8, DASH and excessive sniff prefixes are rejected", async () => {
  for (const body of ["not a playlist", new Uint8Array([35, 69, 88, 84, 77, 51, 85, 10, 255])]) {
    mockFetch(() => playlist(body));
    assert.equal((await invoke()).status, 502);
  }
  for (const [target, type] of [["https://anizone.to/list.mpd", "text/plain"], ["https://anizone.to/opaque", "application/dash+xml"]]) {
    mockFetch(() => new Response("<MPD/>", { headers: { "Content-Type": type } }));
    assert.equal((await invoke({ target })).status, 502);
  }
  mockFetch(() => new Response(" ".repeat(512) + "#EXTM3U\nhttps://unsafe.example/a\n"));
  assert.equal((await invoke({ target: "https://anizone.to/opaque" })).status, 502);
});

test("CR-only playlists are rewritten and embedded control characters cannot hide URI attributes", async () => {
  mockFetch(() => playlist('#EXTM3U\r#EXT-X-MAP:URI="init.mp4"\rsegment.ts\r'));
  const valid = await invoke();
  assert.equal(valid.status, 200);
  const output = await valid.text();
  assert.ok(output.includes(relayUrl("https://cdn.vid-cdn.xyz/show/init.mp4")));
  assert.ok(output.includes(relayUrl("https://cdn.vid-cdn.xyz/show/segment.ts")));
  mockFetch(() => playlist('#EXTM3U\r#EXT-X-MAP:URI="https://unsafe.example/init.mp4"\r'));
  assert.equal((await invoke()).status, 502);
  for (const control of ["\u0000", "\u000b", "\u0085", "\u2028", "\u2029"]) {
    mockFetch(() => playlist(`#EXTM3U\n#EXT-X-MAP:${control}URI="https://unsafe.example/init.mp4"\n`));
    assert.equal((await invoke()).status, 502);
  }
});

test("fragments and trailing hostname dots are removed from upstream targets and referers", async () => {
  const calls = mockFetch(() => new Response("media"));
  const response = await invoke({ target: "https://ANIZONE.to.:443/media.mp4#fragment", referer: "https://anizone.to./page#fragment" });
  assert.equal(await response.text(), "media");
  assert.equal(calls[0].url, "https://anizone.to/media.mp4");
  assert.equal(calls[0].headers.get("Referer"), "https://anizone.to/page");
  assert.equal(calls[0].headers.get("Origin"), "https://anizone.to");
});

test("fetch failures and upstream error bodies cannot reveal tokens or signed URLs", async () => {
  mockFetch(() => { throw new Error(`fetch failed for signed-secret-url with ${TOKEN}`); });
  const failed = await invoke();
  assert.equal(failed.status, 502);
  assert.deepEqual(await failed.json(), { error: "Upstream request failed" });
  let cancelled = false;
  mockFetch(() => new Response(stream([`secret ${TOKEN}`], { cancel: () => { cancelled = true; } }), { status: 403 }));
  const blocked = await invoke();
  assert.equal(blocked.status, 502);
  assert.ok(!(await blocked.text()).includes(TOKEN));
  assert.equal(cancelled, true);
});

test("headers and all redirects share one deadline", async (t) => {
  t.mock.timers.enable({ apis: ["setTimeout"] });
  let signal;
  const calls = mockFetch((call, n) => {
    signal = call.signal;
    if (n === 1) {
      t.mock.timers.tick(15_000);
      return new Response(null, { status: 302, headers: { Location: "/next" } });
    }
    t.mock.timers.tick(5_001);
    return new Promise(() => {});
  });
  const response = await invoke();
  assert.equal(response.status, 502);
  assert.equal(signal.aborted, true);
  assert.equal(calls.length, 2);
});

test("a late fetch result after cancellation has its body cancelled", async (t) => {
  t.mock.timers.enable({ apis: ["setTimeout"] });
  const fetched = deferred();
  mockFetch(() => fetched.promise);
  const pending = invoke();
  t.mock.timers.tick(20_001);
  assert.equal((await pending).status, 502);
  const cancelled = deferred();
  fetched.resolve(new Response(stream(["late bytes"], { cancel: () => cancelled.resolve() })));
  await cancelled.promise;
});

test("playlist body reads and media sniffing share the header deadline", async (t) => {
  t.mock.timers.enable({ apis: ["setTimeout"] });
  for (const target of [TARGET, "https://anizone.to/opaque"]) {
    const reading = deferred();
    let cancelled = false;
    mockFetch(() => new Response(new ReadableStream({
      pull() { reading.resolve(); },
      cancel() { cancelled = true; },
    }, { highWaterMark: 0 })));
    const pending = invoke({ target });
    await reading.promise;
    t.mock.timers.tick(20_001);
    assert.equal((await pending).status, 502);
    assert.equal(cancelled, true);
  }
});

test("slow or failed reader cancellation cannot hold a timed-out request open", async (t) => {
  t.mock.timers.enable({ apis: ["setTimeout"] });
  for (const cancel of [() => new Promise(() => {}), () => Promise.reject(new Error("cancel failed"))]) {
    const reading = deferred();
    mockFetch(() => playlist(new ReadableStream({ pull() { reading.resolve(); }, cancel }, { highWaterMark: 0 })));
    const pending = invoke();
    await reading.promise;
    t.mock.timers.tick(20_001);
    assert.equal((await pending).status, 502);
  }
});

test("media streams have an idle deadline after response headers", async (t) => {
  t.mock.timers.enable({ apis: ["setTimeout"] });
  let cancelled = false;
  mockFetch(() => new Response(new ReadableStream({ start(controller) { controller.enqueue(encoder.encode("media")); }, cancel() { cancelled = true; } })));
  const response = await invoke({ target: "https://anizone.to/movie.mp4" });
  t.mock.timers.tick(30_001);
  await assert.rejects(response.text(), /timed out/);
  assert.equal(cancelled, true);
});

test("active media can exceed the header budget and resets its idle deadline", async (t) => {
  t.mock.timers.enable({ apis: ["setTimeout"] });
  let upstream;
  mockFetch(() => new Response(new ReadableStream({ start(controller) { upstream = controller; controller.enqueue(encoder.encode("first")); } })));
  const response = await invoke({ target: "https://anizone.to/movie.mp4" });
  const reader = response.body.getReader();
  assert.equal(new TextDecoder().decode((await reader.read()).value), "first");
  t.mock.timers.tick(20_001);
  upstream.enqueue(encoder.encode("second"));
  assert.equal(new TextDecoder().decode((await reader.read()).value), "second");
  t.mock.timers.tick(20_001);
  upstream.close();
  assert.equal((await reader.read()).done, true);
});

test("client cancellation aborts fetch, body reads and returned streams", async () => {
  const early = new AbortController();
  early.abort();
  let calls = mockFetch(() => { throw new Error("Must not fetch"); });
  assert.equal((await invoke({ signal: early.signal })).status, 502);
  assert.equal(calls.length, 0);

  const client = new AbortController();
  let fetchSignal;
  const started = deferred();
  mockFetch((call) => { fetchSignal = call.signal; started.resolve(); return new Promise(() => {}); });
  const pending = invoke({ signal: client.signal });
  await started.promise;
  client.abort();
  assert.equal((await pending).status, 502);
  assert.equal(fetchSignal.aborted, true);

  const streamingClient = new AbortController();
  let cancelled = false;
  calls = mockFetch(() => new Response(new ReadableStream({ start(controller) { controller.enqueue(encoder.encode("media")); }, cancel() { cancelled = true; } })));
  const response = await invoke({ target: "https://anizone.to/movie.mp4", signal: streamingClient.signal });
  streamingClient.abort();
  await assert.rejects(response.text(), /cancelled/);
  assert.equal(cancelled, true);
  assert.equal(calls[0].signal.aborted, true);
});

test("downstream cancellation reaches the upstream reader and fetch signal", async () => {
  let cancelled = false;
  const calls = mockFetch(() => new Response(new ReadableStream({ start(controller) { controller.enqueue(encoder.encode("media")); }, cancel() { cancelled = true; } })));
  const response = await invoke({ target: "https://anizone.to/movie.mp4" });
  await response.body.cancel();
  assert.equal(cancelled, true);
  assert.equal(calls[0].signal.aborted, true);
});

test("media reader failures terminate streaming and release resources", async () => {
  let upstream;
  const calls = mockFetch(() => new Response(new ReadableStream({ start(controller) { upstream = controller; controller.enqueue(encoder.encode("media")); } })));
  const response = await invoke({ target: "https://anizone.to/movie.mp4" });
  upstream.error(new Error("fixture stream failure"));
  await assert.rejects(response.arrayBuffer(), /fixture stream failure/);
  assert.equal(calls[0].signal.aborted, true);
});

test("declared media limits reject oversized resources without consuming their bodies", async () => {
  let cancelled = false;
  let reads = 0;
  mockFetch(() => new Response(stream(["media", "unused"], { cancel: () => { cancelled = true; }, pull: () => reads++ }), { headers: { "Content-Length": String(20 * 1024 * 1024 * 1024 + 1) } }));
  assert.equal((await invoke({ target: "https://anizone.to/movie.mp4" })).status, 502);
  assert.equal(cancelled, true);
  assert.equal(reads, 0);
});

test("concurrency includes returned media streams and releases slots on completion or cancellation", async (t) => {
  const bodies = [];
  t.after(async () => { await Promise.all(bodies.map((body) => body.cancel().catch(() => {}))); });
  const calls = mockFetch(() => new Response(new ReadableStream({ start(controller) { controller.enqueue(encoder.encode("media")); } })));
  for (let i = 0; i < 16; i++) {
    const response = await invoke({ target: "https://anizone.to/movie.mp4" });
    assert.equal(response.status, 200);
    bodies.push(response.body);
  }
  const busy = await invoke({ target: "https://anizone.to/movie.mp4" });
  assert.equal(busy.status, 429);
  assert.equal(busy.headers.get("Retry-After"), "1");
  assert.equal(calls.length, 16);
  await bodies.shift().cancel();
  const replacement = await invoke({ target: "https://anizone.to/movie.mp4" });
  assert.equal(replacement.status, 200);
  bodies.push(replacement.body);
  await Promise.all(bodies.splice(0).map((body) => body.cancel()));
  mockFetch(() => new Response("done"));
  for (let i = 0; i < 20; i++) assert.equal(await (await invoke({ target: "https://anizone.to/movie.mp4" })).text(), "done");
});

test("failed requests and timed-out streams do not leak concurrency slots", async (t) => {
  t.mock.timers.enable({ apis: ["setTimeout"] });
  for (let i = 0; i < 20; i++) {
    mockFetch(() => playlist("#EXTM3U\nhttps://unsafe.example/a\n"));
    assert.equal((await invoke()).status, 502);
    mockFetch(() => new Response(new ReadableStream({ start(controller) { controller.enqueue(encoder.encode("media")); } })));
    const response = await invoke({ target: "https://anizone.to/movie.mp4" });
    assert.equal(response.status, 200);
    t.mock.timers.tick(30_001);
    await assert.rejects(response.text(), /timed out/);
  }
});
