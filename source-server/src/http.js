import { AppError } from "./errors.js";
import { assertSafeUrl, redirectStatuses } from "./security.js";

export async function readResponseBody(response, limit) {
  if (!response.body) return Buffer.alloc(0);
  const reader = response.body.getReader();
  const chunks = [];
  let length = 0;
  try {
    while (true) {
      const { done, value } = await reader.read();
      if (done) break;
      length += value.byteLength;
      if (length > limit) {
        await reader.cancel();
        throw new AppError("UPSTREAM_TOO_LARGE", "The upstream response is too large", 502, true);
      }
      chunks.push(Buffer.from(value));
    }
  } finally {
    reader.releaseLock();
  }
  return Buffer.concat(chunks, length);
}

export async function safeFetch(value, {
  allowedHosts,
  signal,
  headers = {},
  method = "GET",
  body,
  maxRedirects = 3,
  maxBody = 1_500_000,
  fetchImpl = fetch,
  resolveDns = true,
} = {}) {
  let url = await assertSafeUrl(value, allowedHosts, { resolveDns });
  headers = { ...headers };
  for (let redirects = 0; ; redirects++) {
    signal?.throwIfAborted();
    const response = await fetchImpl(url, {
      method,
      headers,
      body,
      signal,
      redirect: "manual",
    });
    if (!redirectStatuses.has(response.status)) return { response, url };
    const location = response.headers.get("location");
    await response.body?.cancel?.().catch(() => {});
    if (!location || redirects >= maxRedirects) {
      throw new AppError("UPSTREAM_REDIRECT", "The upstream redirect chain is not allowed", 502, true);
    }
    const next = new URL(location, url);
    const validated = await assertSafeUrl(next, allowedHosts, { resolveDns });
    if (validated.origin !== url.origin) {
      for (const name of Object.keys(headers)) if (/^(?:cookie|authorization|x-source-session)$/i.test(name)) delete headers[name];
    }
    if (response.status === 303 || (response.status === 301 || response.status === 302) && method === "POST") {
      method = "GET"; body = undefined;
      for (const name of Object.keys(headers)) if (/^content-(?:type|length)$/i.test(name)) delete headers[name];
    }
    url = validated;
  }
}

export async function fetchText(value, options = {}) {
  const result = await safeFetch(value, options);
  const body = await readResponseBody(result.response, options.maxBody || 1_500_000);
  if (!result.response.ok) {
    if (result.response.status === 403) throw new AppError("UPSTREAM_BLOCKED", "The provider is blocking this server", 502, true);
    throw new AppError("UPSTREAM_HTTP", "The provider returned an unavailable response", 502, true);
  }
  return { text: body.toString("utf8"), response: result.response, url: result.url };
}

export async function fetchJson(value, options = {}) {
  const result = await fetchText(value, options);
  try {
    return { value: JSON.parse(result.text), ...result };
  } catch {
    throw new AppError("UPSTREAM_INVALID", "The provider returned an invalid response", 502, true);
  }
}
