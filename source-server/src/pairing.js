import { createHash, createPublicKey, randomBytes, randomInt, timingSafeEqual } from "node:crypto";
import { AppError } from "./errors.js";

const invalid = () => new AppError("PAIRING_UNAVAILABLE", "Pairing expired or is unavailable. Create a new code.", 404, false);
const digest = (value) => createHash("sha256").update(value).digest();
const secret = () => randomBytes(32).toString("base64url");
const label = (value) => String(value || "Device").replace(/[\x00-\x1f\x7f]/g, "").slice(0, 80);

function publicKey(value) {
  if (typeof value !== "string" || value.length > 256 || !/^[A-Za-z0-9+/]+={0,2}$/.test(value)) throw invalid();
  try {
    const key = createPublicKey({ key: Buffer.from(value, "base64"), type: "spki", format: "der" });
    if (key.asymmetricKeyType !== "ec" || key.asymmetricKeyDetails.namedCurve !== "prime256v1") throw invalid();
    return key.export({ type: "spki", format: "der" }).toString("base64");
  } catch { throw invalid(); }
}

export function pairingChallenge(id, receiverKey, senderKey) {
  return (digest(`${id}|${receiverKey}|${senderKey}`).readUInt32BE(0) % 1_000_000).toString().padStart(6, "0");
}

export function createPairing({ now = Date.now, ttlMs = 180_000, maxSessions = 256 } = {}) {
  const sessions = new Map();
  const limits = new Map();

  function allow(ip, action) {
    const minute = Math.floor(now() / 60_000);
    for (const [key, entry] of limits) if (entry.minute !== minute) limits.delete(key);
    const key = `${ip}|${action === "create" || action === "claim" ? action : "session"}`;
    const maximum = action === "create" ? 6 : action === "claim" ? 5 : 240;
    const entry = limits.get(key) || { minute, count: 0 };
    if (limits.size >= 5_000 || entry.count >= maximum) {
      throw new AppError("RATE_LIMITED", "Too many pairing attempts. Wait a minute and try again.", 429, true);
    }
    entry.count++;
    limits.set(key, entry);
  }

  function request(action, body, bearer = "", ip = "unknown") {
    if (!["create", "claim", "status", "cancel", "approve", "send", "receive"].includes(action)) throw invalid();
    allow(ip, action);
    for (const [id, session] of sessions) if (session.expiresAt <= now()) sessions.delete(id);
    if (!body || typeof body !== "object" || Array.isArray(body)) throw invalid();

    if (action === "create") {
      if (sessions.size >= maxSessions) throw new AppError("RATE_LIMITED", "Pairing is busy. Try again shortly.", 429, true);
      const receiverKey = publicKey(body.publicKey);
      const id = randomBytes(16).toString("base64url");
      const token = secret();
      let code;
      do { code = randomInt(100_000_000).toString().padStart(8, "0"); }
      while ([...sessions.values()].some((item) => item.code === code));
      const expiresAt = now() + ttlMs;
      sessions.set(id, { id, code, receiverKey, receiver: label(body.device), receiverHash: digest(token), expiresAt });
      return { id, code, secret: token, expiresAt };
    }

    if (action === "claim") {
      if (typeof body.code !== "string" || !/^\d{8}$/.test(body.code)) throw invalid();
      const session = [...sessions.values()].find((item) => item.code === body.code && !item.senderHash);
      if (!session) throw invalid();
      session.senderKey = publicKey(body.publicKey);
      session.sender = label(body.device);
      session.challenge = pairingChallenge(session.id, session.receiverKey, session.senderKey);
      const token = secret();
      session.senderHash = digest(token);
      return { id: session.id, secret: token, publicKey: session.receiverKey, device: session.receiver,
        challenge: session.challenge, expiresAt: session.expiresAt };
    }

    const session = sessions.get(body.id);
    if (!session || typeof bearer !== "string" || bearer.length !== 43) throw invalid();
    const hash = digest(bearer);
    const receiver = timingSafeEqual(hash, session.receiverHash);
    const sender = session.senderHash && timingSafeEqual(hash, session.senderHash);
    if (!receiver && !sender) throw invalid();
    if (action === "status") return { claimed: Boolean(session.senderHash), approved: session.approved === true,
      publicKey: receiver ? session.senderKey || "" : session.receiverKey,
      device: receiver ? session.sender || "" : session.receiver,
      challenge: session.challenge || "", ready: Boolean(session.envelope), expiresAt: session.expiresAt };
    if (action === "cancel") { sessions.delete(session.id); return { cancelled: true }; }
    if (action === "approve" && receiver && session.senderHash && typeof body.approved === "boolean") {
      if (!body.approved) { sessions.delete(session.id); return { approved: false }; }
      session.approved = true;
      return { approved: true };
    }
    if (action === "send" && sender && session.approved && !session.envelope) {
      const { nonce, ciphertext } = body;
      if (typeof nonce !== "string" || !/^[A-Za-z0-9+/]{16}$/.test(nonce) ||
          typeof ciphertext !== "string" || ciphertext.length < 24 || ciphertext.length > 64_000 ||
          !/^[A-Za-z0-9+/]+={0,2}$/.test(ciphertext)) throw invalid();
      session.envelope = { nonce, ciphertext };
      return { sent: true };
    }
    if (action === "receive" && receiver && session.approved && session.envelope) {
      sessions.delete(session.id);
      return { ...session.envelope, publicKey: session.senderKey, challenge: session.challenge };
    }
    throw invalid();
  }

  return { request };
}
