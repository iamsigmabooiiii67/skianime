const endpoint = new URL(process.env.SOURCE_CHECK_BASE || process.env.PAIRING_CHECK_BASE || "https://api.banime.top");
if (endpoint.origin !== "https://api.banime.top" && !(endpoint.protocol === "http:" && endpoint.hostname === "127.0.0.1")) {
  throw new Error("Use the production API or a local staging server for verification");
}
const token = process.env.SOURCE_PROXY_TOKEN?.trim();
if (!token) throw new Error("Set SOURCE_PROXY_TOKEN in the verification environment");
export const base = endpoint.origin;
export const agent = process.env.REQUIRED_USER_AGENT || "ski-animeapp/1.1";

export function apiRequest(path, { headers, ...options } = {}) {
  const url = new URL(path, base);
  if (url.origin !== base) throw new Error("Unexpected verification origin");
  return fetch(url, {
    signal: AbortSignal.timeout(18_000), ...options, redirect: "error",
    headers: { ...headers, "User-Agent": agent, Authorization: `Bearer ${token}` },
  });
}
