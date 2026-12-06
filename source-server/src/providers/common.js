import { AppError } from "../errors.js";

export const USER_AGENT = "Mozilla/5.0 (Windows NT 10.0; Win64; x64) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/137.0.0.0 Safari/537.36";

export function normalizeTitle(value) {
  return String(value || "")
    .normalize("NFKD")
    .replace(/[\u0300-\u036f]/g, "")
    .toLowerCase()
    .replace(/&/g, " and ")
    .replace(/[^a-z0-9]+/g, " ")
    .trim()
    .replace(/\s+/g, " ");
}

export function titleScore(requestTitles, candidateTitles) {
  const wanted = [...new Set(requestTitles.map(normalizeTitle).filter(Boolean))];
  const candidates = [...new Set(candidateTitles.map(normalizeTitle).filter(Boolean))];
  let best = 0;
  for (const left of wanted) {
    for (const right of candidates) {
      if (left === right) best = Math.max(best, 1);
      else if (left.includes(right) || right.includes(left)) best = Math.max(best, 0.88);
      else {
        const a = new Set(left.split(" "));
        const b = new Set(right.split(" "));
        const overlap = [...a].filter((token) => token.length > 1 && b.has(token)).length;
        const union = new Set([...a, ...b]).size;
        best = Math.max(best, union ? overlap / union : 0);
      }
    }
  }
  return best;
}

export function requestTitles(request) {
  return [...new Set((request.anime.titles || []).map((title) => String(title).trim()).filter(Boolean))];
}

export function qualityNumber(value) {
  const match = String(value || "").match(/(\d{3,4})/);
  return match ? Number(match[1]) : 0;
}

export function qualityListFromHls(text) {
  const values = [];
  for (const line of String(text).split(/\r?\n/)) {
    if (!line.startsWith("#EXT-X-STREAM-INF:")) continue;
    const height = line.match(/(?:^|,)RESOLUTION=\d+x(\d+)/i)?.[1];
    const label = line.match(/(?:^|,)NAME="([^"]+)"/i)?.[1];
    const value = height ? `${height}p` : label;
    if (value && !values.includes(value)) values.push(value);
  }
  return values.sort((a, b) => qualityNumber(b) - qualityNumber(a));
}

export function selectHlsVariant(text, playlistUrl, requestedQuality) {
  const candidates = [];
  const lines = String(text).split(/\r?\n/);
  for (let index = 0; index < lines.length; index++) {
    const line = lines[index].trim();
    if (!line.startsWith("#EXT-X-STREAM-INF:")) continue;
    const info = line.slice(line.indexOf(":") + 1);
    const resolution = info.match(/(?:^|,)RESOLUTION=\d+x(\d+)/i)?.[1];
    const name = info.match(/(?:^|,)NAME="([^"]+)"/i)?.[1];
    const height = Number(resolution || String(name || "").match(/(\d{3,4})/)?.[1]) || 0;
    let candidateUrl;
    for (let next = index + 1; next < lines.length; next++) {
      const value = lines[next].trim();
      if (value && !value.startsWith("#")) {
        candidateUrl = new URL(value, playlistUrl).toString();
        break;
      }
    }
    if (candidateUrl) candidates.push({ height, url: candidateUrl });
  }
  if (!candidates.length) return null;
  const wanted = qualityNumber(requestedQuality);
  const chosen = (wanted && candidates.find((item) => item.height === wanted)) ||
    (wanted && candidates.filter((item) => item.height > 0 && item.height <= wanted).sort((a, b) => b.height - a.height)[0]) ||
    candidates.sort((a, b) => a.height - b.height)[0];
  return chosen ? { ...chosen, qualities: qualityListFromHls(text) } : null;
}

export function expiresAtFromUrl(value, fallbackMs = 5 * 60_000) {
  try {
    const url = new URL(value);
    for (const key of ["expires", "exp", "Expires"]) {
      const number = Number(url.searchParams.get(key));
      if (Number.isFinite(number) && number > 0) {
        const milliseconds = number < 10_000_000_000 ? number * 1000 : number;
        return new Date(milliseconds).toISOString();
      }
    }
  } catch {
    // The caller validates the actual URL separately.
  }
  return new Date(Date.now() + fallbackMs).toISOString();
}

export function requireCompatibleAudio(stream, requested) {
  if (!stream || stream.audio !== requested) {
    throw new AppError("NO_STREAM", "No compatible stream was found", 502, true);
  }
  return stream;
}

export function makeProviderError(message = "The provider did not return a playable stream") {
  return new AppError("NO_STREAM", message, 502, true);
}
