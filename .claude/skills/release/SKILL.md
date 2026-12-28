---
name: release
description: Build, tag and publish a signed GrayPipe release on GitHub with the APK and short release notes. Use only when the user runs /release.
argument-hint: "[version, e.g. 0.2.0]"
disable-model-invocation: true
---

# Release GrayPipe

Publish one version: bump the version, build and check the signed APK, write short notes, tag, push and create the GitHub release. Read `docs/development.md` (Build and install) first.

Talk to the user in their language. Keep the notes in English, like the repository.

## Rules

- Ask once, at the review in step 5: the version, the notes and the checks together. One yes covers everything outward: the version commit, the push of the commit and tag, and the GitHub release.
- Never print, log or commit the signing password or the properties file. Never commit `*.jks`.
- No AI attribution in commits, tags or release notes.
- Do not install on the user's phone unless they ask. If they do, use `adb install -r` (keeps data). Never clear app data.
- Stop and report on any failure. Do not skip tests, force-push or move an existing tag.

## 1. Check the ground

Run from the repository root:

```sh
git status --short                 # must be empty
git rev-parse --abbrev-ref HEAD    # must be main
git fetch origin && git status -sb # must not be behind or ahead of origin/main
gh auth status                     # gh must be logged in
test -r "${GRAYPIPE_SIGNING:-$HOME/.config/graypipe/release.properties}"
git describe --tags --abbrev=0     # previous release tag; none before the first release
```

If `gh` is missing or not logged in, tell the user to install it in the dev container and run `! gh auth login`. Then stop.

## 2. Choose the version

- Versions are `MAJOR.MINOR.PATCH`, the tag is `v<version>`. The first release is `0.1.0`.
- Read `git log --no-merges <previous tag>..HEAD` and pick the bump from what changed for users:
  - new features or changed behavior: minor (`0.1.0` → `0.2.0`);
  - only fixes: patch (`0.2.0` → `0.2.1`);
  - major stays `0` until the user decides otherwise.
- Keep a one-line reason for the review. A version given as the argument wins; mention it in the review if it does not match the changes.
- Set `versionName` to the version and raise `versionCode` by one in `app/build.gradle.kts`. Android refuses an update with a lower or equal code. The first release keeps `versionCode = 1`.

## 3. Test and build

```sh
export JAVA_HOME="$HOME/.local/share/jdks/temurin-25.0.5.1" ANDROID_HOME="$HOME/Android/Sdk"
./gradlew -PjvmOnly test
./gradlew :app:assembleRelease
```

Run `./gradlew uiTest` too when an emulator is running (`ANDROID_SERIAL=emulator-5554`). If none runs, say so in the summary rather than skipping silently.

Check the signature. It must be the release key, not the debug key:

```sh
"$ANDROID_HOME/build-tools/37.0.0/apksigner" verify --print-certs app/build/outputs/apk/release/app-release.apk | grep SHA-256
```

Expected certificate SHA-256: `121cc69de17aba25b44d661b8946f56a80ec302c8241cfee5f0b40ca0ba5d77f`. On a mismatch, stop: the build fell back to the debug key and cannot update installed releases.

Copy the APK to the scratchpad as `graypipe-<version>.apk`. Pack `app/build/outputs/mapping/release/mapping.txt` of the same build as `mapping-<version>.zip` next to it. It is needed to read crash reports from the minified release.

## 4. Write the notes

Read `git log --no-merges <previous tag>..HEAD` (the whole history for the first release) and the docs the commits touched. Write `notes.md` in the scratchpad:

- At most about 10 bullets in total, under `### New` and `### Fixed`, plus `### Changed` only if needed. Leave out empty sections.
- One short plain sentence per bullet, from the user's point of view: what they can now do or what no longer goes wrong. No class names, commit hashes or internal terms.
- Merge related commits. Leave out docs, tests, refactoring and build changes unless they change what users get.
- For the first release, summarize the app's main features instead of listing commits.
- No video IDs, titles, URLs of videos, or anything personal.
- End with one install line: "Install `graypipe-<version>.apk`. It updates earlier releases and keeps your data. It needs a 64-bit ARM phone, like almost all current ones."

## 5. Review, then publish

Show everything in one message:
- the version, the bump and its reason;
- the notes, exactly as they will be published;
- the checks: JVM tests, UI tests or why they did not run, the signature result, the APK size.

Ask once whether to publish. The user may change the version or the notes. A changed version means updating `app/build.gradle.kts`, rebuilding and checking the signature again; show only what changed and ask again. On yes:

```sh
# Only when the version changed:
git add app/build.gradle.kts && git commit -m "Release <version>"
git tag -a v<version> -m "GrayPipe <version>"
git push origin main v<version>
gh release create v<version> "<scratchpad>/graypipe-<version>.apk" "<scratchpad>/mapping-<version>.zip" --title "GrayPipe <version>" --notes-file "<scratchpad>/notes.md"
```

Report the release URL that `gh` prints. If the push or `gh` fails after the tag was created locally, report the exact state (tag created, pushed or not) and do not delete or move the tag without asking.
