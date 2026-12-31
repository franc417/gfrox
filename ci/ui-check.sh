# Checks the Fuliza-aware balance, the hide button, the Pay tabs and offers. Results land in shots/.
set -x
mkdir -p shots
SDK=$ANDROID_HOME
IMG="system-images;android-34;google_apis;x86_64"
yes | $SDK/cmdline-tools/latest/bin/sdkmanager --licenses >/dev/null
$SDK/cmdline-tools/latest/bin/sdkmanager "$IMG" emulator platform-tools >/dev/null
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
  for f in seed flows missing; do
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

adb install -r -i $APP v1.apk; perms; service; fake normal
python3 ci/seed.py 120 > seed.sql
adb push seed.sql /data/local/tmp/seed.sql >/dev/null
DB=$(adb shell find /data -name mmssms.db | head -1 | tr -d '\r')
ERR=$(adb shell "sqlite3 $DB < /data/local/tmp/seed.sql" 2>&1 | head -2 | tr -d '\r' | tr '\n' ' ')
echo "sqlite_error=${ERR:-none} rows=$(adb shell "sqlite3 $DB 'select count(*) from sms'" | tr -d '\r')" > shots/seed.txt

app; shot H1-home 4
tap "Hide balance"; shot H2-hidden 2
tap "Show balance"; shot H3-shown 2

tap Pay bottom; shot P1-send 1
field "07XX XXX XXX" 0722000000; tap "0" mid; adb shell input text 500; sleep 1; kb
shot P2-send-ready 1
pay "Send KSh 500" send; done_ send

tap Pay bottom; tap Airtime; shot P3-airtime 1
field "Leave empty for your line" 0733000000
tap Pay bottom; clear; tap "See all offers" mid
waitfor "state choose Data Bundles" offers-other && { shot O1-offers 1; pick opt-2; }
waitfor "state choose Pay with" offers-other 30 && pick opt-1
waitfor "ussd left to you" offers-other 30 && { adb shell input text 1234; waitfor "state result" offers-other 30; }
done_ offers-other
tap Pay bottom; tap "Clear Phone number"; kb; clear; tap "See all offers" mid
waitfor "state choose Safaricom" offers-own && { shot O2-offers-own 1; pick cancel; }
flow offers-own

app; tap Reports bottom; tap "Today"; shot C1-reports 2
true
