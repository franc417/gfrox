# Checks the on-screen flag with the settings entry, and the app updating itself. Results land in shots/.
set -x
mkdir -p shots
SDK=$ANDROID_HOME
IMG="system-images;android-34;google_apis;x86_64"
yes | $SDK/cmdline-tools/latest/bin/sdkmanager --licenses >/dev/null
$SDK/cmdline-tools/latest/bin/sdkmanager "$IMG" emulator platform-tools >/dev/null
# A newer build to update to, built while the emulator boots.
(sed -i 's/versionCode = 100000/versionCode = 100001/' app/build.gradle.kts && gradle assembleRelease --no-daemon -q &&
  mkdir -p serve && cp app/build/outputs/apk/release/app-release.apk serve/mpesa-report-100001.apk) > build2.log 2>&1 &
BUILD=$!
export ANDROID_AVD_HOME=$HOME/.android/avd; mkdir -p $ANDROID_AVD_HOME
echo no | $SDK/cmdline-tools/latest/bin/avdmanager create avd -n t -k "$IMG" -d pixel_6 --force
$SDK/emulator/emulator -avd t -no-window -no-audio -no-boot-anim -no-snapshot -gpu swiftshader_indirect > emulator.log 2>&1 &
export PATH=$SDK/platform-tools:$PATH
timeout 300 adb wait-for-device
for i in $(seq 100); do [ "$(adb shell getprop sys.boot_completed | tr -d '\r')" = 1 ] && break; sleep 3; done
adb root; sleep 5; adb wait-for-device
# Not Kenyan time on purpose: message times must still be read as Kenyan.
adb shell setprop persist.sys.timezone Europe/London
for s in window_animation_scale transition_animation_scale animator_duration_scale; do adb shell settings put global $s 0; done
sleep 20
APP=com.gfrox.mpesa

report() {
  adb logcat -d -v time -s gfrox:I fakeussd:I cover:I AndroidRuntime:E > shots/log.txt
  adb logcat -d -b crash > shots/crash.txt
  for f in return flows update missing; do
    [ -f shots/$f.txt ] && echo "::notice title=$f::$(tr -d '\r' < shots/$f.txt | sed 's/%/%25/g' | awk '{printf "%s%%0A", $0}')"
  done
  [ -s shots/crash.txt ] && echo "::error title=crash::$(grep -E 'FATAL|Exception|at com.gfrox|Caused' shots/crash.txt | head -30 | sed 's/%/%25/g' | awk '{printf "%s%%0A",$0}')"
  true
}
trap report EXIT

perms() { for p in READ_SMS RECEIVE_SMS POST_NOTIFICATIONS CALL_PHONE; do adb shell pm grant $APP android.permission.$p; done; }
service() { adb shell settings put secure enabled_accessibility_services $APP/$APP.UssdService; adb shell settings put secure accessibility_enabled 1; }
shot() { sleep ${2:-1}; adb exec-out screencap -p > shots/$1.png; }
dump() { rm -f u.xml; adb shell rm -f /sdcard/u.xml; adb shell uiautomator dump /sdcard/u.xml >/dev/null 2>&1; adb pull /sdcard/u.xml u.xml >/dev/null 2>&1; }
# Dumping pauses accessibility services: never during a payment, and give ours a moment to come back.
clear() { adb logcat -b main,system -c; }   # keep the crash buffer for the whole run
tap() {
  for try in 1 2 3; do
    dump
    if p=$(python3 ci/tap.py u.xml "$1" $2); then sleep 2; adb shell input tap $p; sleep 1; return 0; fi
    sleep 2
  done
  echo "not found: $1" >> shots/missing.txt
}
kb() { adb shell dumpsys input_method | grep -q mInputShown=true && adb shell input keyevent BACK; sleep 1; }
field() { tap "$1"; adb shell input text "$2"; sleep 1; kb; }
logs() { adb logcat -d -v raw -s gfrox:I fakeussd:I cover:I; }
waitfor() { for i in $(seq ${3:-45}); do logs | grep -qE "$1" && return 0; sleep 1; done; echo "$2: never saw '$1'" >> shots/missing.txt; return 1; }
pick() {
  p=$(adb logcat -d -v raw -s cover:I | grep "^$1 " | tail -1 | awk '{print $2, $3}')
  if [ -n "$p" ]; then adb shell input tap $p; else echo "no button: $1" >> shots/missing.txt; fi
  sleep 1
}
flow() { echo "$1: $(logs | grep -E '^ussd |=|^state (result|warn|choose)' | sed 's/^ussd //' | tr '\n' ';' | cut -c1-1200)" >> shots/flows.txt; }
resumed() { adb shell dumpsys activity activities | grep -m1 -oE 'ResumedActivity.*' | grep -oE '[a-z.]+/[A-Za-z.]+'; }
app() { adb shell am start -n $APP/.MainActivity >/dev/null; sleep 4; }
fake() { adb shell settings put global fake_ussd $1; }
# Pay tab, one button, the PIN, the closing message.
pay() {
  tap Pay bottom; clear; tap "$1" mid
  waitfor "ussd left to you" "$2" && { shot "$2-pin" 1; adb shell input text 1234; waitfor "state result" "$2" 30; }
}
done_() { flow "$1"; pick done; sleep 1; }

