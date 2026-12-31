import http from "node:http";
import { isIP } from "node:net";
import { randomUUID } from "node:crypto";
import { Readable } from "node:stream";
import { Transform } from "node:stream";
import { pipeline } from "node:stream/promises";
import { loadConfig, PROVIDERS, publicProvider } from "./config.js";
import { AppError, errorResponse } from "./errors.js";
import { checkBearer, checkDeviceKey } from "./security.js";
import { createProviders, needsRecheck, readRegistry } from "./providers/index.js";
import { createResolver, validateResolveRequest } from "./resolver.js";
import { copyUpstreamHeaders, fetchRelayResource } from "./relay.js";
import { createPairing } from "./pairing.js";

function correlationId(request) {
  const supplied = String(request.headers["x-request-id"] || "");
  return /^[A-Za-z0-9._:-]{1,64}$/.test(supplied) ? supplied : randomUUID();
}

function sendJson(response, status, body, requestId) {
  const payload = Buffer.from(JSON.stringify(body), "utf8");
  response.statusCode = status;
  response.setHeader("Content-Type", "application/json; charset=utf-8");
  response.setHeader("Content-Length", payload.length);
  response.setHeader("Cache-Control", "no-store");
  response.setHeader("X-Content-Type-Options", "nosniff");
  response.setHeader("Content-Security-Policy", "default-src 'none'; frame-ancestors 'none'");
  response.setHeader("Referrer-Policy", "no-referrer");
  response.setHeader("X-Frame-Options", "DENY");
  response.setHeader("X-Request-ID", requestId);
  response.end(payload);
}

function setCors(request, response, origin) {
  if (!origin) return;
  const requested = request.headers.origin;
  if (requested && requested === origin) {
    response.setHeader("Access-Control-Allow-Origin", origin);
    response.setHeader("Access-Control-Allow-Headers", "Authorization, Content-Type, Range, If-Range, X-Pairing-Secret");
    response.setHeader("Access-Control-Allow-Methods", "GET, HEAD, POST, OPTIONS");
    response.setHeader("Access-Control-Expose-Headers", "Content-Length, Content-Range, Content-Type, Accept-Ranges, ETag");
    response.setHeader("Vary", "Origin");
  }
}

async function readRequestBody(request, limit) {
  const chunks = [];
  let length = 0;
  for await (const chunk of request) {
    length += chunk.length;
    if (length > limit) throw new AppError("INVALID_INPUT", "Request body is too large", 400, false);
    chunks.push(chunk);
  }
  return Buffer.concat(chunks).toString("utf8");
}

class ConcurrencyLimit {
  constructor(max) {
    this.max = max;
    this.active = 0;
  }

  tryEnter() {
    if (this.active >= this.max) return false;
    this.active++;
    return true;
  }

  leave() {
    this.active = Math.max(0, this.active - 1);
  }
}

class RateLimiter {
  constructor(limit = 60, windowMs = 60_000) {
    this.limit = limit;
    this.windowMs = windowMs;
    this.entries = new Map();
  }

  allow(key) {
    const now = Date.now();
    if (this.entries.size >= 10_000 && !this.entries.has(key)) {
      for (const [candidate, entry] of this.entries) {
        if (now - entry.startedAt >= this.windowMs) this.entries.delete(candidate);
        if (this.entries.size < 8_000) break;
      }
      if (this.entries.size >= 10_000) return false;
    }
    const entry = this.entries.get(key);
    if (!entry || now - entry.startedAt >= this.windowMs) {
      this.entries.set(key, { startedAt: now, count: 1 });
      return true;
    }
    if (entry.count >= this.limit) return false;
    entry.count++;
    return true;
  }
}

function remoteKey(request, trustProxy) {
  const forwarded = request.headers["x-real-ip"];
  if (trustProxy && typeof forwarded === "string" && isIP(forwarded)) return forwarded;
  return request.socket.remoteAddress || "unknown";
}

