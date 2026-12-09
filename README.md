# GrabConvert for Android

Convert files and download video and audio from links, on your phone. Dark or light theme, accent colors, text size, and a share-to-app button for links.

## Get the app (about 10 minutes, no Android Studio needed)
1. Create a new repository on GitHub and upload everything in this folder (or `git push` it).
2. Open the **Actions** tab, choose **Build APK**, press **Run workflow**. (It also runs on every push.)
3. When it turns green, open the run and download **GrabConvert-apk** at the bottom. Unzip it to get `GrabConvert.apk`.
4. Copy the APK to your phone and open it. Android will ask you to allow installing from this source.
5. To publish a download link, push a tag such as `v1.0.0`. The APK is then attached to a GitHub Release.

Every build is signed with the same key (`app/grabconvert.jks`), so new versions install over old ones without uninstalling. Anyone with the repository can sign with this key, so keep the repo private if that matters to you.

## What it does
- **Convert:** images (PNG, JPG, WebP, PDF), text and Markdown to PDF, video to MP4, audio to M4A. MP3, FLAC, WAV, OGG, Opus, MKV, WebM and GIF are added when the download engine's FFmpeg is available (Settings shows whether it is).
- **Download:** video or audio from links at the best quality, with audio kbps choice, playlists and subtitles. Share a link from any app to open it here.
- **Tools:** trim video or audio, shrink video size.
- **Library:** progress, cancel, open and share. Files are saved to `Downloads/GrabConvert` (rename the folder in Settings).
- Runs in the background with a notification while jobs are active.

Needs Android 10 or newer.

## Not included on mobile
Word/Office conversions and PDF merging. English only for now.

## Build locally
Open the folder in Android Studio and press Run. Or install Gradle 8.10 and run `gradle assembleRelease`.

## Licenses
Downloads use yt-dlp through [youtubedl-android](https://github.com/yausername/youtubedl-android) (GPL-3.0). If you share the APK with others, share the source under the same license. Only download content you have the right to save.
