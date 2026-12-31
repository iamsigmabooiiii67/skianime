import { rename, rm, writeFile } from "node:fs/promises";
import { randomUUID } from "node:crypto";

export function verifiedRegistry(checks, cases) {
  const providers = {};
  const modes = ["sub", "dub"];
  const valid = checks.filter((item) => cases.some((sample) => sample.label === item.case && sample.episode === item.episode));
  for (const id of new Set(valid.map((item) => item.providerId))) {
    const results = valid.filter((item) => item.providerId === id);
    const audio = modes.filter((mode) => new Set(results.filter((item) => item.audio === mode).map((item) => item.case)).size >= 2);
    if (!audio.length) continue;
    // This report is checked into a public repository. Only retain coverage evidence.
    providers[id] = { audio, checks: results.filter((item) => audio.includes(item.audio))
      .map(({ case: label, episode, audio, kind }) => ({ case: label, episode, audio, kind })) };
  }
  const verified = Object.values(providers);
  const missing = [];
  for (const sample of cases) {
    for (const mode of modes) {
      if (!verified.some((entry) => entry.checks.some((item) => item.case === sample.label && item.audio === mode))) {
        missing.push(`${sample.label} ${mode}`);
      }
    }
  }
  if (verified.length < 2 || missing.length) {
    throw new Error(`Deployment blocked: ${verified.length} of 2 required providers verified. Missing coverage: ${missing.join(", ") || "none"}`);
  }
  return { checkedAt: new Date().toISOString(), providers };
}

export async function writeRegistry(path, registry) {
  const temp = new URL(`./provider-status-${randomUUID()}.tmp`, path);
  try {
    await writeFile(temp, JSON.stringify(registry, null, 2) + "\n", { flag: "wx" });
    await rename(temp, path);
  } finally {
    await rm(temp, { force: true });
  }
}
