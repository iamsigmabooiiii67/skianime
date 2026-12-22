# Skianime stream relay

This Cloudflare Pages Function is an optional alternate relay. The Android app defaults to `https://api.banime.top` and does not expose relay URL or token fields in Settings. Use this deployment only for a separately configured client that already sends the required Bearer token.

It relays approved HTTPS media requests, preserves unencoded byte ranges, and rewrites HLS resource URLs back through the relay. It adds CORS headers to the relay response; it cannot fix a provider outage, wrong audio match, or an expired stream URL.

## Deploy to Pages

Create a Cloudflare Pages project connected to this repository. In Build settings, set the root directory to `cloudflare-proxy`, leave the build command blank, and set the output directory to `public`. `functions/` and `public/_routes.json` are part of the deployment; don't deploy only the static `public` folder. The deployed endpoint will be:

```text
https://<your-project>.pages.dev/api/proxy
```

Check the deployment at `https://<your-project>.pages.dev/api/health`. It returns `configured: true` when the secret is set, without exposing its value.

In Pages > Settings > Variables and Secrets, add `PROXY_TOKEN` as an encrypted secret for Production (and Preview if you use preview deployments). Use a random value, for example:

```sh
openssl rand -hex 32
```

The relay token is not included in the Android app by default. A client using this alternate relay must send the same token in the Authorization header. Do not put the token in a URL.

Scope that header to the exact configured relay origin, including scheme and port. Do not attach it as a default header on a client that follows arbitrary upstream URLs. The function never forwards incoming Authorization, Cookie, or Proxy-Authorization headers to providers, and rewritten URLs never contain the relay token.

The relay only accepts known provider and media domains. If a provider starts using a new CDN, add its exact parent hostname to `EXTRA_ALLOWED_HOSTS` in the Pages environment, as a comma-separated list. Do not add broad unrelated domains.

## App setup

After Pages deploys, set the token in the Production environment and configure the client to use this relay URL with that token. The relay handles HLS/MP4 media requests; catalogue and source resolution remain on the device.

## Request shape

```text
GET /api/proxy?url=<encoded-https-media-url>&referer=<encoded-provider-page>
Authorization: Bearer <PROXY_TOKEN>
Range: bytes=0-
```

HLS variant playlists, segments, initialization maps, renditions, keys and session URI attributes must resolve to approved HTTPS hosts. URI attributes work at the start of an attribute list and after commas; quoted commas in other attributes are preserved. Relative and protocol-relative resource URLs are resolved against the final upstream playlist URL. Fragments are removed before fetching. A fragment-only resource URI is rejected.

An unsafe, malformed or unsupported resource rejects the entire playlist with a 502 response. The function never leaves rejected resource URLs in an otherwise successful playlist. An existing absolute same-origin `/api/proxy` resource is unwrapped, validated and rebuilt with the current referer. Recursive wrappers, unknown wrapper parameters and off-origin relay hosts are rejected. Every nested playlist request still needs its own Authorization header.

All redirects are manual and checked against the same allowlist, with at most five hops. Rejected destinations, missing Location headers, unsupported 3xx statuses and redirect loops return a 502 without a Location header. Provider error bodies and raw fetch exception messages are not sent to clients.

The relay supports plain HTTPS HLS resources and media bytes. It rejects data/skd and other non-HTTPS resource schemes, HLS variable definitions, content steering, interstitial asset-list indirection, and DASH manifests. Partial HLS playlists are rejected because a fragment cannot be rewritten safely. These restrictions can make some DRM or newer manifest formats unavailable through this optional relay.

Media requests keep `Range`, `If-Range` and conditional request headers. Valid identity 206 responses keep their byte metadata and validators. Fetch requests ask for identity encoding. Unsupported content encodings and every encoded 206 response are rejected before reading the body.

