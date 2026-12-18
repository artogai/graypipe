# GrayPipe

GrayPipe is a minimal YouTube client for Android that requires no sign-in.
Paste a YouTube video link and tap **Play video**, or share the link to GrayPipe from another app. Use the standard Media3 controls to pause and seek. Back returns to the link field. Playback requires internet access.

This prototype targets public videos on demand. It ignores link timestamps and playlists. Video quality is automatic with a 1080p preference. If both profiles fail, **Retry** starts a new attempt from the saved position.

See [Architecture](architecture.md) for the current milestone, playback flow and testing strategy.

## Modules

- `:core` defines the application's models and interfaces.
- `:youtube` houses the YouTube integration and depends on `:core`.
- `:app` contains the Android app built with Jetpack Compose.

## Run tests on Linux

With JDK 25 installed, run the JVM tests without the Android SDK or an emulator.
The first Gradle run requires internet access to download dependencies.

```sh
./gradlew -PjvmOnly test
```

The default tests run without contacting YouTube. To check a public video against YouTube explicitly, run the following task. It checks 16 KiB from each direct track, also tests HLS playlists and segment reads with a simulated primary failure. The live tests use real YouTube traffic and do not decode the streams.

```sh
./gradlew -PjvmOnly :youtube:liveTest
```

## Build the Android app

Install Android SDK Platform 37.2 and Android SDK Build Tools 37.0.0.
Set `ANDROID_HOME` to the SDK directory, then run the debug build.

```sh
./gradlew :app:assembleDebug
```

Gradle writes the APK to `app/build/outputs/apk/debug/app-debug.apk`.
