import { createAniZoneAdapter } from "./anizone.js";
import { createAnimeOnsenAdapter } from "./animeonsen.js";
import { createAniLightAdapter } from "./anilight.js";
import { createAnikotoAdapter } from "./anikoto.js";
import { createAniCrushAdapter } from "./anicrush.js";
import { createKickAssAnimeAdapter } from "./kickassanime.js";
import { createAnvAdapter } from "./anv.js";
import { create123AnimeAdapter } from "./123anime.js";
import { readFileSync } from "node:fs";

export function createProviders(options = {}) {
  const adapters = [
    createAniZoneAdapter(options),
    createAnimeOnsenAdapter(options),
    createAniLightAdapter(options),
    createAnikotoAdapter(options),
    createAniCrushAdapter(options),
    createKickAssAnimeAdapter(options),
    createAnvAdapter(options),
    create123AnimeAdapter(options),
  ];
  const status = options.providerStatus || JSON.parse(readFileSync(new URL("../provider-status.json", import.meta.url), "utf8")).providers;
  for (const adapter of adapters) {
    adapter.verifiedAudio = (status[adapter.id]?.audio || []).filter((audio) => adapter.audio.includes(audio));
    adapter.enabled = adapter.configured !== false && adapter.verifiedAudio.length > 0;
  }
  return new Map(adapters.map((adapter) => [adapter.id, adapter]));
}
