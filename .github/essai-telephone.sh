#!/usr/bin/env bash
# "Tableau de bord moto" (modified version of OpenCfMoto): tries the app on a virtual phone (Android 15) with a fake
# bike at the other end. Does the optimised version install and open? Does the link hold when the bike is parked?
# Run by .github/workflows/apk-test.yml, after the builds. Everything ends up in the log, pictures included (base64).
set -uo pipefail

ID=app.tableaudebordmoto.provisoire
APK=app/build/outputs/apk
IMAGE="system-images;android-35;google_apis;x86_64"
TOOLS="$ANDROID_HOME/cmdline-tools/latest/bin"
export ANDROID_USER_HOME="$HOME/.android" ANDROID_AVD_HOME="$HOME/.android/avd"
export PATH="$ANDROID_HOME/platform-tools:$ANDROID_HOME/emulator:$PATH"
mkdir -p "$ANDROID_AVD_HOME"

titre() { echo; echo "======== $*"; }

# A file in the log, between two marks: the build page has no place to look at a picture.
joindre() { # name, file
  if [ -s "$2" ]; then
    echo "<<<<<<<< $1 ($(wc -c < "$2") octets)"
    base64 -w 1000 "$2"
    echo ">>>>>>>> $1"
  else
    echo "$1 : rien"
  fi
}

capture() { # name
  adb exec-out screencap -p > "$1.png"
  if convert "$1.png" -resize 540x -quality 78 "$1.jpg" 2> /dev/null; then joindre "$1.jpg" "$1.jpg"; else joindre "$1.png" "$1.png"; fi
}

titre "Téléphone virtuel"
"$TOOLS/sdkmanager" --install emulator platform-tools "$IMAGE" < /dev/null | tail -3
echo no | "$TOOLS/avdmanager" create avd --name essai --package "$IMAGE" --device pixel_6 --force | tail -2
emulator -avd essai -no-window -no-audio -no-boot-anim -no-snapshot -gpu swiftshader_indirect \
  -camera-back none -camera-front none -memory 4096 -cores 4 > emulateur.log 2>&1 &
TELEPHONE=$!
trap 'adb emu kill > /dev/null 2>&1; kill "$TELEPHONE" 2> /dev/null' EXIT

pret=non
for _ in $(seq 1 200); do
  if [ "$(adb shell getprop sys.boot_completed 2> /dev/null | tr -d '\r')" = 1 ]; then pret=oui; break; fi
  kill -0 "$TELEPHONE" 2> /dev/null || break
  sleep 3
done
if [ "$pret" = non ]; then echo "Le téléphone virtuel n'a pas démarré"; tail -60 emulateur.log; exit 1; fi
adb shell getprop ro.build.version.release | sed 's/^/Android /'
adb shell dumpsys package com.google.android.webview | grep -m1 versionName | sed 's/^ */WebView /'
adb shell svc power stayon true
adb shell wm dismiss-keyguard
sleep 15

titre "Version optimisée : installation et premier lancement"
adb install "$APK/release/app-release.apk" || exit 1
adb logcat -c
adb shell monkey -p "$ID" -c android.intent.category.LAUNCHER 1 > /dev/null 2>&1
sleep 25
if [ -n "$(adb shell pidof "$ID")" ]; then echo "L'appli est ouverte"; else echo "L'APPLI S'EST ARRÊTÉE"; adb logcat -d -b crash | tail -60; exit 1; fi
capture telephone-premier-lancement

titre "La liaison avec une moto à l'arrêt"
adb install -r -t -g "$APK/debug/app-debug.apk" || exit 1
adb install -r -t -g "$APK/androidTest/debug/app-debug-androidTest.apk" || exit 1
adb logcat -G 16M
adb logcat -c
adb shell am instrument -w -e class dev.zanderp.opencfmoto.TdbLinkTest \
  "$ID.test/androidx.test.runner.AndroidJUnitRunner" | tee resultat.txt
titre "Journal de l'essai"
adb logcat -d -v time -s TdbLink:I AndroidRuntime:E | cut -c1-420
capture telephone-fin
adb exec-out run-as "$ID" cat files/bike.h264 > moto.h264
joindre moto.h264 moto.h264

titre "Résultat"
if grep -q "^OK (" resultat.txt; then echo "L'essai est passé"; else echo "L'essai n'est pas passé"; exit 1; fi
