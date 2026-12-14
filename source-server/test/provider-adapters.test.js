import test from "node:test";
import assert from "node:assert/strict";
import { readFileSync } from "node:fs";
import { createAniZoneAdapter, hlsAudioKind } from "../src/providers/anizone.js";
import { assertSafeUrl } from "../src/security.js";
import { AppError } from "../src/errors.js";

function response(body, { status = 200, headers = {} } = {}) {
  return new Response(body, { status, headers });
}

const providerRequest = {
  anime: { titles: ["Cowboy Bebop"], malId: 1, year: 1998, format: "TV" },
  episode: 1,
  audio: "sub",
  quality: "720p",
  providerId: null,
  excludeProviderIds: [],
};

function mediaValidator(hosts) {
  return (value, allowed) => assertSafeUrl(value, allowed || hosts, { resolveDns: false });
}

test("AniZone follows the reviewed search, episode, player and HLS flow", async () => {
  const slug = "cowboy-bebop";
  const searchFixture = readFileSync(new URL("./fixtures/anizone-search.html", import.meta.url), "utf8");
  const episodeFixture = readFileSync(new URL("./fixtures/anizone-episodes.html", import.meta.url), "utf8");
  const playerFixture = readFileSync(new URL("./fixtures/anizone-player.html", import.meta.url), "utf8");
  const hosts = new Set(["anizone.to"]);
  const fetched = [];
  const fetchImpl = async (value) => {
    const url = new URL(value);
    fetched.push(url.pathname + url.search);
    if (url.pathname === "/anime") return response(searchFixture);
    if (url.pathname === `/anime/${slug}`) return response(episodeFixture);
    if (url.pathname === `/anime/${slug}/1`) return response(playerFixture);
    if (url.pathname === "/media/master.m3u8") {
      return response("#EXTM3U\n#EXT-X-STREAM-INF:BANDWIDTH=500000,RESOLUTION=1280x720\n720/playlist.m3u8\n", { headers: { "content-type": "application/vnd.apple.mpegurl" } });
    }
    return response("not found", { status: 404 });
  };
  const adapter = createAniZoneAdapter({ fetchImpl, resolveDns: false });
  const result = await adapter.resolve(providerRequest, {
    signal: new AbortController().signal,
    mediaHosts: hosts,
    maxRedirects: 2,
    validateMediaUrl: mediaValidator(hosts),
  });
  assert.deepEqual(result.provider, { id: "anizone", name: "AniZone" });
  assert.equal(result.stream.audio, "sub");
  assert.equal(result.stream.kind, "hls");
  assert.equal(result.stream.url, "https://anizone.to/media/720/playlist.m3u8");
  assert.deepEqual(result.stream.qualities, ["720p"]);
  assert.deepEqual(result.stream.subtitles, [{ url: "https://anizone.to/subtitles/en.vtt", label: "English", language: "en", isDefault: true, format: "vtt" }]);
  assert.ok(fetched.some((path) => path.startsWith("/anime?search=")));
  assert.ok(fetched.includes(`/anime/${slug}/1`));
});

test("AniZone rejects a master playlist whose selected audio track is explicitly English", async () => {
  assert.equal(hlsAudioKind([
    "#EXTM3U",
    '#EXT-X-MEDIA:TYPE=AUDIO,GROUP-ID="audio",NAME="English",LANGUAGE="en",DEFAULT=YES,URI="audio/en.m3u8"',
    '#EXT-X-STREAM-INF:BANDWIDTH=500000,RESOLUTION=1280x720,AUDIO="audio"',
  ].join("\n")), "dub");
  const fixtureSearch = readFileSync(new URL("./fixtures/anizone-search.html", import.meta.url), "utf8");
  const fixtureEpisodes = readFileSync(new URL("./fixtures/anizone-episodes.html", import.meta.url), "utf8");
  const fixturePlayer = readFileSync(new URL("./fixtures/anizone-player.html", import.meta.url), "utf8");
  const hosts = new Set(["anizone.to"]);
  const fetchImpl = async (value) => {
    const url = new URL(value);
    if (url.pathname === "/anime") return response(fixtureSearch);
    if (url.pathname === "/anime/cowboy-bebop") return response(fixtureEpisodes);
    if (url.pathname === "/anime/cowboy-bebop/1") return response(fixturePlayer);
    if (url.pathname === "/media/master.m3u8") {
      return response([
        "#EXTM3U",
        '#EXT-X-MEDIA:TYPE=AUDIO,GROUP-ID="audio",NAME="English",LANGUAGE="en",DEFAULT=YES,URI="audio/en.m3u8"',
        '#EXT-X-STREAM-INF:BANDWIDTH=500000,RESOLUTION=1280x720,AUDIO="audio"',
        "720/playlist.m3u8",
      ].join("\n"), { headers: { "content-type": "application/vnd.apple.mpegurl" } });
    }
    return response("not found", { status: 404 });
  };
  const adapter = createAniZoneAdapter({ fetchImpl, resolveDns: false });
  await assert.rejects(() => adapter.resolve(providerRequest, {
    signal: new AbortController().signal,
    mediaHosts: hosts,
    validateMediaUrl: mediaValidator(hosts),
  }), (error) => error instanceof AppError && error.code === "NO_STREAM");
});

test("AniZone resolves the exact requested episode without waiting for catalogue pagination", async () => {
  const search = readFileSync(new URL("./fixtures/anizone-search.html", import.meta.url), "utf8");
  const player = readFileSync(new URL("./fixtures/anizone-player.html", import.meta.url), "utf8");
  const fetched = [];
  const adapter = createAniZoneAdapter({ resolveDns: false, fetchImpl: async (value) => {
    const url = new URL(value);
    fetched.push(url.pathname);
    if (url.pathname === "/anime") return response(search);
    if (url.pathname === "/anime/cowboy-bebop/92") return response(player);
    if (url.pathname === "/media/master.m3u8") return response("#EXTM3U\n#EXTINF:4,\npart.ts\n#EXT-X-ENDLIST\n");
    throw new Error("Unexpected catalogue or episode request");
  } });
  const hosts = new Set(["anizone.to"]);
  const result = await adapter.resolve({ ...providerRequest, episode: 92 }, {
    signal: new AbortController().signal, mediaHosts: hosts, validateMediaUrl: mediaValidator(hosts)
  });
  assert.ok(result.stream.pageUrl.endsWith("/92"));
  assert.equal(fetched.includes("/anime/cowboy-bebop"), false);
});

test("AniZone refuses dub requests rather than returning a sub stream", async () => {
  const hosts = new Set(["anizone.to"]);
  const anizone = createAniZoneAdapter({ fetchImpl: async () => { throw new Error("unexpected source call"); } });
  const input = { ...providerRequest, audio: "dub" };
  const context = { signal: new AbortController().signal, mediaHosts: hosts, validateMediaUrl: mediaValidator(hosts) };
  await assert.rejects(() => anizone.resolve(input, context), (error) => error instanceof AppError && error.code === "NO_STREAM");
});
