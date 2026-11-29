# SonosTube — YouTube Music on Sonos, controlled from Android

Native Android app (Kotlin, Jetpack Compose, Material 3) that searches the YouTube Music catalog and
makes your **Sonos One** (or any Sonos S1/S2 player) play it, with full playback, queue, volume and
grouping control from the phone.

## Feasibility analysis (why it works this way)

| Option investigated | Result |
|---|---|
| YouTube Music app "Cast" to Sonos | ❌ Sonos players have no Google Cast receiver; YouTube Music never added Sonos casting (Google Play Music had it). |
| Public YouTube Music streaming API | ❌ Does not exist. Extracting streams (yt-dlp style) would bypass YouTube's access controls — not done. |
| Phone plays audio and "pretends" | ❌ Explicitly excluded. |
| Sonos Music Services API (SMAPI) as a new service | ❌ Requires becoming a Sonos content partner *and* licensed access to the YouTube catalog. |
| **Sonos' official YouTube Music integration (service id 284) + Sonos local control API** | ✅ **Chosen.** The user links YouTube Music once in the official Sonos app. This app then tells the speaker which YouTube Music tracks to queue; **the speaker streams them from Google with the user's own authorised account.** |

Catalog search uses the **official YouTube Data API v3** (YouTube video IDs are the same IDs YouTube Music uses).

## Architecture (MVVM)

```
ui/            Compose screens (Home, Search, Library, Speakers, Player, Collection) + MainViewModel
data/          SonosRepository (single source of truth: discovery, selection, polling, commands)
               SecureStore (Android Keystore AES-256-GCM), AppPrefs
sonos/         SsdpDiscovery (UPnP M-SEARCH, multicast lock)
               SoapClient (UPnP SOAP over http://<ip>:1400)
               SonosClient (ZoneGroupTopology, AVTransport, RenderingControl,
                            GroupRenderingControl, ContentDirectory)
               YouTubeMusicOnSonos (sid=284 URIs + DIDL metadata, account serial detection)
youtube/       YouTubeApi (Data API v3: search, trending music, playlist items, artist tracks)
playback/      SonosControlService (foreground service, framework MediaSession with
               remote VolumeProvider → notification, lock screen, headset buttons, volume keys)
```

Key flows:
- **Discovery**: SSDP multicast → any player's `GetZoneGroupState` → full household topology (rooms, groups,
  coordinator) → `device_description.xml` for model names. Last speaker is remembered (UUID + IP fallback when
  routers block multicast). Wi-Fi loss/return is watched with `ConnectivityManager.NetworkCallback`.
- **Play**: `RemoveAllTracksFromQueue` → `AddURIToQueue(x-sonos-http:track%3a<videoId>?sid=284&flags=8224&sn=<serial>)`
  → `SetAVTransportURI(x-rincon-queue:<coordinator>#0)` → `Play`, then the rest of the list is appended.
- **Account detection**: `/status/accounts` on the speaker (service type 72711), else a YouTube Music item in
  Sonos Favorites.
- **State**: coordinator polled every second (position, transport state, play mode, volume, queue on track change).
  After 3 failures the app re-discovers and reconnects.

## Setup

1. **Sonos app** (official): Settings → Services & Voice → Add a service → **YouTube Music** → sign in.
   On-demand playback on Sonos requires **YouTube Music Premium** (Sonos/Google rule). Optional but helpful:
   save one YouTube Music song as a Sonos Favorite (used for account detection on newer firmware).
2. **YouTube Data API key** (free): console.cloud.google.com → new project → *APIs & Services → Library* →
   enable **YouTube Data API v3** → *Credentials → Create credentials → API key*. Recommended: under *API restrictions*
   select only *YouTube Data API v3*; leave *Application restrictions* on **None** (an Android-app restriction breaks search).
   Paste it in the app: **Library → Settings → Add key**. It is stored encrypted (Android Keystore).
   Default quota is 10,000 units/day ≈ 100 searches/day (search = 100 units).
3. Phone and Sonos on the **same Wi-Fi** (not a guest/isolated network).

## Build

GitHub Actions (`.github/workflows/build.yml`) builds on every push to `main` and publishes
`SonosTube-debug.apk` and `SonosTube-release.apk` as a GitHub Release (`build-N`) and as a workflow artifact.

Release signing uses these repository secrets (never committed):
`SIGNING_KEYSTORE_BASE64`, `SIGNING_STORE_PASSWORD`, `SIGNING_KEY_ALIAS`, `SIGNING_KEY_PASSWORD`.
Without them, CI signs the release with a throwaway key (installable, but later updates won't install over it).

Local build: Android Studio (Ladybug or newer, JDK 17) → open folder → Run. Or
`./gradlew assembleDebug assembleRelease` (create `keystore.properties` with `storeFile`, `storePassword`,
`keyAlias`, `keyPassword` for a signed release).

## Install on the phone

Open the GitHub Release page on the phone → download `SonosTube-release.apk` → allow "Install unknown apps"
for your browser when asked → Install. Android 10+.

## Permissions

Internet; network/Wi-Fi state; `CHANGE_WIFI_MULTICAST_STATE` (SSDP); notifications (playback controls);
foreground service (media playback). `ACCESS_LOCAL_NETWORK` is declared for Android 17 (only enforced for apps
targeting SDK 37; this app targets 35). Cleartext HTTP is allowed only because the Sonos control API is plain
HTTP on the LAN; all internet traffic is HTTPS.

## Verified limitation (from a real Sonos S2 system, Nov 2026)

Diagnostics from a real household showed the YouTube Music item Sonos plays looks like
`x-sonos-http:ALkSOiGB…KMcXGNdXG.mp4?sid=284&flags=8&sn=9`: the ID is an **opaque token issued by
Google's YouTube Music service for Sonos**, not a YouTube video ID, and it cannot be derived from one.
Only the official Sonos app (holding the household's service credentials) can obtain these IDs.
Therefore **no third-party app can make Sonos play an arbitrary YouTube Music search result** without
extracting Sonos' private credentials, which SonosTube does not do.

What SonosTube does instead: plays/queues any YouTube Music song, album or playlist saved as a **Sonos Favorite**
(plus full transport, volume, grouping, queue control); search results hand off to the Sonos app (name copied
to clipboard) so you can ♥ them once, after which they play from SonosTube.

## Limitations (honest list)

- Requires YouTube Music linked in the Sonos app (and Premium for on-demand tracks). The app cannot link it for you:
  that OAuth flow belongs to Sonos/Google.
- The `sid=284` track URI format is the one Sonos uses for its YouTube Music service; it is not a published
  contract and Sonos/Google could change it. If a title doesn't start, the app shows a message; saving that title
  as a Sonos Favorite from the Sonos app always works and appears in **Library**.
- With several YouTube Music accounts linked on one household, Sonos S2 plays through the first linked account.
- Your personal YouTube Music library (likes, uploads, private playlists) isn't readable through the Data API key;
  use Sonos Favorites/Playlists (shown in Library) or public playlist search. Adding Google sign-in (OAuth) for
  "My playlists" is possible later but needs an OAuth client registered with your signing certificate.
- Playlist/artist play-all queues up to 50 tracks (one API page).
- Sonos's newer cloud Control API isn't used (it needs a Sonos developer integration + cloud OAuth and does not
  expose YouTube Music queueing); the local UPnP API is what Sonos' own and third-party controllers use on the LAN.
- Not tested on real hardware by the author of this code — see TESTING.md.
