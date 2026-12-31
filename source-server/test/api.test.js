import test from "node:test";
import assert from "node:assert/strict";
import http from "node:http";
import { createHash, randomBytes } from "node:crypto";
import { createServer } from "../src/server.js";
import { loadConfig } from "../src/config.js";

const TOKEN = "test-source-token";
const APP_USER_AGENT = "ski-animeapp/1.1";
const config = loadConfig({
  SOURCE_PROXY_TOKEN: TOKEN,
  PUBLIC_BASE_URL: "https://relay.example",
  MEDIA_HOST_ALLOWLIST: "media.example",
  HOST: "127.0.0.1",
  PORT: "0",
});

function fakeProvider() {
  return {
    id: "anizone",
    name: "AniZone",
    audio: ["sub"],
    languages: ["all"],
    implemented: true,
    siteHosts: new Set(["provider.example"]),
    async resolve(input, { signal }) {
      if (input.audio === "dub") throw new Error("not dub");
      await new Promise((resolve, reject) => {
        const timer = setTimeout(resolve, 2);
        signal.addEventListener("abort", () => { clearTimeout(timer); reject(new Error("cancelled")); }, { once: true });
      });
      return {
        provider: { id: "anizone", name: "AniZone" },
        stream: {
          url: "https://media.example/video.m3u8?sig=secret",
          pageUrl: "https://provider.example/anime/example/1",
          kind: "hls",
          audio: "sub",
          qualities: ["720p"],
          subtitles: [],
          expiresAt: new Date(Date.now() + 60_000).toISOString(),
        },
      };
    },
  };
}

async function start(options = {}) {
  const server = createServer({
    config,
    providers: new Map([["anizone", fakeProvider()]]),
    resolverOptions: { resolveDns: false },
    ...options,
  });
  await new Promise((resolve) => server.listen(0, "127.0.0.1", resolve));
  const address = server.address();
  return { server, base: `http://127.0.0.1:${address.port}` };
}

const resolveBody = {
  anime: { anilistId: 1, titles: ["Example"] },
  episode: 1,
  audio: "sub",
  quality: "720p",
  providerId: null,
  excludeProviderIds: [],
};

test("disconnecting a resolve client aborts the provider socket", { timeout: 2_000 }, async (t) => {
  let reached;
  let stopped;
  const started = new Promise((resolve) => { reached = resolve; });
  const cancelled = new Promise((resolve) => { stopped = resolve; });
  const provider = { ...fakeProvider(), resolve: async (_, { signal }) => {
    reached();
    return new Promise((_, reject) => {
      signal.addEventListener("abort", () => { stopped(true); reject(new Error("cancelled")); }, { once: true });
    });
  } };
  const { server, base } = await start({ providers: new Map([[provider.id, provider]]) });
  t.after(() => { server.closeAllConnections(); server.close(); });
  const abort = new AbortController();
  const pending = fetch(`${base}/api/v1/resolve`, { method: "POST", signal: abort.signal,
    headers: { "User-Agent": APP_USER_AGENT, Authorization: `Bearer ${TOKEN}`, "Content-Type": "application/json" },
    body: JSON.stringify(resolveBody) }).catch(() => {});
  await started;
  abort.abort();
  assert.equal(await cancelled, true);
  await pending;
});

test("health is public and provider/resolve/proxy routes require bearer authentication", async (t) => {
  const { server, base } = await start();
  t.after(() => { server.closeAllConnections(); server.close(); });
  const health = await fetch(`${base}/api/health`, { headers: { "User-Agent": APP_USER_AGENT } });
  assert.equal(health.status, 200);
  assert.deepEqual(await health.json(), { ok: true, configured: true });
  const wrongAgent = await fetch(`${base}/api/v1/providers`, { headers: { "User-Agent": "Mozilla/5.0", Authorization: `Bearer ${TOKEN}` } });
  assert.equal(wrongAgent.status, 403);
  assert.equal((await wrongAgent.json()).error.code, "CLIENT_NOT_ALLOWED");
  for (const [method, url] of [["GET", "/api/v1/providers"], ["POST", "/api/v1/resolve"], ["POST", "/api/v1/pair/create"], ["GET", "/api/proxy"], ["HEAD", "/api/proxy"]]) {
    const response = await fetch(`${base}${url}?token=${TOKEN}`, { method, headers: { "User-Agent": APP_USER_AGENT } });
    assert.equal(response.status, 401);
  }
  const query = await fetch(`${base}/api/v1/providers?access_token=${TOKEN}`, { headers: { "User-Agent": APP_USER_AGENT, Authorization: `Bearer ${TOKEN}` } });
  assert.equal(query.status, 400);
  const invalidToken = await fetch(`${base}/api/v1/providers`, { headers: { Authorization: "Bearer invalid", "User-Agent": APP_USER_AGENT } });
  assert.equal(invalidToken.status, 401);
});

test("device access is verified separately, revocable, and requires a configured service", async t => {
  const device = `skd_${randomBytes(24).toString("base64url")}`;
  const hash = createHash("sha256").update(device).digest("hex");
  const options = loadConfig({ SOURCE_PROXY_TOKEN: TOKEN, SOURCE_DEVICE_KEY_HASHES: hash });
  const { server, base } = await start({ config: options });
  t.after(() => { server.closeAllConnections(); server.close(); });
  const get = (path, key) => fetch(`${base}/api/v1/${path}`, {
    headers: { "User-Agent": APP_USER_AGENT, Authorization: `Bearer ${key}` }
  });
  assert.deepEqual(await (await get("access", device)).json(), { deviceAccess: true });
  assert.deepEqual(await (await get("access", TOKEN)).json(), { deviceAccess: false });
  assert.equal((await get("providers", device)).status, 200);
  assert.equal((await get("providers", hash)).status, 401);
  options.deviceKeyHashes.clear();
  assert.equal((await get("providers", device)).status, 401);
  options.deviceKeyHashes.add(hash);
  options.token = "";
  assert.equal((await get("access", device)).status, 401);
  assert.throws(() => loadConfig({ SOURCE_DEVICE_KEY_HASHES: device }), /digests/);
});

