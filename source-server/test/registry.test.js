import test from "node:test";
import assert from "node:assert/strict";
import { verifiedRegistry } from "../scripts/provider-coverage.mjs";
import { createProviders, needsRecheck } from "../src/providers/index.js";
import { createResolver, validateResolveRequest } from "../src/resolver.js";

const cases = ["one", "two", "three"].map((label) => ({ label, episode: 1 }));
const checks = (providerId, audio) => cases.map(({ label, episode }) => ({ providerId, audio, case: label, episode }));

test("registry freshness expires after one week and unknown timestamps require rechecking", () => {
  const checkedAt = "2026-06-01T00:00:00Z";
  assert.equal(needsRecheck(checkedAt, Date.parse("2026-06-07T23:59:59Z")), false);
  assert.equal(needsRecheck(checkedAt, Date.parse("2026-06-08T00:00:00Z")), true);
  assert.equal(needsRecheck(checkedAt, Date.parse("2026-05-30T00:00:00Z")), true);
  assert.equal(needsRecheck(undefined), true);
});

test("publication needs distinct titles, two verified providers and both audio modes for every case", () => {
  const sub = checks("first", "sub");
  const dub = checks("second", "dub");
  assert.throws(() => verifiedRegistry([...sub, ...checks("second", "sub")], cases), /one dub/);
  assert.throws(() => verifiedRegistry([...sub, ...checks("first", "dub"), dub[0], dub[0]], cases), /1 of 2/);
  assert.throws(() => verifiedRegistry([...sub, ...dub.slice(1)], cases), /one dub/);
  const registry = verifiedRegistry([...sub, ...dub, checks("first", "dub")[0]], cases);
  assert.deepEqual(registry.providers.first.audio, ["sub"]);
  assert.deepEqual(registry.providers.second.audio, ["dub"]);
  assert.equal(registry.providers.first.checks.length, 3);
});

test("public coverage evidence omits private provider response fields", () => {
  const items = [...checks("first", "sub"), ...checks("second", "dub")].map(item => ({
    ...item, kind: "hls", url: "https://media.example/file", headers: {}, host: "media.example"
  }));
  const registry = verifiedRegistry(items, cases);
  assert.deepEqual(registry.providers.first.checks[0], { case: "one", episode: 1, audio: "sub", kind: "hls" });
});

const input = { anime: { titles: ["Example"] }, episode: 1, audio: "sub", excludeProviderIds: [] };
const config = { mediaHosts: new Set(["media.example"]), providerDeadlineMs: 500, resolveDeadlineMs: 1500 };

test("pinned lookups cannot activate disabled providers or unverified audio", async () => {
  const providers = createProviders({ providerStatus: { anilight: { audio: ["dub"] }, anihq: { audio: ["sub"] } } });
  const resolver = createResolver({ config, providers });
  for (const providerId of ["anihq", "anilight", "123anime", "animeonsen"]) {
    const pinned = { ...input, providerId };
    assert.throws(() => validateResolveRequest(pinned, providers), { code: "UNSUPPORTED_PROVIDER", status: 404 });
    await assert.rejects(resolver.resolve(pinned), { code: "UNSUPPORTED_PROVIDER" });
  }
});

function provider(id, resolve) {
  return { id, name: id, siteHosts: new Set(["site.example"]), resolve };
}

function success(id, audio) {
  return { provider: { id }, stream: { url: "https://media.example/file", pageUrl: "https://site.example/", audio, kind: "progressive" } };
}

test("a freed slot starts the next lookup while the other provider is still pending", async () => {
  let aborted = false;
  let active = 0;
  const slow = provider("slow", (_, { signal }) => new Promise((_, reject) => {
    active++;
    signal.addEventListener("abort", () => { aborted = true; active--; reject(signal.reason); });
  }));
  const first = provider("first", async () => {
    active++;
    await Promise.resolve();
    active--;
    throw new Error("failed");
  });
  const next = provider("next", async () => {
    assert.equal(active, 1);
    assert.equal(aborted, false);
    return success("next", "sub");
  });
  const providers = new Map([slow, first, next].map((p) => [p.id, p]));
  const resolver = createResolver({ config, providers, resolveDns: false });
  assert.equal((await resolver.resolve(input)).provider.id, "next");
  assert.equal(aborted, true);
});

test("cooldown is per audio, expires and retains a failed provider as a last resort", async () => {
  let now = 1;
  let calls = 0;
  const first = provider("first", () => { calls++; throw new Error("failed"); });
  const second = provider("second", ({ audio }) => success("second", audio));
  const providers = new Map([[first.id, first], [second.id, second]]);
  const resolver = createResolver({ config, providers, resolveDns: false, now: () => now });
  for (let i = 0; i < 3; i++) await resolver.resolve(input);
  assert.equal(calls, 2);
  await resolver.resolve({ ...input, audio: "dub" });
  assert.equal(calls, 3);
  await assert.rejects(resolver.resolve({ ...input, excludeProviderIds: ["second"] }), { code: "NO_STREAM" });
  assert.equal(calls, 4);
  now += 61_000;
  await resolver.resolve(input);
  assert.equal(calls, 5);
});
