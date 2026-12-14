import test from "node:test";
import assert from "node:assert/strict";
import { createProviders } from "../src/providers/index.js";
import { create123AnimeAdapter } from "../src/providers/123anime.js";
import { createAniLightAdapter } from "../src/providers/anilight.js";
import { createAnvAdapter } from "../src/providers/anv.js";
import { createAniCrushAdapter } from "../src/providers/anicrush.js";
import { createAnikotoAdapter } from "../src/providers/anikoto.js";
import { createKickAssAnimeAdapter } from "../src/providers/kickassanime.js";
import { createAniHqAdapter } from "../src/providers/anihq.js";
import { selectHlsAudio, upstreamPage } from "../src/hls-audio.js";
import { probeDirectMedia } from "../src/media.js";
import { safeFetch } from "../src/http.js";
import { unpackPlayerScripts, scanMediaPage } from "../src/providers/embeds.js";

const mp4 = Buffer.concat([Buffer.from([0, 0, 0, 24]), Buffer.from("ftypisom"), Buffer.alloc(52)]);
const json = (value, headers = {}) => new Response(JSON.stringify(value), { headers: { "content-type": "application/json", ...headers } });
const html = (value, headers = {}) => new Response(value, { headers: { "content-type": "text/html", ...headers } });
const hls = (value) => new Response(value, { headers: { "content-type": "application/vnd.apple.mpegurl" } });
const input = (audio = "sub") => ({ anime: { titles: ["Naruto"], anilistId: 20, malId: 20, year: 2002 }, episode: 1, audio, quality: null });
const ctx = () => ({ signal: AbortSignal.timeout(2000), mediaHosts: new Set(["media.example", "anv.to", "media.satella.buzz", "hls.krussdomi.com"]), maxRedirects: 3 });
const leaf = "#EXTM3U\n#EXT-X-TARGETDURATION:4\n#EXTINF:4,\nsegment.ts\n#EXT-X-ENDLIST\n";
const bilingual = [
  "#EXTM3U",
  '#EXT-X-MEDIA:TYPE=AUDIO,GROUP-ID="a",LANGUAGE="ja",NAME="Japanese",DEFAULT=YES,URI="ja.m3u8"',
  '#EXT-X-MEDIA:TYPE=AUDIO,GROUP-ID="a",LANGUAGE="en",NAME="English",DEFAULT=NO,URI="en.m3u8"',
  '#EXT-X-STREAM-INF:BANDWIDTH=500000,AUDIO="a",RESOLUTION=1280x720',
  "video.m3u8",
].join("\n");

test("unverified, unconfigured and restricted adapters stay out of the runtime catalog", () => {
  const providers = createProviders({ providerStatus: { anihq: { audio: ["sub"] }, animeonsen: { audio: ["sub"] } } });
  assert.ok(providers.has("animeonsen"));
  assert.ok(!providers.has("anihq"));
  assert.ok([...providers.values()].every((provider) => provider.enabled === false));
});

