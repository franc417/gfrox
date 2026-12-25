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
adb install -r app/build/outputs/apk/release/app-release.apk
for p in READ_SMS RECEIVE_SMS POST_NOTIFICATIONS; do adb shell pm grant com.gfrox.mpesa android.permission.$p; done

python3 ci/seed.py 5000 > seed.sql
adb push seed.sql /data/local/tmp/seed.sql
DB=$(adb shell 'ls /data/user_de/0/com.android.providers.telephony/databases/mmssms.db /data/data/com.android.providers.telephony/databases/mmssms.db 2>/dev/null' | head -1 | tr -d '\r')
adb shell "sqlite3 $DB < /data/local/tmp/seed.sql"
echo "inbox rows: $(adb shell content query --uri content://sms/inbox --projection _id | wc -l)" > shots/inbox.txt

shot() { sleep ${2:-2}; adb exec-out screencap -p > shots/$1.png; }
tap() {
  adb shell uiautomator dump /sdcard/u.xml >/dev/null 2>&1; adb pull /sdcard/u.xml u.xml >/dev/null
  xy=$(python3 ci/tap.py u.xml "$1") && adb shell input tap $xy || echo "not found: $1" >> shots/missing.txt
  sleep 1
}
launch() {
  adb shell am force-stop com.gfrox.mpesa; sleep 2
  adb logcat -c
  adb shell am start -W -n com.gfrox.mpesa/.MainActivity | grep -E "TotalTime" > shots/$1.txt
  sleep 15
  adb logcat -d -s gfrox:I | grep -o "[0-9]* messages ready [0-9]* ms after start" >> shots/$1.txt
}
launch first-run
shot 1-home
launch cached
adb emu sms send MPESA "$(python3 ci/seed.py live)" > shots/emu.txt 2>&1
sleep 4
adb emu sms send +254700111222 "$(python3 ci/seed.py fake)" >> shots/emu.txt 2>&1
shot 2-home-live 6
tap Pay
tap "Phone number"; adb shell input text 0722000000; tap "Amount (KSh)"; adb shell input text 500
adb shell input keyevent BACK
shot 3-pay
tap "Continue in M-PESA"; shot 4-dialer 4
adb shell am start -n com.gfrox.mpesa/.MainActivity >/dev/null; sleep 2
tap Reports; tap "7 days"; shot 5-reports
tap "MAMA MBOGA SHOP"; shot 6-detail 3
adb shell input keyevent BACK; sleep 1
tap "Change theme"; tap "Change theme"; tap Home; shot 7-home-dark 3
tap "Check for updates"; shot 8-update 6
adb logcat -d -b crash > shots/crash.txt

for f in inbox first-run cached emu missing; do [ -f shots/$f.txt ] && echo "::notice title=$f::$(tr '\n' ' ' < shots/$f.txt)"; done
[ -s shots/crash.txt ] && echo "::error title=crash::$(grep -E 'FATAL|Exception|at com.gfrox|Caused' shots/crash.txt | head -30 | sed 's/%/%25/g' | awk '{printf "%s%%0A",$0}')"
true
