import test from "node:test";
import assert from "node:assert/strict";
import { createAnimeOnsenAdapter } from "../src/providers/animeonsen.js";

const animeOnsen = { clientId: "fixture-id", clientSecret: "fixture-secret", searchToken: "fixture-search" };
const input = { anime: { titles: ["Cowboy Bebop"], malId: 1 }, audio: "sub", episode: 2, quality: "720p" };
const context = { signal: new AbortController().signal, mediaHosts: new Set(["media.example"]) };

test("AnimeOnsen follows the v4 episode map, limits credentials to their hosts and refreshes signed media", async () => {
  const calls = [];
  let streams = 0;
  const adapter = createAnimeOnsenAdapter({ animeOnsen, resolveDns: false, fetchImpl: async (url, { method, headers, body }) => {
    calls.push(url.pathname);
    if (url.hostname === "search.animeonsen.xyz") {
      assert.equal(url.pathname, "/indexes/content/search");
      assert.equal(headers.Authorization, "Bearer fixture-search");
      assert.equal(method, "POST");
      assert.deepEqual(JSON.parse(body), { q: "Cowboy Bebop" });
      return Response.json({ hits: [
        { content_id: "other", content_title_en: "Cowboy Bebop", mal_id: 42 },
        { content_id: "bebop", content_title_en: "Cowboy Bebop", mal_id: 1 },
      ] });
    }
    if (url.hostname === "auth.animeonsen.xyz") {
      assert.equal(url.pathname, "/oauth/token");
      assert.equal(new URLSearchParams(body).get("grant_type"), "client_credentials");
      return Response.json({ access_token: "fixture-access", expires_in: 300 });
    }
    if (url.hostname === "api.animeonsen.xyz") {
      assert.equal(headers.Authorization, "Bearer fixture-access");
      if (url.pathname === "/v4/content/bebop/episodes") return Response.json({ "1": {}, "2.0": {}, "3.5": {} });
      assert.equal(url.pathname, "/v4/content/bebop/video/2.0");
      return Response.json({ uri: { stream: `https://media.example/video.m3u8?part=${++streams}`,
        subtitles: { "en-US": "https://media.example/sub.vtt", es: "https://unverified.example/sub.vtt" } },
        metadata: { subtitles: { "en-US": "English" } } });
    }
    assert.equal(headers.Authorization, undefined);
    assert.equal(url.hostname, "media.example");
    return new Response("#EXTM3U\n#EXTINF:4,\npart.ts\n");
  } });
  const first = await adapter.resolve(input, context);
  assert.equal(first.stream.kind, "hls");
  assert.equal(first.stream.audio, "sub");
  assert.equal(first.stream.pageUrl, "https://www.animeonsen.xyz/watch/bebop?episode=2.0");
  assert.deepEqual(first.stream.subtitles.map((item) => item.label), ["English"]);
  assert.doesNotMatch(JSON.stringify(first), /fixture-/);
  assert.notEqual((await adapter.resolve(input, context)).stream.url, first.stream.url);
  await assert.rejects(adapter.resolve({ ...input, episode: 3 }, context), { code: "EPISODE_NOT_FOUND" });
  assert.equal(calls.filter((path) => path.endsWith("episodes")).length, 1);
  assert.equal(calls.filter((path) => path.endsWith("search")).length, 1);
});

test("AnimeOnsen skips unconfigured and opposite-audio lookups before issuing any request", async () => {
  let requests = 0;
  const fetchImpl = () => { requests++; throw new Error("unexpected"); };
  await assert.rejects(createAnimeOnsenAdapter({ fetchImpl }).resolve(input, context), { code: "NO_STREAM" });
  await assert.rejects(createAnimeOnsenAdapter({ fetchImpl, animeOnsen }).resolve({ ...input, audio: "dub" }, context), { code: "NO_STREAM" });
  assert.equal(requests, 0);
});
