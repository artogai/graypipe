# GrayPipe — notes for agents

GrayPipe is a small YouTube client for Android without sign-in. Kotlin, Compose, Media3, Room, InnerTubeX.

## Before you start

Read [docs/architecture.md](docs/architecture.md) and the documents it links for your task. They describe how the app works, the decisions already made and the known pitfalls. Look there first, then in the code. Do not reopen a settled decision without new evidence.

## Documentation

- [README.md](README.md) is a short overview for people: focus, features, planned and not planned work, install. Keep details out of it.
- [docs/](docs/) is the full description: architecture, playback, discovery, development, backlog.
- When you change behavior, a decision or a module boundary, update the matching document in the same commit. Describe the current state, not the history.
- Record a new decision with its reason under "Settled decisions" in `docs/architecture.md`. Record a new pitfall next to the code it concerns and add a line under "Known pitfalls".
- New work goes to [docs/backlog.md](docs/backlog.md) as a card. When it is done, move what matters into the relevant document and delete the card.
- Write in English, in short plain sentences.

## Build and test

Use the Gradle wrapper with JDK 25. The app also needs `ANDROID_HOME`. See [docs/development.md](docs/development.md) for details.

```sh
./gradlew -PjvmOnly test        # JVM tests, every change
./gradlew :app:assembleDebug    # app build
./gradlew uiTest                # Android UI tests on an emulator, for UI and player changes
```

- Start a fix with a failing test, then make it pass. Skip tests that only restate the implementation.
- Default tests never contact YouTube. Use offline fixtures and the shared offline catalog.
- Run live checks (`:youtube:liveTest`, `:youtube:diagnose`) only when needed and as few as possible, to avoid rate limits and blocks.
- Never log or commit signed URLs, cookies, tokens, request headers, video IDs or titles.
