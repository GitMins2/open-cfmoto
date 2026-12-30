#!/usr/bin/env bash
# "Tableau de bord moto" (modified version of OpenCfMoto): tries the app on a virtual phone with a fake bike at the
# other end. Does the optimised version install and open? Does the link hold when the bike is parked?
# Run by .github/workflows/apk-test.yml after the build: essai-telephone.sh <Android API level>. Everything ends up in
# the log, pictures included (base64).
set -uo pipefail

API=${1:-35}
ID=app.tableaudebordmoto.provisoire
APK=app/build/outputs/apk
IMAGE="system-images;android-$API;google_apis;x86_64"
TOOLS="$ANDROID_HOME/cmdline-tools/latest/bin"
export ANDROID_USER_HOME="$HOME/.android" ANDROID_AVD_HOME="$HOME/.android/avd"
export PATH="$ANDROID_HOME/platform-tools:$ANDROID_HOME/emulator:$PATH"
mkdir -p "$ANDROID_AVD_HOME"
TELEPHONE=

titre() { echo; echo "======== $*"; }

# When the virtual phone falls, adb waits for it for ever: every call has a limit, 90 s or LIMITE.
adb() { timeout "${LIMITE:-90}" "$ANDROID_HOME/platform-tools/adb" "$@"; }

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
  if python3 -c 'import sys; from PIL import Image; i = Image.open(sys.argv[1]).convert("RGB"); i.resize((540, round(i.height * 540 / i.width)), Image.LANCZOS).save(sys.argv[2], quality=80)' "$1.png" "$1.jpg" 2> /dev/null; then
    joindre "$1.jpg" "$1.jpg"
  else
    joindre "$1.png" "$1.png"
  fi
}

