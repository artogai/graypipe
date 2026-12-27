#!/usr/bin/env bash
set -euo pipefail
adb_bin="${ANDROID_HOME:?Set ANDROID_HOME}/platform-tools/adb"
serial="${ANDROID_SERIAL:-$("$adb_bin" devices | awk '$1 ~ /^emulator-[0-9]+$/ && $2 == "device" {print $1}')}"
[[ "$serial" =~ ^emulator-[0-9]+$ ]] || { echo "Select an emulator using ANDROID_SERIAL" >&2; exit 1; }
device() { "$adb_bin" -s "$serial" "$@"; }
package=io.github.artogai.graypipe.uitest
out=build/reports/uiTest
if [[ -n "${GRAYPIPE_UI_TEST:-}" && ! "$GRAYPIPE_UI_TEST" =~ ^[a-zA-Z0-9_]+$ ]]; then exit 2; fi
mkdir -p "$out"
for name in portrait.png landscape.png; do
    if [[ -f "$out/$name" ]]; then mv -f "$out/$name" "$out/previous-$name"; fi
done
device install -r build/outputs/apk/ui/app-ui.apk
device install -r build/outputs/apk/androidTest/ui/app-ui-androidTest.apk
# Only window and activity transitions. The app's own animations stay, as tests cover them.
for name in window_animation_scale transition_animation_scale; do device shell settings put global "$name" 0; done
device shell pm clear "$package" | grep -q Success
trap 'device shell am force-stop "$package"' EXIT
args=()
if [[ -n "${GRAYPIPE_UI_TEST:-}" ]]; then args=(-e class "io.github.artogai.graypipe.PlayerUiTest#$GRAYPIPE_UI_TEST"); fi
device shell am instrument -w "${args[@]}" "$package.test/androidx.test.runner.AndroidJUnitRunner" | tee "$out/results.txt"
for name in portrait.png landscape.png; do
    if device shell run-as "$package" test -f "files/$name"; then
        device exec-out run-as "$package" cat "files/$name" >"$out/$name"
    fi
done
grep -Eq '^OK \([1-9][0-9]* tests?\)' "$out/results.txt"