export function createApp({
  config = loadConfig(),
  registry = readRegistry(),
  providers = createProviders({ animeOnsen: config.animeOnsen, providerStatus: registry.providers }),
  fetchImpl = fetch,
  logger = console,
  resolverOptions = {},
  relayOptions = {},
} = {}) {
  const { resolveDns = true, timers = { setTimeout, clearTimeout } } = relayOptions;
  const providerHosts = new Set([...providers.values()]
    .filter((provider) => provider.implemented !== false)
    .flatMap((provider) => [...provider.siteHosts]));
  const runtimeConfig = { ...config, providerHosts };
  const resolver = createResolver({
    config: runtimeConfig,
    providers,
    logger: (event) => logger.info?.(JSON.stringify(event)),
    ...resolverOptions,
  });
  const resolveLimit = new ConcurrencyLimit(8);
  const proxyLimit = new ConcurrencyLimit(16);
  const rateLimiter = new RateLimiter();
  const mediaRateLimiter = new RateLimiter(600);
  const pairing = createPairing();

  async function handle(request, response) {
    const requestId = correlationId(request);
    response.setHeader("X-Request-ID", requestId);
    setCors(request, response, config.allowCorsOrigin);
    const parsed = new URL(request.url || "/", "http://127.0.0.1");
    const path = parsed.pathname;
    const apiPath = path === "/api/health" || path.startsWith("/api/v1/") || path === "/api/proxy";
    const protectedPath = path.startsWith("/api/v1/") || path === "/api/proxy";

    if (request.method === "OPTIONS") {
      response.statusCode = 204;
      response.end();
      return;
    }
    if (path === "/api/health" && request.method === "GET") {
      sendJson(response, 200, { ok: true, configured: config.configured }, requestId);
      return;
    }
    const deviceAccess = protectedPath && checkDeviceKey(request, config);
    if (protectedPath && !deviceAccess && !checkBearer(request, config.token)) {
      sendJson(response, 401, { error: { code: "UNAUTHORIZED", message: "Authentication required", retryable: false } }, requestId);
      return;
    }
    if (apiPath && request.headers["user-agent"] !== config.requiredUserAgent) {
      sendJson(response, 403, { error: { code: "CLIENT_NOT_ALLOWED", message: "Unsupported client", retryable: false } }, requestId);
      return;
    }
    if (protectedPath && [...parsed.searchParams.keys()].some((key) => path !== "/api/proxy" || !["url", "referer"].includes(key))) {
      sendJson(response, 400, { error: { code: "INVALID_INPUT", message: "Unexpected query parameter", retryable: false } }, requestId);
      return;
    }
    if (path.startsWith("/api/v1/pair/") && request.method === "POST") {
      try {
        let body;
        try { body = JSON.parse(await readRequestBody(request, 64_000)); }
        catch { throw new AppError("INVALID_INPUT", "Invalid pairing request", 400, false); }
        const token = request.headers["x-pairing-secret"] || "";
        const result = pairing.request(path.slice("/api/v1/pair/".length), body, token, remoteKey(request, config.trustProxy));
        sendJson(response, 200, result, requestId);
      } catch (error) {
        const safe = errorResponse(error);
        logger.info?.(JSON.stringify({ event: "pairing_rejected", requestId, outcome: safe.body.error.code }));
        sendJson(response, safe.status, safe.body, requestId);
      }
      return;
    }
    if (protectedPath && !(path === "/api/proxy" ? mediaRateLimiter : rateLimiter).allow(remoteKey(request, config.trustProxy))) {
      sendJson(response, 429, { error: { code: "RATE_LIMITED", message: "Too many requests", retryable: true } }, requestId);
      return;
    }

    if (path === "/api/v1/access" && request.method === "GET") {
      sendJson(response, 200, { deviceAccess }, requestId);
      return;
    }
    if (path === "/api/v1/providers" && request.method === "GET") {
      const registered = new Map([...providers.values()].filter((provider) => provider.implemented !== false && provider.enabled !== false).map((provider) => [provider.id, provider]));
      sendJson(response, 200, {
        catalogNeedsRefresh: needsRecheck(registry.checkedAt),
        providers: PROVIDERS.filter(provider => provider.implemented && registered.has(provider.id))
          .map(provider => publicProvider({ ...provider, audio: registered.get(provider.id).verifiedAudio || provider.audio }))
      }, requestId);
      return;
    }

    if (path === "/api/v1/resolve" && request.method === "POST") {
      if (!resolveLimit.tryEnter()) {
        sendJson(response, 429, { error: { code: "RATE_LIMITED", message: "Too many concurrent resolve requests", retryable: true } }, requestId);
        return;
      }
      const abort = new AbortController();
      const onClose = () => { if (!response.writableEnded) abort.abort(); };
      response.on("close", onClose);
      try {
        let body;
        try {
          body = JSON.parse(await readRequestBody(request, config.requestBodyLimit));
        } catch (error) {
          if (error instanceof AppError) throw error;
          throw new AppError("INVALID_INPUT", "Invalid JSON request body", 400, false);
        }
        const input = validateResolveRequest(body, providers);
        const result = await resolver.resolve(input, requestId, abort.signal);
        sendJson(response, 200, result, requestId);
      } catch (error) {
        const safe = errorResponse(error);
        if (!response.destroyed) sendJson(response, safe.status, safe.body, requestId);
      } finally {
        response.off("close", onClose);
        resolveLimit.leave();
      }
      return;
    }

    if (path === "/api/proxy" && (request.method === "GET" || request.method === "HEAD")) {
      if (!proxyLimit.tryEnter()) {
        sendJson(response, 429, { error: { code: "RATE_LIMITED", message: "Too many concurrent media requests", retryable: true } }, requestId);
        return;
      }
      const upstream = parsed.searchParams.get("url");
      const referer = parsed.searchParams.get("referer");
      if (!upstream || !referer || upstream.length > 4096 || referer.length > 2048) {
        proxyLimit.leave();
        sendJson(response, 400, { error: { code: "INVALID_INPUT", message: "A stream URL and provider page are required", retryable: false } }, requestId);
        return;
      }
      const abort = new AbortController();
      const startedAt = Date.now();
      let outcome = "OK";
      const headerTimer = timers.setTimeout(() => {
        abort.abort(new AppError("TIMEOUT", "The media provider timed out", 504, true));
      }, 20_000);
      const abortOnClose = () => {
        if (!response.writableEnded) abort.abort();
      };
      response.on("close", abortOnClose);
      try {
        const resource = await fetchRelayResource({
          url: upstream,
          referer,
          method: request.method,
          range: request.headers.range,
          ifRange: request.headers["if-range"],
          config: runtimeConfig,
          providers,
          signal: abort.signal,
          fetchImpl,
          resolveDns,
        });
        timers.clearTimeout(headerTimer);
        const declaredSize = Number(resource.response.headers.get("content-length"));
        if (!resource.isPlaylist && Number.isFinite(declaredSize) && declaredSize > runtimeConfig.maxMediaBytes) {
          await resource.response.body?.cancel?.().catch(() => {});
          throw new AppError("UPSTREAM_TOO_LARGE", "The media response is too large", 502, true);
        }
        response.statusCode = resource.response.status;
        response.setHeader("X-Content-Type-Options", "nosniff");
        response.setHeader("X-Request-ID", requestId);
        if (resource.isPlaylist) {
          response.setHeader("Content-Type", "application/vnd.apple.mpegurl; charset=utf-8");
          if (resource.body) response.setHeader("Content-Length", resource.body.length);
          response.setHeader("Cache-Control", "no-store");
          if (request.method === "HEAD") response.end();
          else response.end(resource.body);
        } else {
          copyUpstreamHeaders(resource.response, response);
          if (request.method === "HEAD") response.end();
          else if (resource.response.body) {
            let streamedBytes = 0;
            let limit;
            const onIdle = () => {
              const error = new AppError("TIMEOUT", "The media stream stalled", 504, true);
              abort.abort(error);
              limit.destroy(error);
            };
            let idleTimer = timers.setTimeout(onIdle, 30_000);
            limit = new Transform({
              transform(chunk, encoding, callback) {
                streamedBytes += chunk.length;
                if (streamedBytes > runtimeConfig.maxMediaBytes) {
                  callback(new Error("media body limit exceeded"));
                  return;
                }
                timers.clearTimeout(idleTimer);
                idleTimer = timers.setTimeout(onIdle, 30_000);
                callback(null, chunk);
              },
            });
            limit.on("close", () => timers.clearTimeout(idleTimer));
            await pipeline(Readable.fromWeb(resource.response.body), limit, response);
          }
          else response.end();
        }
      } catch (error) {
        const failure = abort.signal.aborted ? abort.signal.reason : error;
        abort.abort(failure);
        outcome = failure?.code || "UPSTREAM_ERROR";
        if (!response.headersSent && !response.destroyed) {
          const safe = errorResponse(failure);
          sendJson(response, safe.status, safe.body, requestId);
        } else {
          response.destroy();
        }
      } finally {
        timers.clearTimeout(headerTimer);
        response.off("close", abortOnClose);
        const providerId = (() => {
          try {
            const host = new URL(referer).hostname.toLowerCase();
            return [...providers.values()].find((item) => item.siteHosts.has(host))?.id || "unknown";
          } catch {
            return "unknown";
          }
        })();
        logger.info?.(JSON.stringify({ providerId, elapsedMs: Date.now() - startedAt, outcome, requestId }));
        proxyLimit.leave();
      }
      return;
    }

    sendJson(response, 404, { error: { code: "NOT_FOUND", message: "Not found", retryable: false } }, requestId);
  }

  return { handle, resolver, providers, config: runtimeConfig };
}

export function createServer(options = {}) {
  const app = createApp(options);
  const server = http.createServer((request, response) => {
    app.handle(request, response).catch((error) => {
      if (!response.headersSent) sendJson(response, 500, errorResponse(error).body, correlationId(request));
      else response.destroy();
    });
  });
  server.requestTimeout = 20_000;
  server.headersTimeout = 10_000;
  server.keepAliveTimeout = 5_000;
  return server;
}

if (import.meta.url === `file://${process.argv[1]}`) {
  const config = loadConfig();
  const server = createServer({ config });
  server.listen(config.port, config.host, () => {
    console.log(`Skianime source relay listening on ${config.host}:${config.port}`);
  });
}