ver() { adb shell dumpsys package $APP | grep -m1 -oE 'versionCode=[0-9]+' | cut -d= -f2; }
# Installed with itself as installer, as it is after its first self-update.
adb install -r -i $APP v1.apk; perms; service; fake normal

# Open from the accessibility page's Settings entry, come back, then fail a payment and go home.
app
adb shell am start -a android.settings.ACCESSIBILITY_SETTINGS >/dev/null; sleep 3
tap "M-PESA Report payments"; tap "Settings"; sleep 3
echo "settings entry opens: $(resumed)" >> shots/return.txt
app
echo "copies of the app screen: $(adb shell dumpsys activity activities | grep -oE 'ActivityRecord\{[0-9a-f]+ u0 com.gfrox.mpesa/.MainActivity' | sort -u | wc -l)" >> shots/return.txt
fake connection
tap Pay bottom; field "07XX XXX XXX" 0722000000; tap "500" mid; clear; tap "Send KSh 500" mid
waitfor "state result" visibility; pick home; sleep 8
echo "after go home: $(logs | grep 'sweep visible' | tail -2 | sed 's/.*sweep //' | tr '\n' ' ')" >> shots/return.txt
shot V1-after-home 1
fake normal
pay "Send KSh 500" send-after; done_ send-after

# Self-update: a newer build is published while the app is closed and the phone offline.
wait $BUILD; tail -3 build2.log
printf '{"build":100001,"file":"mpesa-report-100001.apk","size":%s,"sha256":"%s"}' \
  "$(stat -c%s serve/mpesa-report-100001.apk)" "$(sha256sum serve/mpesa-report-100001.apk | cut -c1-64)" > serve/version.json
(cd serve && nohup python3 -m http.server 8000 > ../server.log 2>&1 &)
adb shell appops set $APP REQUEST_INSTALL_PACKAGES allow
adb shell am force-stop $APP
adb shell cmd connectivity airplane-mode enable; sleep 5
clear; app; adb shell input keyevent HOME; sleep 5
echo "offline, app closed: version $(ver)" >> shots/update.txt
adb shell cmd connectivity airplane-mode disable
start=$(date +%s)
for i in $(seq 48); do [ "$(ver)" = 100001 ] && break; sleep 5; done
echo "back online: version $(ver) after $(( $(date +%s) - start ))s, with the app never opened" >> shots/update.txt
sleep 5
echo "notifications: $(adb shell dumpsys notification --noredact | grep -A40 "pkg=$APP" | grep -oE 'android\.(title|text)=String \([^)]*\)' | head -4 | tr '\n' ' ')" >> shots/update.txt
echo "server: $(grep -oE '"GET [^"]*" [0-9]+' server.log | tr '\n' ' ')" >> shots/update.txt
adb logcat -d -v time | grep -iE "gfrox|PackageInstaller|DownloadManager" | tail -60 > shots/update-log.txt
app; shot U1-after-update 3
true
