import test from "node:test";
import assert from "node:assert/strict";
import { readFile } from "node:fs/promises";
import { loadConfig, PROVIDERS, publicProvider } from "../src/config.js";
import { createAniZoneAdapter } from "../src/providers/anizone.js";

const contract = JSON.parse(await readFile(new URL("./fixtures/client-provider-contract.json", import.meta.url), "utf8"));

test("Android's AniZone capability fixture matches the backend registry and adapter", () => {
  const adapter = createAniZoneAdapter({ fetchImpl: () => assert.fail("Unexpected fixture request") });

  assert.deepEqual(publicProvider(PROVIDERS.find((provider) => provider.id === "anizone")), contract.providers[0]);
  assert.deepEqual(publicProvider(adapter), contract.providers[0]);
});

test("AniZone rejects Dub without fetching a provider page", async () => {
  let requests = 0;
  const adapter = createAniZoneAdapter({ fetchImpl: () => {
    requests++;
    assert.fail("Dub must fail before a request");
  } });

  await assert.rejects(adapter.resolve({ audio: "dub" }, { signal: new AbortController().signal }), { code: "NO_STREAM" });
  assert.equal(requests, 0);
});

test("Android's server budget contract tracks the backend's default resolution deadline", () => {
  assert.equal(loadConfig({}).resolveDeadlineMs, contract.resolveDeadlineMs);
});
