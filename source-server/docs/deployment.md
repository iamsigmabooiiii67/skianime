# Deployment and Android integration

## Public endpoint and service

The API is public at `https://api.banime.top`; the Node process listens only on loopback port `4124`, behind Caddy TLS. The API has no bearer authentication. Its required User-Agent is a spoofable compatibility filter, not app authentication.

Environment settings:

```dotenv
SOURCE_AUTH_MODE=public
HOST=127.0.0.1
PORT=4124
PUBLIC_BASE_URL=https://api.banime.top
REQUIRED_USER_AGENT=ski-animeapp/1.1
TRUST_PROXY=true
REQUEST_BODY_LIMIT=65536
PLAYLIST_LIMIT=2097152
PROVIDER_DEADLINE_MS=7000
RESOLVE_DEADLINE_MS=15000
MAX_REDIRECTS=3
MAX_MEDIA_BYTES=21474836480
# Optional, only for a browser application:
# CORS_ORIGIN=https://app.example
```

Install the unit from `deploy/skianime-source.service`. It runs Node as the non-root `skianime-source` user, has no Linux capabilities, writes no runtime files, and listens on loopback. Check before starting:

```sh
node --version  # use Node 22+
npm test
install -d -o root -g root -m 0755 /srv/skianime-source
useradd --system --home /nonexistent --shell /usr/sbin/nologin --user-group skianime-source
chown -R root:root /srv/skianime-source
chmod -R go-w /srv/skianime-source
install -o root -g root -m 0644 deploy/skianime-source.service /etc/systemd/system/skianime-source.service
```

Do not expose TCP port `4124`; Caddy proxies the standalone `api.banime.top` site to loopback. Ensure ports `80` and `443` are open and the DNS record is proxied to this origin.

```sh
systemctl daemon-reload
systemctl enable --now skianime-source.service
systemctl status skianime-source.service
curl --fail -H 'User-Agent: ski-animeapp/1.1' https://api.banime.top/api/health
```

Create the dedicated account before setting ownership on the environment file. Review an existing file rather than overwriting it:

```sh
getent passwd skianime-source || useradd --system --home /nonexistent --shell /usr/sbin/nologin --user-group skianime-source
test -e /etc/skianime-source.env || install -o root -g skianime-source -m 0640 /dev/null /etc/skianime-source.env
```

The request log contains only provider ID, duration, outcome code, and the correlation ID. Do not add a reverse proxy that logs request query strings; the media relay URL includes signed upstream URLs.

## Android settings

Use `https://api.banime.top` as the API base and `/api/proxy` as the playback-relay path. Send `User-Agent: ski-animeapp/1.1` on every API call, including all media-player child requests. This header is easily spoofed and does not authenticate the app. Keep the provider's `pageUrl` in the media request's `referer` parameter.

```kotlin
val request = Request.Builder()
    .url("https://api.banime.top/api/v1/resolve")
    .header("User-Agent", "ski-animeapp/1.1")
    .post(jsonBody)
    .build()

// For each direct HLS/progressive URL from the successful response:
val playbackUrl = Uri.parse("https://api.banime.top/api/proxy")
    .buildUpon()
    .appendQueryParameter("url", resolved.stream.url)
    .appendQueryParameter("referer", resolved.stream.pageUrl)
    .build()
```

Configure the player's HTTP data source with the same `User-Agent` as a default request property so it is included on every HLS playlist, segment, key, map, and subtitle request. Map `hls` to `PlaybackKind.HLS`, `progressive` to `PlaybackKind.PROGRESSIVE`, and map `provider.id`, `stream.url`, `pageUrl`, `qualities`, `audio`, and `subtitles` to the corresponding playback fields. Set the media-origin HTTP `Referer` server-side; never let the application construct arbitrary upstream headers.

Request/response shapes, status codes, and supported audio modes remain the API contract in `README.md`.

## Updates and verification

Stage the source in a separate directory and run `npm test`. Load the service's existing environment without printing it, then run `node scripts/probe-providers.mjs --write` from the staged directory. This checks Boruto episode 92 and only enables audio modes with validated media. Review the resulting provider-status file before copying the staged source into place. Never restart with an empty or stale provider registry.

Keep a private backup of the previous service directory. Application updates use `systemctl restart skianime-source.service`; they do not require reloading Caddy or systemd. Wait for the service's loopback health endpoint before checking the public endpoint. Check `/api/v1/providers` through the public hostname, then run `node scripts/verify-pairing.mjs`. The pairing script uses synthetic data and checks approval, device roles, encrypted one-time transfer, and replay rejection. `node scripts/verify-streams.mjs` additionally uses ffprobe to check H.264/AAC media through direct and relay routes. Reports contain codecs and timing, never media URLs or account credentials.

The deployed verification enabled AniLight and 123Anime in Sub and Dub. AniZone was blocked from the production host and remains disabled server-side; the Android app retains its built-in adapter. Direct AniZone checks from a different connection still passed. The media allowlist includes the exact reviewed `seiryuu.vid-cdn.xyz` host so client-discovered media can use optional relay routing.
