import dns from "node:dns/promises";
import net from "node:net";
import { createHash, timingSafeEqual } from "node:crypto";
import { AppError } from "./errors.js";

const redirectStatuses = new Set([301, 302, 303, 307, 308]);
const dnsCache = new Map();

function isPrivateIpv4(address) {
  const parts = address.split(".").map(Number);
  if (parts.length !== 4 || parts.some((part) => !Number.isInteger(part))) return true;
  const [a, b, c, d] = parts;
  return a === 0 || a === 10 || a === 127 || (a === 100 && b >= 64 && b <= 127) ||
    (a === 169 && b === 254) || a === 172 && b >= 16 && b <= 31 ||
    a === 192 && (b === 168 || b === 0 || b === 88 && c === 99 || b === 0 && c === 2) ||
    a === 198 && (b === 18 || b === 19 || b === 51 && c === 100) ||
    a === 203 && b === 0 && c === 113 || a >= 224 || a === 255 && b === 255 && c === 255 && d === 255;
}

function isPrivateIpv6(address) {
  const value = address.toLowerCase().split("%", 1)[0];
  const ipv4Mapped = value.match(/^::ffff:(\d+\.\d+\.\d+\.\d+)$/);
  if (ipv4Mapped) return isPrivateIpv4(ipv4Mapped[1]);
  const partsOf = value.split(":");
  if (value.includes(".") && partsOf.length >= 2) {
    const ipv4 = value.match(/(\d+\.\d+\.\d+\.\d+)$/)?.[1];
    if (ipv4) {
      const converted = isPrivateIpv4(ipv4);
      if (value.startsWith("::ffff:")) return converted;
      return true;
    }
  }
  if (/^::(?:[0-9a-f]{1,4}:){0,5}[0-9a-f]{1,4}$/i.test(value)) {
    const parts = value.split(":");
    if (parts.filter(Boolean).length <= 6) return true;
  }
  if (value.startsWith("64:ff9b:") || value.startsWith("64:ff9b1:")) return true;
  return value === "::" || value === "::1" || value.startsWith("fc") || value.startsWith("fd") ||
    value.startsWith("fe8") || value.startsWith("fe9") || value.startsWith("fea") || value.startsWith("feb") ||
    value.startsWith("2001:db8:") || value.startsWith("ff");
}

export function isUnsafeAddress(address) {
  const kind = net.isIP(address);
  return kind === 4 ? isPrivateIpv4(address) : kind === 6 ? isPrivateIpv6(address) : true;
}

export function parseHttpsUrl(value) {
  let url;
  try {
    url = new URL(String(value));
  } catch {
    throw new AppError("UNSAFE_URL", "The upstream URL is not allowed", 400, false);
  }
  if (url.protocol !== "https:" || url.username || url.password || url.port && url.port !== "443") {
    throw new AppError("UNSAFE_URL", "The upstream URL is not allowed", 400, false);
  }
  const literalHost = url.hostname.startsWith("[") && url.hostname.endsWith("]")
    ? url.hostname.slice(1, -1)
    : url.hostname;
  if (net.isIP(literalHost)) {
    throw new AppError("UNSAFE_URL", "The upstream URL is not allowed", 400, false);
  }
  return url;
}

export async function assertSafeUrl(value, allowedHosts, { resolveDns = true } = {}) {
  const url = parseHttpsUrl(value);
  const host = url.hostname.toLowerCase();
  if (!allowedHosts.has(host)) {
    throw new AppError("UNSAFE_URL", "The upstream URL is not allowed", 400, false);
  }
  if (resolveDns) {
    let addresses;
    try {
      const cached = dnsCache.get(host);
      if (cached && cached.expiresAt > Date.now()) {
        addresses = cached.addresses;
      } else {
        addresses = (await dns.lookup(host, { all: true, verbatim: true })).map((item) => item.address);
        while (dnsCache.size >= 512) dnsCache.delete(dnsCache.keys().next().value);
        dnsCache.set(host, { addresses, expiresAt: Date.now() + 15_000 });
      }
    } catch {
      throw new AppError("UPSTREAM_UNAVAILABLE", "The upstream host could not be resolved", 502, true);
    }
    if (!addresses.length || addresses.some(isUnsafeAddress)) {
      throw new AppError("UNSAFE_URL", "The upstream URL is not allowed", 400, false);
    }
  }
  return url;
}

export function checkBearer(request, expectedToken) {
  const value = request.headers.authorization;
  if (!expectedToken || typeof value !== "string" || !/^Bearer [^\s]+$/.test(value)) return false;
  const supplied = Buffer.from(value.slice(7));
  const expected = Buffer.from(expectedToken);
  return supplied.length === expected.length && timingSafeEqual(supplied, expected);
}

// Optional, individually revocable high-entropy keys for unmanaged phones and TVs.
// A deployment can store only the fingerprints rather than distributing its service token.
export function checkDeviceKey(request, config) {
  if (!config.token || !config.deviceKeyHashes?.size) return false;
  const value = request.headers.authorization;
  if (typeof value !== "string" || !/^Bearer skd_[A-Za-z0-9_-]{32}$/.test(value)) return false;
  return config.deviceKeyHashes.has(createHash("sha256").update(value.slice(7)).digest("hex"));
}

export function providerPageUrl(value, providerHosts) {
  return assertSafeUrl(value, providerHosts, { resolveDns: false });
}

export function clearDnsCacheForTests() {
  dnsCache.clear();
}

export { redirectStatuses };