test("a legacy public configuration with no source token fails closed", async (t) => {
  const publicConfig = loadConfig({
    SOURCE_AUTH_MODE: "public",
    PUBLIC_BASE_URL: "https://api.banime.top",
    HOST: "127.0.0.1",
    PORT: "4124",
    MEDIA_HOST_ALLOWLIST: "media.example",
  });
  const { server, base } = await start({ config: publicConfig });
  t.after(() => { server.closeAllConnections(); server.close(); });
  const health = await fetch(`${base}/api/health`, { headers: { "User-Agent": APP_USER_AGENT } });
  assert.deepEqual(await health.json(), { ok: true, configured: false });
  const catalog = await fetch(`${base}/api/v1/providers`, { headers: { "User-Agent": APP_USER_AGENT } });
  assert.equal(catalog.status, 401);
});

test("returns supported providers and validates input and unsupported providers", async (t) => {
  const { server, base } = await start();
  t.after(() => { server.closeAllConnections(); server.close(); });
  const headers = { Authorization: `Bearer ${TOKEN}`, "Content-Type": "application/json" };
  const appHeaders = { ...headers, "User-Agent": APP_USER_AGENT };
  const catalog = await fetch(`${base}/api/v1/providers`, { headers: appHeaders });
  assert.equal(catalog.status, 200);
  const advertised = (await catalog.json()).providers;
  assert.deepEqual(advertised[0], { id: "anizone", name: "AniZone", audio: ["sub"], languages: ["all"], implemented: true });
  assert.deepEqual(advertised.map((provider) => provider.id), ["anizone"]);
  const invalid = await fetch(`${base}/api/v1/resolve`, { method: "POST", headers: appHeaders, body: JSON.stringify({ ...resolveBody, audio: "lossless" }) });
  assert.equal(invalid.status, 400);
  assert.equal((await invalid.json()).error.code, "INVALID_INPUT");
  const unsupported = await fetch(`${base}/api/v1/resolve`, { method: "POST", headers: appHeaders, body: JSON.stringify({ ...resolveBody, providerId: "anihq" }) });
  assert.equal(unsupported.status, 404);
  assert.equal((await unsupported.json()).error.code, "UNSUPPORTED_PROVIDER");
});

test("returns a compatible success object and never exposes source credentials", async (t) => {
  const { server, base } = await start();
  t.after(() => { server.closeAllConnections(); server.close(); });
  const response = await fetch(`${base}/api/v1/resolve`, {
    method: "POST",
    headers: { Authorization: `Bearer ${TOKEN}`, "Content-Type": "application/json", "User-Agent": APP_USER_AGENT },
    body: JSON.stringify(resolveBody),
  });
  assert.equal(response.status, 200);
  const value = await response.json();
  assert.equal(value.provider.id, "anizone");
  assert.equal(value.stream.audio, "sub");
  assert.equal(value.stream.kind, "hls");
  assert.equal(value.stream.pageUrl, "https://provider.example/anime/example/1");
  assert.equal(value.stream.url, "https://media.example/video.m3u8?sig=secret");
  assert.equal("headers" in value.stream, false);
  assert.equal("token" in value, false);
});

test("cancels a losing provider when a direct stream is ready", async () => {
  let cancelled = false;
  const slow = {
    id: "slow",
    siteHosts: new Set(["provider.example"]),
    async resolve(_input, { signal }) {
      await new Promise((resolve, reject) => {
        const timer = setTimeout(resolve, 500);
        signal.addEventListener("abort", () => { cancelled = true; clearTimeout(timer); reject(new Error("cancelled")); }, { once: true });
      });
      return null;
    },
  };
  const { createResolver } = await import("../src/resolver.js");
  const resolver = createResolver({
    config: { mediaHosts: new Set(["media.example"]), providerHosts: new Set(["provider.example"]), providerDeadlineMs: 7000, resolveDeadlineMs: 15000, maxRedirects: 2 },
    providers: new Map([["slow", slow], ["anizone", fakeProvider()]]),
    resolveDns: false,
  });
  const result = await resolver.resolve({ ...resolveBody, excludeProviderIds: [] });
  assert.equal(result.provider.id, "anizone");
  await new Promise((resolve) => setTimeout(resolve, 10));
  assert.equal(cancelled, true);
});

test("times out a provider independently within the overall resolve deadline", async () => {
  const neverFinishes = {
    id: "anizone",
    siteHosts: new Set(["provider.example"]),
    async resolve(_input, { signal }) {
      await new Promise((resolve, reject) => {
        signal.addEventListener("abort", () => reject(new Error("request cancelled")), { once: true });
      });
      return null;
    },
  };
  const { createResolver } = await import("../src/resolver.js");
  const resolver = createResolver({
    config: { mediaHosts: new Set(["media.example"]), providerHosts: new Set(["provider.example"]), providerDeadlineMs: 15, resolveDeadlineMs: 200, maxRedirects: 2 },
    providers: new Map([["anizone", neverFinishes]]),
    resolveDns: false,
  });
  await assert.rejects(() => resolver.resolve({ ...resolveBody }), (error) => error.code === "TIMEOUT");
});
