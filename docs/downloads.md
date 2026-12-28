# Downloads

Read [architecture](architecture.md) first.

## Behavior

- The player's **⋮** menu has **Download** for regular videos. Live broadcasts have no **⋮** menu.
- A popup offers two tabs. **Video** lists the qualities, always with sound. **Audio** lists the sound tracks by format and bitrate. Every row shows the size of the result. A swipe or a tap switches the tabs, and each keeps its choice.
- The quality from the **Auto quality limit** setting is chosen in advance, or the next lower one. For audio it is the best M4A.
- Files go to `Download/GrayPipe` and are named after the video. Android adds a number to a name that exists.
- A notification shows the progress and the speed of the last seconds, and has **Cancel**. When the file is saved, a tap opens it in another app.
- Android asks for the notification permission at a download until the viewer decides. A download runs without it too; then a toast tells how it ended.
- One download runs at a time and the others wait. Cancel stops the current one and the next one starts.
- Without a network a download waits as long as it takes and then continues from the same place. With a network that gives no data, for example while a router restarts, it tries again for five minutes. The notification says the same in both cases.
- Joining picture and sound at the end has its own percentage. A long video can take a while.
- Downloads go on while the app is hidden. They do not continue after Android ends the process.
- Android 8 and 9 have no **Download**, because saving there needs a storage permission.

Not supported: live broadcasts, whole playlists, subtitles, a choice of dub, a screen for downloaded videos.

## Formats

[parseDownloads](../youtube/src/main/kotlin/io/github/artogai/graypipe/youtube/Downloads.kt) reads the same VisionOS answer as the audio and subtitle menus, so the popup usually costs no request. Nothing is encoded again.

| Quality | Picture and sound | File |
| --- | --- | --- |
| Up to 1080p | H.264 and AAC, which play almost everywhere | `.mp4` |
| Above 1080p, Android 14 or later | AV1 and AAC | `.mp4` |
| Above 1080p otherwise | VP9 and Opus | `.webm` |
| Sound only | AAC | `.m4a` |
| Sound only | Opus | `.ogg` |

- YouTube has no H.264 above 1080p. Android's muxer writes AV1 into MP4 from Android 14 and never VP9.
- HDR, the volume-levelled `isDrc` copies of the sound and dubs are left out.

## How it works

- [DownloadQueue](../core/src/main/kotlin/io/github/artogai/graypipe/core/Downloads.kt) owns the order, progress and recovery. It loads each track in ranges of 1 MB.
- 403 and 410 mean that a link expired or was refused. The queue asks for new links and continues the same file. If the new file has another size, it starts over.
- Android tells when a network is back, but not when one works again. So the queue retries with pauses of up to 30 seconds and gives up after five minutes without a new part. Time without any network does not count.
- Five refused links in a row end the download.
- Range requests stay out of the extraction lock and the API call budget, so a download does not slow down opening a video.
- [Downloads](../app/src/main/kotlin/io/github/artogai/graypipe/Downloads.kt) reads the tracks with `MediaExtractorCompat` from Media3 and joins them with Android's `MediaMuxer` straight into a pending MediaStore file, which other apps see only when it is complete.
- **Pitfall:** the first sound samples can have a time below zero. The time -1 is therefore not the end of a track, and the muxer gets all times moved by the same amount.
- **Pitfall:** a closing popup stays on the screen for a moment and takes a second tap. It starts only one download.
- **Pitfall:** Android reuses the action of a notification with the same number. Numbers come from the file, so they do not repeat after a restart.
- **Pitfall:** Android's own `MediaExtractor` asks another process for every sample. A 34-minute video has about 150,000. Joining it took 22 seconds on the emulator and 8 with the reader from Media3. The time depends on the length of the video more than on its size.
- Unfinished tracks live in the cache folder. They are deleted after each download and at the start of the app. A download needs free space for twice its size.
- `DownloadService` is a dataSync foreground service. It holds a wake lock and releases it only while the phone has no network. Android 15 and later stop such services after six hours a day; then the download ends with a failure.
- Logs name the format, size and problem, never the video.
