import assert from "node:assert/strict";
import { createCipheriv, createDecipheriv, createHash, diffieHellman, generateKeyPairSync, hkdfSync, randomBytes } from "node:crypto";

const base = process.env.PAIRING_CHECK_BASE || "https://api.banime.top";
const receiver = generateKeyPairSync("ec", { namedCurve: "prime256v1" });
const sender = generateKeyPairSync("ec", { namedCurve: "prime256v1" });
const encodeKey = (key) => key.export({ type: "spki", format: "der" }).toString("base64");
const receiverKey = encodeKey(receiver.publicKey);
const senderKey = encodeKey(sender.publicKey);
async function request(action, body, secret = "", expected = 200) {
  const response = await fetch(`${base}/api/v1/pair/${action}`, { method: "POST", redirect: "error", signal: AbortSignal.timeout(10_000),
    headers: { "Content-Type": "application/json", "User-Agent": "ski-animeapp/1.1", ...(secret ? { Authorization: `Bearer ${secret}` } : {}) },
    body: JSON.stringify(body) });
  assert.equal(response.status, expected, `${action} returned an unexpected status`);
  return response.json();
}

const tv = await request("create", { publicKey: receiverKey, device: "Automated receiver check" });
const phone = await request("claim", { code: tv.code, publicKey: senderKey, device: "Automated sender check" });
const challenge = (createHash("sha256").update(`${tv.id}|${receiverKey}|${senderKey}`).digest().readUInt32BE(0) % 1_000_000)
  .toString().padStart(6, "0");
assert.equal(phone.challenge, challenge);
const shared = diffieHellman({ privateKey: sender.privateKey, publicKey: receiver.publicKey });
const key = Buffer.from(hkdfSync("sha256", shared, Buffer.from(tv.id), Buffer.from("skianime-pair-v1"), 32));
const nonce = randomBytes(12);
const cipher = createCipheriv("aes-256-gcm", key, nonce);
cipher.setAAD(Buffer.from(`${tv.id}|${challenge}`));
const plaintext = Buffer.from(JSON.stringify({ version: 1, sessions: { MAL: { accessToken: "synthetic-check-only", refreshToken: "synthetic-refresh-only", expiresAt: 1 } } }));
const ciphertext = Buffer.concat([cipher.update(plaintext), cipher.final(), cipher.getAuthTag()]);
const envelope = { id: tv.id, nonce: nonce.toString("base64"), ciphertext: ciphertext.toString("base64") };
await request("send", envelope, phone.secret, 404);
await request("approve", { id: tv.id, approved: true }, phone.secret, 404);
await request("approve", { id: tv.id, approved: true }, tv.secret);
await request("send", envelope, phone.secret);
await request("receive", { id: tv.id }, phone.secret, 404);
const received = await request("receive", { id: tv.id }, tv.secret);
assert.equal(received.publicKey, senderKey);
assert.equal(received.challenge, challenge);
const receiverShared = diffieHellman({ privateKey: receiver.privateKey, publicKey: sender.publicKey });
const receiverAesKey = Buffer.from(hkdfSync("sha256", receiverShared, Buffer.from(tv.id), Buffer.from("skianime-pair-v1"), 32));
const decipher = createDecipheriv("aes-256-gcm", receiverAesKey, Buffer.from(received.nonce, "base64"));
const encoded = Buffer.from(received.ciphertext, "base64");
decipher.setAuthTag(encoded.subarray(-16));
decipher.setAAD(Buffer.from(`${tv.id}|${challenge}`));
assert.deepEqual(Buffer.concat([decipher.update(encoded.subarray(0, -16)), decipher.final()]), plaintext);
await request("receive", { id: tv.id }, tv.secret, 404);
console.log("Pairing verified: approval, role isolation, encrypted delivery, decryption and replay rejection.");
