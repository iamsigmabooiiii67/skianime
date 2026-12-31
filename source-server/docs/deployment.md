# Deployment and Android integration

## Service configuration

The Node process listens on loopback port `4124` behind Caddy TLS at `https://api.banime.top`. Set `SOURCE_PROXY_TOKEN` in the service environment. All `/api/v1/*` and `/api/proxy` requests require that bearer token and the configured User-Agent. Without a token, health reports `configured: false` and protected routes return HTTP 401. The old `SOURCE_AUTH_MODE=public` setting has no effect.

Use the following settings in `/etc/skianime-source.env`. Supply the token through the deployment secret store.

```dotenv
SOURCE_PROXY_TOKEN=
SOURCE_DEVICE_KEY_HASHES=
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

AnimeOnsen is optional. Supply authorized `ANIMEONSEN_CLIENT_ID`, `ANIMEONSEN_CLIENT_SECRET` and `ANIMEONSEN_SEARCH_TOKEN` values through the service environment before probing it. Add confirmed media hostnames individually to `MEDIA_HOST_ALLOWLIST` as a comma-separated list. The adapter stays disabled without credentials and successful checks. AniHQ is excluded from registration.

The service uses Node 22 and runs as the non-root `skianime-source` user. From a staged copy of `source-server`, run the tests and prepare the service directory.

```sh
node --version  # use Node 22+
npm test
install -d -o root -g root -m 0755 /srv/skianime-source
getent passwd skianime-source || useradd --system --home /nonexistent --shell /usr/sbin/nologin --user-group skianime-source
test -e /etc/skianime-source.env || install -o root -g skianime-source -m 0640 /dev/null /etc/skianime-source.env
chown -R root:root /srv/skianime-source
chmod -R go-w /srv/skianime-source
install -o root -g root -m 0644 deploy/skianime-source.service /etc/systemd/system/skianime-source.service
```

Populate the environment, verify the registry on the target host as described below and install the staged source in `/srv/skianime-source`. Route the TLS site through Caddy to loopback. Keep port `4124` private. On first installation, start the service and check for `{"ok":true,"configured":true}`.

```sh
systemctl daemon-reload
systemctl enable --now skianime-source.service
systemctl status skianime-source.service
curl --fail -H 'User-Agent: ski-animeapp/1.1' https://api.banime.top/api/health
```

## Routes

| Method and path | Behavior |
|---|---|
| `GET /api/health` | Public configuration status |
| `GET /api/v1/access` | Validate an operator-issued device key; returns `deviceAccess: true` only for a registered device |
| `GET /api/v1/providers` | Registered providers and `catalogNeedsRefresh`, set when the last successful check is missing, in the future or at least seven days old |
| `POST /api/v1/resolve` | Resolve one exact episode, optionally pinning a provider |
| `GET`, `HEAD /api/proxy` | Pass `url` and `referer` as encoded query values. Supports byte ranges and HLS children. |
| `POST /api/v1/pair/*` | [Encrypted device pairing](pairing.md) with a separate `X-Pairing-Secret` for operations after create or claim |

An automatic resolve request can use this JSON body.

```json
{"anime":{"anilistId":1,"malId":1,"titles":["Cowboy Bebop"],"year":1998,"format":"TV"},"episode":2,"audio":"sub","quality":"720p","providerId":null,"excludeProviderIds":[]}
```

The following example uses a placeholder media host. `kind` is `hls` or `progressive`. A failed lookup returns a typed error such as `{"error":{"code":"NO_STREAM","message":"No compatible stream was found","retryable":true}}`.

```json
{"provider":{"id":"anizone","name":"AniZone"},"stream":{"url":"https://media.example/episode.m3u8","pageUrl":"https://anizone.to/anime/cowboy-bebop/2","kind":"hls","audio":"sub","qualities":["720p"],"subtitles":[],"expiresAt":"2026-12-14T18:30:00Z"}}
```

Status codes include 400 for invalid input, 401 for missing or invalid authorization, 403 for an incompatible User-Agent, 404 for unavailable providers or episodes, 429 for limits and 502 for upstream failures. Log provider ID, elapsed time, outcome and request ID. Exclude query strings, credentials and request bodies from reverse proxy logs.

## Android settings

For managed devices, provision `source_api_token` through Android managed app configuration for `com.skianime.app` and restart the app. Managed configuration takes precedence. Keep keys out of APKs, source control, logs and URLs.

For an unmanaged phone or TV, generate a unique key in a private secret manager: prefix `skd_` followed by 24 cryptographically random bytes encoded as unpadded base64url (32 characters). Store the lowercase hexadecimal SHA-256 digest of the complete ASCII key, including the prefix, in `SOURCE_DEVICE_KEY_HASHES` (comma-separated). This optional list is active only when `SOURCE_PROXY_TOKEN` is also configured. Restart the staged service to load changes. Deliver only the individual key privately to its device, never the service credential. Under **Settings → Source access**, choose **Add device key**. The app verifies the key before storing it. Remove a digest and restart the service to revoke access. Removing the key in Settings clears the device copy.

Verify provisioning on phones and TVs before replacing a public deployment. Without credentials the app can still use on-device providers; protected endpoints require access.

```kotlin
val request = Request.Builder()
    .url("https://api.banime.top/api/v1/resolve")
    .header("User-Agent", "ski-animeapp/1.1")
    .header("Authorization", "Bearer $sourceApiToken")
    .post(jsonBody)
    .build()

// For each direct HLS/progressive URL from the successful response:
val playbackUrl = Uri.parse("https://api.banime.top/api/proxy")
    .buildUpon()
    .appendQueryParameter("url", resolved.stream.url)
    .appendQueryParameter("referer", resolved.stream.pageUrl)
    .build()
```

Apply the same authorization and User-Agent to each request to this relay, including HLS playlists, segments, keys, maps and subtitles. Omit the bearer on direct media requests. Preserve the returned `pageUrl` as the `referer` parameter.

## Updates and verification

Stage the source in a separate directory and run `npm test`. Load the service environment without printing it, then run `node scripts/probe-providers.mjs --write` on the target host. The verifier tries every configured adapter and its supported audio modes. Each provider and audio combination must pass at least two distinct titles. At least two providers must qualify, with Sub and Dub coverage across the registry for every case (Boruto 92, Naruto 1, Demon Slayer 1 and Cowboy Bebop 2). A failed probe leaves the old file intact and blocks deployment. Review the date and coverage in `src/provider-status.json` before copying the staged source into place. The report contains no stream URLs, hostnames or headers.

Keep a private backup of the previous service directory and environment. For updates, run `systemctl restart skianime-source.service` and verify loopback and public health. Run `node scripts/verify-pairing.mjs` and `node scripts/verify-streams.mjs` with `SOURCE_PROXY_TOKEN` set. Both scripts default to `https://api.banime.top`. For staging set `SOURCE_CHECK_BASE` to the local loopback origin. The pairing script checks approval, device roles and one-time encrypted delivery with synthetic accounts. The stream script uses ffprobe on direct and relayed media for each advertised audio mode and reports codecs and timing. Inspect both routes. If health, pairing or playback fails, restore the previous directory and environment and restart the service.