test("bilingual HLS keeps requested audio and preserves video variants", () => {
  for (const [audio, language] of [["sub", "ja"], ["dub", "en"]]) {
    const selected = selectHlsAudio(bilingual, audio);
    assert.equal(selected.selected, true);
    assert.equal((selected.text.match(/#EXT-X-MEDIA:/g) || []).length, 1);
    assert.match(selected.text, new RegExp(`LANGUAGE="${language}"`));
    assert.match(selected.text, /DEFAULT=YES,AUTOSELECT=YES/);
    assert.match(selected.text, /AUDIO="a"/);
    assert.match(selected.text, /video.m3u8/);
  }
  assert.throws(() => selectHlsAudio(bilingual.replace(/LANGUAGE="en"/g, 'LANGUAGE="de"').replace(/NAME="English"/g, 'NAME="German"'), "dub"), /requested audio/);
  assert.throws(() => selectHlsAudio(leaf, "dub", { requireEvidence: true }), /requested audio/);
});

test("direct media probing rejects HTML even when named mp4 or mislabeled video", async () => {
  for (const type of ["text/html", "video/mp4", "application/octet-stream"]) {
    await assert.rejects(() => probeDirectMedia("https://media.example/fake.mp4", "https://provider.example/", input(), ctx(), {
      resolveDns: false, fetchImpl: async () => new Response("<!doctype html><html>embed player</html>", { headers: { "content-type": type } }),
    }), (error) => error.code === "NO_STREAM");
  }
});

test("recognizes extensionless HLS with an image Content-Type", async () => {
  const result = await probeDirectMedia("https://media.example/cdn/opaque", "https://provider.example/", input(), ctx(), {
    resolveDns: false, fetchImpl: async () => new Response(leaf, { headers: { "content-type": "image/jpeg" } }),
  });
  assert.equal(result.kind, "hls");
});

test("123Anime selects the requested catalogue audio and never returns an embed fallback", async () => {
  for (const audio of ["sub", "dub"]) {
    const calls = [];
    const provider = create123AnimeAdapter({ resolveDns: false, fetchImpl: async (value) => {
      const url = new URL(value); calls.push(url);
      if (url.pathname === "/ajax/film/search") return json({ html: '<a href="/anime/naruto" title="Naruto">Naruto</a><a href="/anime/naruto-dub" title="Naruto (Dub)">Naruto</a>' });
      if (url.pathname === "/ajax/film/sv") {
        const slug = url.searchParams.get("id");
        return json({ html: `<a data-base="1" data-id="${slug}/1">1</a><a data-base="2" data-id="${slug}/2/10">2</a>` });
      }
      if (url.pathname === "/ajax/episode/info") {
        assert.equal(url.searchParams.get("epr").includes("naruto-dub"), audio === "dub");
        return json({ target: "https://play2.echovideo.ru/hs/token" });
      }
      if (url.pathname === "/hs/getSources") return json({ sources: "https://media.example/direct" });
      if (url.hostname === "media.example") return new Response(mp4, { headers: { "content-type": "application/octet-stream" } });
      throw new Error("Unexpected fixture request");
    } });
    const result = await provider.resolve(input(audio), ctx());
    assert.equal(result.stream.audio, audio);
    assert.equal(result.stream.kind, "progressive");
    assert.ok(calls.some((url) => url.pathname === "/hs/getSources"));
  }
  const unavailable = create123AnimeAdapter({ resolveDns: false, fetchImpl: async (value) => {
    const url = new URL(value);
    if (url.pathname.includes("search")) return json({ html: '<a href="/anime/naruto-dub" title="Naruto">Naruto</a>' });
    throw new Error("Must not try an opposite-audio source");
  } });
  await assert.rejects(() => unavailable.resolve(input("sub"), ctx()), (error) => error.code === "EPISODE_NOT_FOUND");
});

test("123Anime uses the exact listed episode ID instead of guessing a path", async () => {
  const calls = [];
  const provider = create123AnimeAdapter({ resolveDns: false, fetchImpl: async (value) => {
    const url = new URL(value); calls.push(url);
    if (url.pathname === "/ajax/film/search") return json({ html: '<a href="/anime/example-show" title="Example Show">Example Show</a>' });
    if (url.pathname === "/ajax/film/sv") return json({ html: '<a data-base="1" data-id="example-show/1">1</a><a data-base="2" data-id="example-show/2/10">2</a>' });
    if (url.pathname === "/ajax/episode/info") {
      const episode = url.searchParams.get("epr").split("/")[1];
      return json({ target: `https://play2.echovideo.ru/hs/ep-${episode}` });
    }
    if (url.pathname === "/hs/getSources") return json({ sources: `https://media.example/${url.searchParams.get("id")}.m3u8` });
    if (url.hostname === "media.example") return new Response(leaf, { headers: { "content-type": "application/vnd.apple.mpegurl" } });
    throw new Error("Unexpected fixture request");
  } });
  const result = await provider.resolve({ anime: { titles: ["Example Show"] }, episode: 2, audio: "sub", quality: null }, ctx());
  assert.equal(result.stream.url, "https://media.example/ep-2.m3u8");
  assert.deepEqual(calls.filter((url) => url.pathname === "/ajax/episode/info").map((url) => url.searchParams.get("epr")), ["example-show/2/10"]);
  await assert.rejects(() => provider.resolve({ anime: { titles: ["Example Show"] }, episode: 99, audio: "sub", quality: null }, ctx()), (error) => error.code === "EPISODE_NOT_FOUND");
});

test("AniLight uses signed tokens, exact audio and the session header", async () => {
  for (const audio of ["sub", "dub"]) {
    const provider = createAniLightAdapter({ resolveDns: false, fetchImpl: async (value, options) => {
      const url = new URL(value);
      if (url.pathname === "/api/search") return json([{ id: 8, anilistId: 20, idMal: 20, title: { english: "Naruto" }, isAdult: false, subEpisodes: 220, dubEpisodes: 220 }]);
      if (url.pathname === "/api/sources/verify") return json({ sessionToken: "fixture-session" });
      if (url.pathname === "/api/sources") {
        assert.equal(options.headers["x-source-session"], "fixture-session");
        assert.equal(url.searchParams.get("language"), audio);
        return json({ audio, animeId: 8, sources: [{ url: "opaque-token", type: "mp4" }] });
      }
      if (url.pathname === "/api/lb/e/opaque-token") return new Response(null, { status: 307, headers: { location: "https://media.satella.buzz/video.mp4" } });
      if (url.hostname === "media.satella.buzz") return new Response(mp4);
      throw new Error("Unexpected fixture request");
    } });
    const result = await provider.resolve(input(audio), ctx());
    assert.equal(result.stream.kind, "progressive");
    assert.equal(result.stream.audio, audio);
    assert.equal(JSON.stringify(result).includes("fixture-session"), false);
  }
});

test("AniLight rejects an explicitly conflicting audio response", async () => {
  const provider = createAniLightAdapter({ resolveDns: false, fetchImpl: async (value) => {
    const url = new URL(value);
    if (url.pathname === "/api/search") return json([{ id: 8, title: { english: "Naruto" } }]);
    if (url.pathname.endsWith("verify")) return json({ sessionToken: "fixture" });
    return json({ audio: "dub", animeId: 8, sources: [{ url: "https://media.example/video.mp4" }] });
  } });
  await assert.rejects(() => provider.resolve(input("sub"), ctx()), (error) => error.code === "NO_STREAM");
});

test("ANV retains its watch cookie for direct media without exposing it", async () => {
  const provider = createAnvAdapter({ resolveDns: false, fetchImpl: async (value, options) => {
    const url = new URL(value);
    if (url.pathname === "/recents.xml") return new Response("<link>https://anv.to/anime/recent/1</link>");
    if (url.pathname === "/anime/recent/1") return html("watch", { "set-cookie": "shiro_watch=fixture-cookie; Path=/; Secure" });
    if (url.pathname === "/api/episode") {
      assert.equal(options.headers.Cookie, "shiro_watch=fixture-cookie");
      return json({ status: "ready", variants: [{ id: "sub", sources: [{ url: "/stream/index.m3u8" }] }, { id: "dub", sources: [{ url: "/stream/dub.m3u8" }] }] });
    }
    assert.equal(options.headers.Cookie, "shiro_watch=fixture-cookie");
    return hls(leaf);
  } });
  const result = await provider.resolve(input("dub"), ctx());
  assert.equal(result.stream.url, "https://anv.to/stream/dub.m3u8");
  assert.deepEqual(await provider.headersFor(result.stream.url), { Cookie: "shiro_watch=fixture-cookie" });
  assert.deepEqual(await provider.headersFor("https://other.example/video"), {});
  assert.equal(JSON.stringify(result).includes("fixture-cookie"), false);
});

test("AniCrush decodes reviewed MegaPlay payloads and selects multi-track audio", async () => {
  const provider = createAniCrushAdapter({ resolveDns: false, fetchImpl: async (value, options) => {
    const url = new URL(value);
    if (url.hostname === "api.anicrush.su") return json({ data: [{ mal_id: 20, title: "Naruto" }] });
    if (url.pathname === "/stream/mal/20/1/dub") return html("<title>File 123 - MegaPlay</title>");
    if (url.pathname === "/stream/getSources") return json({ enc: "fixture-encoded", tracks: [] });
    if (url.hostname === "enc-dec.app") { assert.deepEqual(JSON.parse(options.body), { text: "fixture-encoded" }); return json({ status: 200, result: { file: "https://media.example/master.m3u8" } }); }
    if (url.hostname === "media.example") return hls(bilingual);
    throw new Error("Unexpected fixture request");
  } });
  const result = await provider.resolve(input("dub"), ctx());
  assert.equal(result.stream.kind, "hls");
  assert.equal(new URL(result.stream.pageUrl).searchParams.get("__skiaudio"), "dub");
  assert.equal(upstreamPage(result.stream.pageUrl).url.toString(), "https://megaplay.buzz/");
});

test("Anikoto only attempts servers in the requested audio group", async () => {
  const provider = createAnikotoAdapter({ resolveDns: false, fetchImpl: async (value) => {
    const url = new URL(value);
    if (url.pathname === "/filter") return html('<div class="item "><span data-tip="20"></span><a class="name" href="/watch/naruto/ep-1">Naruto</a></div>');
    if (url.pathname === "/ajax/episode/list/20") return json({ status: 200, result: '<a data-num="1" data-ids="episode-id"></a>' });
    if (url.pathname === "/ajax/server/list") return json({ status: 200, result: '<div data-type="sub"><li data-link-id="sub-id">HD</li></div><div data-type="dub"><li data-link-id="dub-id">HD</li></div>' });
    if (url.pathname === "/ajax/server") { assert.equal(url.searchParams.get("get"), "dub-id"); return json({ result: { url: "https://media.example/video.mp4" } }); }
    if (url.hostname === "media.example") return new Response(mp4);
    throw new Error("Unexpected fixture request");
  } });
  assert.equal((await provider.resolve(input("dub"), ctx())).stream.audio, "dub");
});

test("KAA can use a bilingual sub-row master for dub only with English evidence", async () => {
  const provider = createKickAssAnimeAdapter({ resolveDns: false, fetchImpl: async (value) => {
    const url = new URL(value);
    if (url.pathname === "/api/fsearch") return json({ result: [{ slug: "naruto-fixture", title: "Naruto" }] });
    if (url.pathname.endsWith("/episodes")) return json({ result: [{ episode_number: 1, slug: url.searchParams.get("lang") === "en-US" ? "dub-row" : "sub-row" }] });
    if (url.pathname.endsWith("dub-row")) return json({ episode_number: 1, language: "en-US", servers: [] });
    if (url.pathname.endsWith("sub-row")) return json({ episode_number: 1, language: "ja-JP", servers: [{ src: "https://krussdomi.com/cat-player/player?id=123456789" }] });
    if (url.hostname === "hls.krussdomi.com") return hls(bilingual);
    throw new Error("Unexpected fixture request");
  } });
  const result = await provider.resolve(input("dub"), ctx());
  assert.equal(result.stream.audio, "dub");
  assert.equal(new URL(result.stream.pageUrl).origin, "https://krussdomi.com");
});

test("AniHQ checks non-adult metadata and extracts a direct stream from its labelled player", async () => {
  const embed = `${Buffer.from("Stream-1sub").toString("base64")}:${Buffer.from("https://play.echovideo.ru/embed-0/token").toString("base64")}`;
  const provider = createAniHqAdapter({ resolveDns: false, fetchImpl: async (value, options) => {
    const url = new URL(value);
    if (url.hostname === "graphql.anilist.co") return json({ data: { Media: { id: 20, idMal: 20, isAdult: false, title: { english: "Naruto" } } } });
    if (url.hostname === "anihq.cc") assert.match(options.headers["User-Agent"], /Chrome\/157/);
    if (url.pathname === "/") return html('search_actions:"fixture-nonce"');
    if (url.searchParams.get("action") === "instant_search") return json({ success: true, data: { html: '<a href="https://anihq.cc/anime-show/naruto/" title="Naruto">Naruto</a>' } });
    if (url.pathname.startsWith("/anime-show/")) return html('<body class="postid-123"></body>');
    if (url.searchParams.get("action") === "get_episodes") return json({ success: true, data: { max_episodes_page: 1, episodes: [{ meta_number: "1", url: "https://anihq.cc/watch/naruto-episode-1/" }] } });
    if (url.pathname.startsWith("/watch/")) return html(`<button data-embed-id="${embed}"></button>`);
    if (url.pathname === "/embed-0/getSources") return json({ sources: [{ file: "https://media.example/video.mp4" }] });
    if (url.hostname === "media.example") return new Response(mp4);
    throw new Error("Unexpected fixture request");
  } });
  const result = await provider.resolve(input(), ctx());
  assert.equal(result.stream.kind, "progressive");
  assert.equal(result.stream.audio, "sub");
});

test("cross-origin redirects cannot leak upstream sessions or authorization", async () => {
  const seen = [];
  await safeFetch("https://api.example/start", {
    allowedHosts: new Set(["api.example", "media.example"]), resolveDns: false,
    headers: { Cookie: "private", Authorization: "Bearer private", "x-source-session": "private", Referer: "https://provider.example/" },
    fetchImpl: async (_url, options) => {
      seen.push(options.headers);
      return seen.length === 1 ? new Response(null, { status: 307, headers: { location: "https://media.example/video.mp4" } }) : new Response(mp4);
    },
  });
  assert.equal(seen[1].Cookie, undefined);
  assert.equal(seen[1].Authorization, undefined);
  assert.equal(seen[1]["x-source-session"], undefined);
  assert.equal(seen[1].Referer, "https://provider.example/");
});

test("player dictionary unpacking extracts data without executing remote JavaScript", () => {
  const packed = "eval(function(p,a,c,k,e,d){throw new Error('must never execute')}('0:\"1://2/3.4\"',5,5,'file|https|media.example|master|m3u8'.split('|'),0,{}))";
  assert.deepEqual(unpackPlayerScripts(packed), ['file:"https://media.example/master.m3u8"']);
  assert.equal(scanMediaPage(packed, "https://uqload.vc/").sources[0].url, "https://media.example/master.m3u8");
});