Compressed responses are rejected by default. Node's native fetch can return decoded bytes while retaining the encoded representation's headers; that behavior is not assumed for Cloudflare's body stream. Leave `FETCH_DECODES_CONTENT_ENCODING` unset unless authorized staging checks establish that the deployed runtime fully decodes gzip, x-gzip, deflate and br bodies, including supported coding chains, before the function reads them. Only then set it to the exact value `true`. This is a deployment assertion, not encoding detection: setting it on a runtime that exposes compressed bytes is unsupported. The function does not guess from payload signatures or decompress a second time.

With that verified decoding opt-in, decoded responses drop Content-Encoding, Content-Length, Content-Range, Accept-Ranges and ETag. Their encoded lengths, byte offsets and validators cannot be used to resume decoded downloads. The same metadata normalization applies to HEAD and 304 responses. Last-Modified and Content-Type are preserved for ordinary decoded media and subtitles; rewritten playlists get fresh relay headers.

A 416 error body is always discarded, so its encoding does not need to be decoded or supported. The bodyless response can retain a valid `bytes */<size>` Content-Range and Last-Modified. Identity 416 responses can retain ETag; encoded error responses cannot. Error-body Content-Length, Content-Type and Accept-Ranges are omitted.

## Resource limits

- Upstream headers, redirects, bounded prefix inspection and complete playlist reads share a 20-second deadline.
- Media streams have a 30-second idle deadline, reset for each delivered chunk. Active playback can outlast the header deadline. Client cancellation cancels the upstream fetch and reader.
- A playlist can contain at most 1,500,000 input bytes and 10,000 resource references. Rewritten output is limited to 6,000,000 bytes. Input is counted incrementally before allocation of the complete text; Content-Length is only an early rejection check.
- Media responses are limited to 20 GiB, both by declared size and streamed bytes. Full files remain streamed; they are not buffered in memory.
- At most 16 transfers can be active in one isolate, including returned media streams. Excess requests get 429 with Retry-After. This is a local concurrency bound, not a distributed rate limit or an account quota.
- Target URLs are limited to 12,000 characters and referers to 4,096 characters. Literal IP addresses, embedded user credentials, non-default ports, control characters and backslashes are rejected. Subdomains of configured parent hosts are still allowed, so only configure domains you trust. The function does not implement Node-style DNS address validation; Cloudflare's fetch/network policy and the reviewed hostname allowlist remain required boundaries.

Extensionless responses are inspected for an HLS header using a bounded prefix, so a playlist labeled as an image or generic binary response still receives the same checks. The original prefix is preserved for ordinary media and subtitle responses.

## Local checks

From the repository root with Node 22:

```sh
node --experimental-strip-types --test cloudflare-proxy/test/*.test.mjs
```

The tests invoke the public `onRequest` handlers with synthetic Request, Response and ReadableStream fixtures. Relay fetch calls are replaced with fixtures; no provider or production endpoint is called. Fake timers cover deadlines without waiting in real time. The suite covers resource rewriting and rejection, nested and existing relay URLs, redirects, authentication, byte ranges, decoded response headers, byte/output limits, cancellation, reader failures and concurrency slot cleanup.

For a source-only coverage report:

```sh
node --experimental-strip-types --experimental-test-coverage --test-coverage-include='**/cloudflare-proxy/functions/**/*.ts' --test cloudflare-proxy/test/*.test.mjs
```

A scoped dependency-free DOM/Web API type configuration is in `cloudflare-proxy/tsconfig.json`. If TypeScript is already installed, run:

```sh
tsc --project cloudflare-proxy/tsconfig.json
```

Node's type stripping validates executable syntax but does not typecheck. Decoded-body fixtures explicitly enable the verified-runtime decoding opt-in; separate tests check that compressed bodies are rejected without it. Local Fetch fixtures do not establish actual Cloudflare edge compression, DNS behavior, isolate lifetime or disconnected-client behavior. Verify those on an authorized staging deployment before release, and keep the decoding opt-in unset without that evidence. The streamed 20 GiB cutoff is not exercised by sending a 20 GiB test fixture; the declared-size rejection is covered locally.
