import { AppError } from "./errors.js";
import { assertSafeUrl, providerPageUrl } from "./security.js";

const AUDIO = new Set(["sub", "dub"]);
const QUALITIES = new Set(["360p", "480p", "720p", "1080p", "1440p", "2160p", "default"]);

function integer(value, minimum, maximum) {
  return Number.isInteger(value) && value >= minimum && value <= maximum;
}

export function validateResolveRequest(body, providers) {
  if (!body || typeof body !== "object" || Array.isArray(body)) throw new AppError("INVALID_INPUT", "Invalid resolve request", 400, false);
  const anime = body.anime;
  if (!anime || typeof anime !== "object" || Array.isArray(anime)) throw new AppError("INVALID_INPUT", "Invalid anime metadata", 400, false);
  if (!Array.isArray(anime.titles) || anime.titles.length < 1 || anime.titles.length > 10 || anime.titles.some((title) => typeof title !== "string" || title.trim().length < 1 || title.length > 200)) {
    throw new AppError("INVALID_INPUT", "Anime titles are required", 400, false);
  }
  for (const key of ["anilistId", "malId", "year"]) {
    if (anime[key] !== undefined && anime[key] !== null && !integer(anime[key], 1, key === "year" ? 3000 : 100_000_000)) {
      throw new AppError("INVALID_INPUT", "Invalid anime metadata", 400, false);
    }
  }
  if (anime.format !== undefined && anime.format !== null && (typeof anime.format !== "string" || anime.format.length > 32)) {
    throw new AppError("INVALID_INPUT", "Invalid anime format", 400, false);
  }
  if (!integer(body.episode, 1, 10_000)) throw new AppError("INVALID_INPUT", "Invalid episode number", 400, false);
  if (!AUDIO.has(body.audio)) throw new AppError("INVALID_INPUT", "Audio must be sub or dub", 400, false);
  if (body.quality !== undefined && body.quality !== null && (typeof body.quality !== "string" || !QUALITIES.has(body.quality))) {
    throw new AppError("INVALID_INPUT", "Invalid quality", 400, false);
  }
  if (body.providerId !== undefined && body.providerId !== null && (typeof body.providerId !== "string" || !providers.has(body.providerId) || providers.get(body.providerId)?.implemented === false)) {
    throw new AppError("UNSUPPORTED_PROVIDER", "The requested provider is not supported", 404, false);
  }
  if (body.excludeProviderIds !== undefined && (!Array.isArray(body.excludeProviderIds) || body.excludeProviderIds.length > 20 || body.excludeProviderIds.some((id) => typeof id !== "string"))) {
    throw new AppError("INVALID_INPUT", "Invalid provider exclusions", 400, false);
  }
  const exclusions = new Set(body.excludeProviderIds || []);
  for (const id of exclusions) {
    if (!providers.has(id) || providers.get(id)?.implemented === false) throw new AppError("UNSUPPORTED_PROVIDER", "The requested provider is not supported", 404, false);
  }
  if (body.providerId && exclusions.has(body.providerId)) throw new AppError("INVALID_INPUT", "The pinned provider is excluded", 400, false);
  return {
    anime: {
      titles: anime.titles.map((title) => title.trim()),
      anilistId: anime.anilistId ?? null,
      malId: anime.malId ?? null,
      year: anime.year ?? null,
      format: anime.format ?? null,
    },
    episode: body.episode,
    audio: body.audio,
    quality: body.quality ?? null,
    providerId: body.providerId ?? null,
    excludeProviderIds: [...exclusions],
  };
}

function withDeadline(task, timeoutMs, parentSignal) {
  const controller = new AbortController();
  const onAbort = () => controller.abort(parentSignal.reason);
  if (parentSignal.aborted) controller.abort(parentSignal.reason);
  else parentSignal.addEventListener("abort", onAbort, { once: true });
  let rejectAbort;
  const abortPromise = new Promise((_, reject) => { rejectAbort = reject; });
  const onControllerAbort = () => rejectAbort(new AppError("TIMEOUT", "The provider deadline was exceeded", 502, true));
  controller.signal.addEventListener("abort", onControllerAbort, { once: true });
  if (controller.signal.aborted) onControllerAbort();
  const timer = setTimeout(() => controller.abort(new Error("provider deadline")), timeoutMs);
  const work = Promise.resolve().then(() => task(controller.signal));
  return Promise.race([work, abortPromise]).finally(() => {
    clearTimeout(timer);
    parentSignal.removeEventListener("abort", onAbort);
    controller.signal.removeEventListener("abort", onControllerAbort);
  });
}