toucher() { # text on the screen
  local ou
  # Twice: a web page only describes itself once it has been asked.
  adb shell uiautomator dump /sdcard/ecran.xml > /dev/null 2>&1
  sleep 2
  adb shell uiautomator dump /sdcard/ecran.xml > /dev/null 2>&1
  ou=$(adb exec-out cat /sdcard/ecran.xml 2> /dev/null | python3 -c '
import html, re, sys
for n in re.findall(r"<node [^>]*>", sys.stdin.read()):
    a = dict(re.findall(r"([\w-]+)=\"([^\"]*)\"", n))
    if html.unescape(a.get("text") or a.get("content-desc") or "").strip() == sys.argv[1]:
        x, y, z, t = map(int, re.findall(r"\d+", a["bounds"]))
        print((x + z) // 2, (y + t) // 2)
        break' "$1")
  if [ -n "$ou" ]; then adb shell input tap $ou; echo "touché : $1"; else echo "pas à l'écran : $1"; fi
  sleep 4
}

vivant() { [ -n "$TELEPHONE" ] && kill -0 "$TELEPHONE" 2> /dev/null && [ "$(LIMITE=20 adb get-state 2> /dev/null | tr -d '\r')" = device ] && [ "$(LIMITE=20 adb shell echo la 2> /dev/null | tr -d '\r')" = la ]; }

constat() { # what happened, when the virtual phone itself dies
  titre "Le téléphone virtuel est tombé"
  free -m
  sudo dmesg 2> /dev/null | grep -i -E "out of memory|oom|killed process|segfault|qemu" | tail -8
  echo "---- mémoire au fil du temps"; tail -12 memoire.txt 2> /dev/null
  echo "---- fin de son journal"; tail -40 emulateur.log | cut -c1-300
}

arreter() {
  [ -n "$TELEPHONE" ] || return 0
  LIMITE=20 adb emu kill > /dev/null 2>&1
  sleep 3
  kill -9 "$TELEPHONE" 2> /dev/null
  wait "$TELEPHONE" 2> /dev/null
  LIMITE=20 adb kill-server > /dev/null 2>&1
  TELEPHONE=
}
trap arreter EXIT

demarrer() { # graphics mode
  titre "Téléphone virtuel, Android API $API, dessin : $1"
  echo no | "$TOOLS/avdmanager" create avd --name essai --package "$IMAGE" --device pixel_6 --force > /dev/null 2>&1
  emulator -avd essai -no-window -no-audio -no-boot-anim -no-snapshot -no-metrics -gpu "$1" \
    -camera-back none -camera-front none -memory 3584 -cores 4 > emulateur.log 2>&1 &
  TELEPHONE=$!
  (while kill -0 "$TELEPHONE" 2> /dev/null; do
    echo "$(date +%T) utilisée $(free -m | awk '/^Mem/{print $3 " sur " $2}') Mo, téléphone $(ps -o rss= -p "$TELEPHONE" | awk '{print int($1/1024)}') Mo"
    sleep 10
  done) > memoire.txt &
  for _ in $(seq 1 150); do
    if [ "$(LIMITE=10 adb shell getprop sys.boot_completed 2> /dev/null | tr -d '\r')" = 1 ]; then
      echo "Android $(adb shell getprop ro.build.version.release | tr -d '\r'), $(adb shell getprop ro.product.cpu.abilist | tr -d '\r')"
      adb shell dumpsys package com.google.android.webview > webview.txt 2>&1
      grep -m1 versionName webview.txt | sed 's/^ */WebView /'
      adb shell svc power stayon true
      adb shell wm dismiss-keyguard
      adb logcat -G 16M
      sleep 15
      return 0
    fi
    kill -0 "$TELEPHONE" 2> /dev/null || break
    sleep 3
  done
  constat
  return 1
}

echo "Installation du téléphone virtuel"
"$TOOLS/sdkmanager" --install emulator platform-tools "$IMAGE" < /dev/null > sdk.txt 2>&1 || { grep -v "%" sdk.txt | tail -20; exit 1; }
emulator -version 2> /dev/null | head -1
python3 -m pip install --quiet --break-system-packages pillow > /dev/null 2>&1 || true

essai() { # graphics mode -> 0 passed, 1 not passed, 2 the virtual phone died
  local nom
  demarrer "$1" || return 2

  titre "Version optimisée : installation et premier lancement"
  LIMITE=240 adb install "$APK/release/app-release.apk" || { vivant && return 1; constat; return 2; }
  adb shell cmd locale set-app-locales "$ID" --user 0 --locales fr-FR > /dev/null 2>&1
  adb logcat -c
  adb shell monkey -p "$ID" -c android.intent.category.LAUNCHER 1 > /dev/null 2>&1
  sleep 25
  vivant || { constat; return 2; }
  if [ -n "$(adb shell pidof "$ID")" ]; then echo "L'appli est ouverte"; else
    vivant || { constat; return 2; }
    echo "L'APPLI S'EST ARRÊTÉE"
    adb logcat -d -b crash | tail -60
    return 1
  fi
  capture "premier-lancement-$API"
  toucher Commencer
  capture "choix-moto-$API"
  toucher Continuer
  toucher Terminer
  toucher Allow
  toucher "While using the app"
  capture "accueil-$API"
  toucher Carte
  toucher "While using the app"
  sleep 6
  capture "carte-$API"

  titre "La liaison avec une moto à l'arrêt"
  for nom in debug/app-debug androidTest/debug/app-debug-androidTest; do
    LIMITE=240 adb install -r -t -g "$APK/$nom.apk" || { vivant && return 1; constat; return 2; }
  done
  adb logcat -c
  "$ANDROID_HOME/platform-tools/adb" logcat -v time > journal.txt 2>&1 &
  local journal=$! bilan=0
  for nom in parkedDashboardKeepsTheLink lockedPhoneKeepsTheLink withoutThePulseTheLinkDrops; do
    LIMITE=600 adb shell am instrument -w -e class "dev.zanderp.opencfmoto.TdbLinkTest#$nom" \
      "$ID.test/androidx.test.runner.AndroidJUnitRunner" > "$nom.txt" 2>&1
    vivant || { bilan=2; break; }
    if grep -q "^OK (" "$nom.txt"; then echo "$nom : réussi"; else echo "$nom : RATÉ"; cut -c1-400 "$nom.txt" | head -30; bilan=1; fi
    [ "$nom" = parkedDashboardKeepsTheLink ] && capture "liaison-$API"
  done
  kill "$journal" 2> /dev/null
  titre "Journal de l'essai"
  grep -E "TdbLink|AndroidRuntime|FATAL EXCEPTION|F/DEBUG|lowmemorykiller|lmkd" journal.txt | cut -c1-420 | tail -420
  [ "$bilan" = 2 ] && { constat; return 2; }
  adb exec-out run-as "$ID" cat files/bike.h264 > moto.h264
  joindre "moto-$API.h264" moto.h264
  return "$bilan"
}

# swiftshader falls when a page is drawn or when the video encoder reads the picture ("bad color buffer handle").
for dessin in lavapipe lavapipe swiftshader_indirect; do
  essai "$dessin"
  resultat=$?
  [ "$resultat" = 2 ] || break
  arreter
done

titre "Résultat"
case "$resultat" in
  0) echo "L'essai est passé" ;;
  1) echo "L'essai n'est pas passé" ;;
  *) echo "Le téléphone virtuel n'a jamais tenu : essai impossible" ;;
esac
exit "$resultat"
