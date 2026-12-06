import test from "node:test";
import assert from "node:assert/strict";
import { isUnsafeAddress, parseHttpsUrl, assertSafeUrl } from "../src/security.js";
import { AppError } from "../src/errors.js";

test("rejects private, loopback, link-local and IP-literal destinations", async () => {
  for (const address of ["0.0.0.0", "127.0.0.1", "10.0.0.1", "100.64.0.1", "172.16.0.1", "192.0.2.1", "192.168.1.1", "169.254.1.1", "198.18.0.1", "203.0.113.1", "::1", "::ffff:127.0.0.1", "::ffff:7f00:1", "64:ff9b::a00:1", "fc00::1", "fe80::1", "ff02::1"]) {
    assert.equal(isUnsafeAddress(address), true, address);
  }
  assert.throws(() => parseHttpsUrl("http://example.com/video"), AppError);
  assert.throws(() => parseHttpsUrl("https://user:pass@example.com/video"), AppError);
  assert.throws(() => parseHttpsUrl("https://127.0.0.1/video"), AppError);
  assert.throws(() => parseHttpsUrl("https://[2606:4700:4700::1111]/video"), AppError);
  await assert.rejects(() => assertSafeUrl("https://other.example/video", new Set(["example.com"]), { resolveDns: false }), /not allowed/);
});

test("safe URL validation keeps exact host allowlists", async () => {
  const url = await assertSafeUrl("https://media.example/video.m3u8?sig=redacted", new Set(["media.example"]), { resolveDns: false });
  assert.equal(url.hostname, "media.example");
  await assert.rejects(() => assertSafeUrl("https://media.example.evil/video", new Set(["media.example"]), { resolveDns: false }));
});
