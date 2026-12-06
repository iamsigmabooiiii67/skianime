// Five aligned sync bytes distinguish MPEG-TS from an image or random data.
export function mpegTsOffset(buffer, limit = 4096) {
  const end = Math.min(limit, buffer.length - 188 * 4);
  for (let index = 0; index < end; index++) {
    if ([0, 1, 2, 3, 4].every((packet) => buffer[index + 188 * packet] === 0x47)) return index;
  }
  return -1;
}

export function shiftedRange(range, offset) {
  const match = String(range || "").match(/^bytes=(\d+)-(\d*)$/);
  if (!match || !offset) return range;
  return `bytes=${Number(match[1]) + offset}-${match[2] ? Number(match[2]) + offset : ""}`;
}

export function mediaHeaders(headers, { offset = 0, skipped = 0, contentType } = {}) {
  const output = new Headers(headers);
  if (contentType) output.set("content-type", contentType);
  if (skipped && output.has("content-length")) output.set("content-length", String(Number(output.get("content-length")) - skipped));
  const range = output.get("content-range")?.match(/^bytes (\d+)-(\d+)\/(\d+)$/);
  if (range && offset) {
    const start = Number(range[1]) + skipped - offset;
    const end = Number(range[2]) - offset;
    const total = Number(range[3]) - offset;
    if (start >= 0 && end >= start && total > end) output.set("content-range", `bytes ${start}-${end}/${total}`);
    else throw new Error("Invalid wrapped-media byte range");
  }
  if (offset) output.delete("etag");
  return output;
}
