# Eporner — CloudStream 3 extension

Single-provider NSFW extension. Verified against live markup:

- Video ids are `/video-<alphanumeric-id>/<slug>/` and `/hd-porn/<id>/<slug>/`.
- Playback resolves, in order: `/dload/` per-quality MP4s → `ld+json` `contentUrl`
  (gvideo direct) → `hash` + `/xhr/video/` ladder → raw media URL sweep.
- Listing cards are `div.mb[data-id]`; pagination is path based (`/tag/x/2/`).
- Pornstar and category pages open as series, so browsing drills down to episodes.

## Local build

```bash
gradle wrapper --gradle-version 8.6
./gradlew make          # -> build/cs/Eporner.cs