function outcome(error) {
  return error instanceof AppError ? error.code : "PROVIDER_FAILURE";
}

export function createResolver({ config, providers, logger = () => {}, resolveDns = true } = {}) {
  const validateMediaUrl = async (value, hosts, options = {}) => {
    const url = await assertSafeUrl(value, hosts, { resolveDns });
    if (options.signal?.aborted) throw new AppError("TIMEOUT", "The provider deadline was exceeded", 502, true);
    return url;
  };

  async function runProvider(provider, input, parentSignal, requestId) {
    const started = Date.now();
    try {
      const result = await withDeadline((signal) => provider.resolve(input, {
        signal,
        mediaHosts: config.mediaHosts,
        maxRedirects: config.maxRedirects,
        validateMediaUrl,
      }), config.providerDeadlineMs, parentSignal);
      if (!result?.stream || !result.provider || result.stream.audio !== input.audio || !["hls", "progressive"].includes(result.stream.kind)) {
        throw new AppError("NO_STREAM", "No compatible stream was found", 502, true);
      }
      const streamUrl = await validateMediaUrl(result.stream.url, config.mediaHosts);
      await providerPageUrl(result.stream.pageUrl, config.providerHosts);
      result.stream.url = streamUrl.toString();
      logger({ providerId: provider.id, elapsedMs: Date.now() - started, outcome: "OK", requestId });
      return result;
    } catch (error) {
      logger({ providerId: provider.id, elapsedMs: Date.now() - started, outcome: outcome(error), requestId });
      throw error;
    }
  }

  async function resolve(input, requestId = "-", parentSignal) {
    const outer = new AbortController();
    const onAbort = () => outer.abort(parentSignal.reason);
    if (parentSignal?.aborted) onAbort();
    else parentSignal?.addEventListener("abort", onAbort, { once: true });
    const timer = setTimeout(() => outer.abort(new Error("overall resolve deadline")), config.resolveDeadlineMs);
    const candidates = input.providerId
      ? [providers.get(input.providerId)]
      : [...providers.values()].filter((provider) => provider.implemented !== false && provider.enabled !== false && (!provider.verifiedAudio || provider.verifiedAudio.includes(input.audio)) && !input.excludeProviderIds.includes(provider.id));
    if (!candidates.length) {
      clearTimeout(timer);
      parentSignal?.removeEventListener("abort", onAbort);
      throw new AppError("NO_STREAM", "No compatible stream was found", 502, true);
    }
    let lastError;
    try {
      // Launch no more than two provider requests at a time. A successful
      // direct stream aborts all remaining requests immediately.
      for (let offset = 0; offset < candidates.length; offset += 2) {
        if (outer.signal.aborted) throw new AppError("TIMEOUT", "The resolve deadline was exceeded", 502, true);
        const batch = candidates.slice(offset, offset + 2);
        const pending = new Set(batch.map((provider) => ({ provider, promise: runProvider(provider, input, outer.signal, requestId) })));
        while (pending.size) {
          const raced = [...pending].map((item) => item.promise.then(
            (value) => ({ item, value }),
            (error) => ({ item, error }),
          ));
          const result = await Promise.race(raced);
          pending.delete(result.item);
          if (result.value) {
            outer.abort(new Error("winner selected"));
            return result.value;
          }
          lastError = result.error;
        }
      }
    } finally {
      clearTimeout(timer);
      parentSignal?.removeEventListener("abort", onAbort);
      outer.abort(new Error("resolve complete"));
    }
    if (lastError instanceof AppError && input.providerId) throw lastError;
    if (lastError instanceof AppError && lastError.code === "TIMEOUT") throw lastError;
    throw new AppError("NO_STREAM", "No compatible stream was found", 502, true);
  }

  return { resolve, validateMediaUrl };
}
