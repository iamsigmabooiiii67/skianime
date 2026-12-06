import test from "node:test";
import assert from "node:assert/strict";
import { readFileSync } from "node:fs";
import { createAniZoneAdapter, hlsAudioKind } from "../src/providers/anizone.js";
import { createAnimeOnsenAdapter } from "../src/providers/animeonsen.js";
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
  const hosts = new Set(["anizone.to", "www.animeonsen.xyz", "api.animeonsen.xyz", "search.animeonsen.xyz", "cdn.animeonsen.xyz"]);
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
  const adapter = createAniZoneAdapter({ fetchImpl });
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
  const adapter = createAniZoneAdapter({ fetchImpl });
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
  const adapter = createAniZoneAdapter({ fetchImpl: async (value) => {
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

function animeOnsenFixture({ stream = "https://cdn.animeonsen.xyz/video/hls/content-123/1/manifest.m3u8" } = {}) {
  const secret = "test-provider-jwt";
  const encodedSession = Buffer.from([...secret].map((character) => String.fromCharCode(character.charCodeAt(0) - 1)).join("")).toString("base64");
  const home = '<meta name="ao-api-origin" content="https://api.animeonsen.xyz"><meta name="ao-search-origin" content="https://search.animeonsen.xyz"><meta name="ao-search-token" content="search-fixture-token">';
  const calls = [];
  const fetchImpl = async (value, options = {}) => {
    const url = new URL(value);
    calls.push({ url: url.toString(), options });
    if (url.hostname === "www.animeonsen.xyz") {
      return response(home, { headers: { "set-cookie": `ao.session=${encodedSession}; Path=/; SameSite=Strict` } });
    }
    if (url.hostname === "search.animeonsen.xyz") {
      return response(JSON.stringify({ results: [{ hits: [{ content_id: "content-123", content_title_en: "Cowboy Bebop", content_title: "Cowboy Bebop" }] }] }), { headers: { "content-type": "application/json" } });
    }
    if (url.pathname.endsWith("/episodes")) return response(JSON.stringify({ "1": { contentTitle_episode_en: "Asteroid Blues" } }), { headers: { "content-type": "application/json" } });
    if (url.pathname.endsWith("/video/1")) {
      return response(JSON.stringify({
        metadata: { subtitles: { "en-US": "English" } },
        uri: { stream, subtitles: { "en-US": "https://api.animeonsen.xyz/v4/subtitles/content-123/en-US/1" } },
      }), { headers: { "content-type": "application/json" } });
    }
    if (url.hostname === "cdn.animeonsen.xyz" && url.pathname.endsWith(".m3u8")) {
      return response("#EXTM3U\n#EXT-X-STREAM-INF:BANDWIDTH=700000,RESOLUTION=1280x720\n720/index.m3u8\n", { headers: { "content-type": "application/vnd.apple.mpegurl" } });
    }
    return response("not found", { status: 404 });
  };
  return { fetchImpl, calls, secret };
}

test("AnimeOnsen search, auth, HLS stream and subtitle mappings are tested", async () => {
  const fixture = animeOnsenFixture();
  const hosts = new Set(["www.animeonsen.xyz", "api.animeonsen.xyz", "search.animeonsen.xyz", "cdn.animeonsen.xyz"]);
  const adapter = createAnimeOnsenAdapter({ fetchImpl: fixture.fetchImpl });
  const result = await adapter.resolve(providerRequest, {
    signal: new AbortController().signal,
    mediaHosts: hosts,
    maxRedirects: 2,
    validateMediaUrl: mediaValidator(hosts),
  });
  assert.deepEqual(result.provider, { id: "animeonsen", name: "AnimeOnsen" });
  assert.equal(result.stream.url, "https://cdn.animeonsen.xyz/video/hls/content-123/1/720/index.m3u8");
  assert.equal(result.stream.audio, "sub");
  assert.equal(result.stream.kind, "hls");
  assert.deepEqual(result.stream.qualities, ["720p"]);
  assert.deepEqual(result.stream.subtitles, [{ url: "https://api.animeonsen.xyz/v4/subtitles/content-123/en-US/1", label: "English", language: "en-US", isDefault: true, format: "vtt" }]);
  assert.equal(fixture.calls.some(({ options }) => Object.entries(options.headers || {}).some(([name, value]) => name.toLowerCase() === "authorization" && value.includes(fixture.secret))), true);
  assert.equal(JSON.stringify(result).includes(fixture.secret), false);
});

test("AnimeOnsen does not falsely advertise its DASH manifest as HLS or progressive", async () => {
  const fixture = animeOnsenFixture({ stream: "https://cdn.animeonsen.xyz/video/mp4-dash/content-123/1/manifest.mpd" });
  const hosts = new Set(["www.animeonsen.xyz", "api.animeonsen.xyz", "search.animeonsen.xyz", "cdn.animeonsen.xyz"]);
  const adapter = createAnimeOnsenAdapter({ fetchImpl: fixture.fetchImpl });
  await assert.rejects(() => adapter.resolve(providerRequest, {
    signal: new AbortController().signal,
    mediaHosts: hosts,
    maxRedirects: 2,
    validateMediaUrl: mediaValidator(hosts),
  }), (error) => error instanceof AppError && error.code === "NO_STREAM");
});

test("both reviewed provider adapters refuse dub requests rather than returning a sub stream", async () => {
  const hosts = new Set(["anizone.to"]);
  const { fetchImpl } = animeOnsenFixture();
  const anizone = createAniZoneAdapter({ fetchImpl: async () => { throw new Error("unexpected source call"); } });
  const animeonsen = createAnimeOnsenAdapter({ fetchImpl });
  const input = { ...providerRequest, audio: "dub" };
  const context = { signal: new AbortController().signal, mediaHosts: hosts, validateMediaUrl: mediaValidator(hosts) };
  await assert.rejects(() => anizone.resolve(input, context), (error) => error instanceof AppError && error.code === "NO_STREAM");
  await assert.rejects(() => animeonsen.resolve(input, context), (error) => error instanceof AppError && error.code === "NO_STREAM");
});
