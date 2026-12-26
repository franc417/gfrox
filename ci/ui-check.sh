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
adb shell setprop persist.sys.timezone Africa/Nairobi
for s in window_animation_scale transition_animation_scale animator_duration_scale; do adb shell settings put global $s 0; done
sleep 20
APP=com.gfrox.mpesa
perms() { for p in READ_SMS RECEIVE_SMS POST_NOTIFICATIONS CALL_PHONE; do adb shell pm grant $APP android.permission.$p; done; }
service() { adb shell settings put secure enabled_accessibility_services $APP/$APP.UssdService; adb shell settings put secure accessibility_enabled 1; }
shot() { sleep ${2:-2}; adb exec-out screencap -p > shots/$1.png; }
dump() { rm -f u.xml; adb shell rm -f /sdcard/u.xml; adb shell uiautomator dump /sdcard/u.xml >/dev/null 2>&1; adb pull /sdcard/u.xml u.xml >/dev/null 2>&1; }
# tap label [band]: dumping pauses accessibility services, so wait a moment before tapping.
tap() {
  for try in 1 2 3; do
    dump
    if p=$(python3 ci/tap.py u.xml "$1" $2); then sleep 1; adb shell input tap $p; sleep 1.5; return 0; fi
    sleep 2
  done
  echo "not found: $1" >> shots/missing.txt
}
field() { tap "$1"; adb shell input keyevent KEYCODE_MOVE_END; for i in $(seq 10); do adb shell input keyevent KEYCODE_DEL; done; adb shell input text $2; }
log() { adb logcat -d -v raw -s gfrox:I fakeussd:I | grep -E "^ussd |=" | tr '\n' ' '; }
launch() { adb shell am start -n $APP/.MainActivity >/dev/null; sleep 6; }

kb() { adb shell dumpsys input_method | grep -q mInputShown=true && adb shell input keyevent BACK; sleep 1; }
pick() { adb shell input tap $(adb logcat -d -v raw -s cover:I | grep "^$1 " | tail -1 | awk '{print $2, $3}'); }
log() { adb logcat -d -v raw -s gfrox:I fakeussd:I | grep -E "^ussd |=" | tr '\n' ' '; }

adb install -r v1.apk; perms
python3 ci/seed.py 300 > seed.sql
adb push seed.sql /data/local/tmp/seed.sql
DB=$(adb shell 'ls /data/user_de/0/com.android.providers.telephony/databases/mmssms.db 2>/dev/null' | tr -d '\r')
adb shell "sqlite3 $DB < /data/local/tmp/seed.sql"
launch; shot H1-home 4
adb emu sms send +254700111222 "$(python3 ci/seed.py fake)"; sleep 8
tap View mid; shot H2-suspicious 3; adb shell input keyevent BACK; sleep 2

# Switching the service on from the app brings the app back.
tap Pay bottom; field "Phone number" 0722000000; field "Amount (KSh)" 500; kb
tap Pay mid; shot A1-dialog 2
tap "Open settings"; shot A2-settings 4
service; sleep 6; shot A3-back 2
echo "after switching on: $(adb shell dumpsys activity activities | grep -m1 -oE 'ResumedActivity.*' | grep -oE '[a-z.]+/[A-Za-z.]+')" > shots/return.txt

end() { adb logcat -d -v raw -s gfrox:I fakeussd:I | grep -qE "ussd PIN" && echo reached-PIN || echo NOT-at-PIN; }
finish() { echo "$1: $(log)-> $(end)" >> shots/flows.txt; tap Cancel; sleep 2; }
start() { kb; adb logcat -c; tap Pay mid; }
start; shot B1-confirm 7; pick 1; shot B1-pin 5; finish send
tap Paybill; field "Paybill number" 888880; field "Account number" 54321; field "Amount (KSh)" 100
start; shot B2-asks 8; pick account; shot B2-pin 7; finish paybill-first
start; shot B3-learned 12; finish paybill-again
tap Till; field "Till number" 5123456; field "Amount (KSh)" 90
start; shot B4-fuliza 9; pick 1; shot B4-pin 5; finish till
tap Airtime; kb; adb logcat -c; tap "See all offers" mid
shot B5-offers 5; pick 1; sleep 4; pick 1; sleep 4; pick 2; shot B6-offers-pin 5; finish offers

launch; tap Reports bottom; tap "7 days"; shot C1-reports 3
tap "MAMA MBOGA SHOP"; shot C2-detail 3; adb shell input keyevent BACK; sleep 2
tap Share; shot C3-share 6; adb shell input keyevent BACK; sleep 2
tap Pay bottom; adb shell input swipe 500 1800 500 600; shot C4-pay-footer 2

adb logcat -d -b crash > shots/crash.txt
for f in return flows missing; do [ -f shots/$f.txt ] && echo "::notice title=$f::$(tr -d '\r' < shots/$f.txt | tr '\n' ' ')"; done
[ -s shots/crash.txt ] && echo "::error title=crash::$(grep -E 'FATAL|Exception|at com.gfrox|Caused' shots/crash.txt | head -30 | sed 's/%/%25/g' | awk '{printf "%s%%0A",$0}')"
true
