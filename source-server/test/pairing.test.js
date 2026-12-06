import test from "node:test";
import assert from "node:assert/strict";
import { generateKeyPairSync } from "node:crypto";
import { createPairing, pairingChallenge } from "../src/pairing.js";

const key = () => generateKeyPairSync("ec", { namedCurve: "prime256v1" }).publicKey
  .export({ type: "spki", format: "der" }).toString("base64");
const unavailable = { code: "PAIRING_UNAVAILABLE" };

test("pairing requires device approval and separate secrets, then delivers ciphertext once", () => {
  const api = createPairing();
  const tvKey = key();
  const phoneKey = key();
  const tv = api.request("create", { publicKey: tvKey, device: "TV" });
  const phone = api.request("claim", { code: tv.code, publicKey: phoneKey, device: "Phone" });
  assert.equal(phone.challenge, pairingChallenge(tv.id, tvKey, phoneKey));
  const status = api.request("status", { id: tv.id }, tv.secret);
  assert.equal(status.publicKey, phoneKey);
  assert.equal(status.challenge, phone.challenge);
  assert.equal(status.approved, false);
  const envelope = { id: tv.id, nonce: Buffer.alloc(12).toString("base64"), ciphertext: Buffer.alloc(48, 7).toString("base64") };
  assert.throws(() => api.request("send", envelope, phone.secret), unavailable);
  assert.throws(() => api.request("approve", { id: tv.id, approved: true }, phone.secret), unavailable);
  assert.throws(() => api.request("status", { id: tv.id }, "x".repeat(43)), unavailable);
  api.request("approve", { id: tv.id, approved: true }, tv.secret);
  api.request("send", envelope, phone.secret);
  assert.throws(() => api.request("send", envelope, phone.secret), unavailable);
  assert.throws(() => api.request("receive", { id: tv.id }, phone.secret), unavailable);
  const received = api.request("receive", { id: tv.id }, tv.secret);
  assert.equal(received.ciphertext, envelope.ciphertext);
  assert.throws(() => api.request("receive", { id: tv.id }, tv.secret), unavailable);
});

test("expired, denied and already claimed codes are unusable", () => {
  let now = 0;
  const api = createPairing({ now: () => now, ttlMs: 100 });
  const create = () => api.request("create", { publicKey: key() });
  const tv = create();
  api.request("claim", { code: tv.code, publicKey: key() });
  assert.throws(() => api.request("claim", { code: tv.code, publicKey: key() }), unavailable);
  api.request("approve", { id: tv.id, approved: false }, tv.secret);
  assert.throws(() => api.request("status", { id: tv.id }, tv.secret), unavailable);
  const next = create();
  now = 101;
  assert.throws(() => api.request("claim", { code: next.code, publicKey: key() }), unavailable);
});

test("guesses are rate limited independently from polling and state is bounded", () => {
  const api = createPairing({ maxSessions: 1 });
  const tv = api.request("create", { publicKey: key() });
  assert.throws(() => api.request("create", { publicKey: key() }), { code: "RATE_LIMITED" });
  for (let i = 0; i < 5; i++) assert.throws(() => api.request("claim", { code: "invalid" }), unavailable);
  assert.throws(() => api.request("claim", { code: "invalid" }), { code: "RATE_LIMITED" });
  assert.equal(api.request("status", { id: tv.id }, tv.secret).claimed, false);
  assert.throws(() => createPairing().request("create", { publicKey: "invalid" }), unavailable);
});
