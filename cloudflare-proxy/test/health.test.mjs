import assert from "node:assert/strict";
import { test } from "node:test";
import { onRequest } from "../functions/api/health.ts";

test("health reports configuration without exposing the relay token", async () => {
  for (const [env, configured] of [[{}, false], [{ PROXY_TOKEN: "fixture-secret" }, true]]) {
    const response = onRequest({ request: new Request("https://relay.example/api/health"), env });
    assert.equal(response.status, 200);
    assert.deepEqual(await response.json(), { ok: true, configured });
    assert.equal(response.headers.get("Cache-Control"), "no-store");
    assert.equal(response.headers.get("X-Content-Type-Options"), "nosniff");
  }
});

test("health HEAD keeps metadata and omits the body", () => {
  const response = onRequest({ request: new Request("https://relay.example/api/health", { method: "HEAD" }), env: {} });
  assert.equal(response.status, 200);
  assert.equal(response.body, null);
  assert.match(response.headers.get("Content-Type"), /application\/json/);
});

test("health rejects unsupported methods", () => {
  const response = onRequest({ request: new Request("https://relay.example/api/health", { method: "POST" }), env: {} });
  assert.equal(response.status, 405);
  assert.equal(response.headers.get("Allow"), "GET, HEAD");
});
