import { AppError } from "./errors.js";

export const AUDIO_MARKER = "__skiaudio";
const failure = () => new AppError("NO_STREAM", "The playlist has no verified track for the requested audio", 502, true);

function kindOf(language) {
  if (/\b(?:ja(?:-jp)?|jpn|japanese|original)\b/i.test(language)) return "sub";
  if (/\b(?:en(?:-us)?|eng|english)\b/i.test(language)) return "dub";
  return null;
}

export function selectHlsAudio(text, requested, { requireEvidence = false } = {}) {
  const lines = String(text).split(/\r?\n/);
  const used = new Set(lines.filter((line) => /^#EXT-X-STREAM-INF:/i.test(line)).flatMap((line) => [...line.matchAll(/\bAUDIO="([^"]+)"/gi)].map((m) => m[1])));
  const parsed = new Map();
  for (let index = 0; index < lines.length; index++) {
    const line = lines[index];
    if (!/^#EXT-X-MEDIA:/i.test(line) || !/\bTYPE=AUDIO\b/i.test(line)) continue;
    const attrs = Object.fromEntries([...line.matchAll(/([A-Z-]+)=(?:"([^"]*)"|([^,]*))/gi)].map((m) => [m[1].toUpperCase(), m[2] ?? m[3]]));
    const group = attrs["GROUP-ID"];
    if (!group || used.size && !used.has(group)) continue;
    const list = parsed.get(group) || [];
    list.push({ index, kind: kindOf(`${attrs.LANGUAGE || ""} ${attrs.NAME || ""}`) });
    parsed.set(group, list);
  }
  if (!parsed.size) {
    if (requireEvidence) throw failure();
    return { text, selected: false };
  }
  const remove = new Set();
  for (const group of used) {
    const tracks = parsed.get(group);
    const matches = tracks?.filter((track) => track.kind === requested);
    if (!matches?.length) throw failure();
    const selected = matches[0];
    for (const track of tracks) if (track !== selected) remove.add(track.index);
    let line = lines[selected.index].replace(/,?(?:DEFAULT|AUTOSELECT)=(?:YES|NO)/gi, "");
    line += ",DEFAULT=YES,AUTOSELECT=YES";
    lines[selected.index] = line;
  }
  return { text: lines.filter((_, index) => !remove.has(index)).join("\n"), selected: used.size > 0 };
}

export function markAudioPage(pageUrl, audio) {
  const url = new URL(pageUrl);
  url.searchParams.set(AUDIO_MARKER, audio);
  return url.toString();
}

export function upstreamPage(pageUrl) {
  const url = new URL(pageUrl);
  const audio = url.searchParams.get(AUDIO_MARKER);
  url.searchParams.delete(AUDIO_MARKER);
  return { url, audio: audio === "sub" || audio === "dub" ? audio : null };
}
