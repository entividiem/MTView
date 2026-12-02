# iView – iTunes viewer for Android 2.3+

Search the iTunes Store, browse results, open a song and play its 30-second preview.

- Package: `com.ntvdm.iview`
- minSdk 9, compileSdk 26, targetSdk 28
- Android Studio 2.3.3 / Android Gradle plugin 2.3.3 / Gradle 3.3
- No libraries: `HttpURLConnection`, `org.json`, `MediaPlayer`, `AsyncTask`

## Open it

File > Open > select this folder. Android Studio downloads Gradle 3.3 from
`gradle-wrapper.properties`. If the SDK Manager asks for platform 26 or build-tools,
install them, or change `buildToolsVersion` in `app/build.gradle` to one you have.

## Structure

| File | Job |
|------|-----|
| `MainActivity` | search bar, result list |
| `PlayerActivity` | album art, song info, preview player (play/pause, seek bar) |
| `ITunesApi` | `https://itunes.apple.com/search?term=...&media=music&entity=song` and JSON parsing |
| `Http` | `HttpURLConnection` helpers (bytes, string, download to file) |
| `ImageLoader` | background artwork download with a small LRU cache |
| `TrackAdapter`, `Track` | list rows and the song model |

## Notes

- The preview is downloaded to the cache dir and played from the local file, because the
  MediaPlayer on Android 2.3 cannot stream https itself.
- Preview files are usually AAC (`.m4a`), not mp3; every Android version from 2.3 plays that.
- Apple allows roughly 20 search requests per minute per IP.
- Artwork and preview URLs are forced to https (`HttpURLConnection` does not follow
  http -> https redirects).

## MTView upstream compatibility

The YouTube backend and legacy playback work draw on [notPipe](https://github.com/gohoski/notPipe).
MTView 1.8 adapts the MPEG-4 Visual and H.263 conversion endpoints, yt2009 playback
fallback, TypeType metadata and downloader support, and the cache and server-list controls.
Guest playback continues to use MTView's existing audio player and playlists.
