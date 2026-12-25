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
adb install old.apk > shots/install.txt 2>&1
for p in READ_SMS RECEIVE_SMS POST_NOTIFICATIONS; do adb shell pm grant com.gfrox.mpesa android.permission.$p; done
python3 ci/seed.py 5000 > seed.sql
adb push seed.sql /data/local/tmp/seed.sql
DB=$(adb shell 'ls /data/user_de/0/com.android.providers.telephony/databases/mmssms.db /data/data/com.android.providers.telephony/databases/mmssms.db 2>/dev/null' | head -1 | tr -d '\r')
adb shell "sqlite3 $DB < /data/local/tmp/seed.sql"
echo "inbox rows: $(adb shell content query --uri content://sms/inbox --projection _id | wc -l)" > shots/inbox.txt

shot() { sleep ${2:-2}; adb exec-out screencap -p > shots/$1.png; }
dump() { rm -f u.xml; adb shell rm -f /sdcard/u.xml; adb shell uiautomator dump /sdcard/u.xml >/dev/null 2>&1; adb pull /sdcard/u.xml u.xml >/dev/null 2>&1; }
tap() {
  for try in 1 2 3; do
    dump
    if xy=$(python3 ci/tap.py u.xml "$1"); then adb shell input tap $xy; sleep 1.5; return 0; fi
    sleep 2
  done
  echo "not found: $1" >> shots/missing.txt
}
# Time until the balance line is on screen, measured the same way for the old and new app.
until_balance() {
  adb shell am force-stop com.gfrox.mpesa; sleep 3
  t0=$(date +%s%N)
  adb shell am start -n com.gfrox.mpesa/.MainActivity >/dev/null
  for i in $(seq 90); do dump; grep -qi 'text="as of ' u.xml && break; sleep 0.3; done
  echo "$1: $(( ($(date +%s%N) - t0) / 1000000 )) ms;" >> shots/compare.txt
}
timing() {
  adb shell am force-stop com.gfrox.mpesa; sleep 3; adb logcat -c
  echo "$1: $(adb shell am start -W -n com.gfrox.mpesa/.MainActivity | grep TotalTime | tr -d '\r')," >> shots/timing.txt
  sleep 12
  echo "$(adb logcat -d -s gfrox:I | grep -o '[0-9]* messages ready [0-9]* ms' | tr '\n' ',')" >> shots/timing.txt
}

# The user's real path: build 5 is installed, has seen a message arrive, then gets the new version.
until_balance old-build5-first
until_balance old-build5-again
adb emu sms send MPESA "$(python3 ci/seed.py live)" > shots/emu.txt 2>&1
shot 0-old 8
adb install -r v1.apk >> shots/install.txt 2>&1
until_balance new-first-after-update
sleep 10
until_balance new-again
shot 1-home
timing cached
adb shell cmd package compile -m speed-profile -f com.gfrox.mpesa
timing compiled
adb emu sms send +254700111222 "$(python3 ci/seed.py fake)" >> shots/emu.txt 2>&1
shot 2-home-fake 8

tap Pay
tap "Phone number"; adb shell input text 0722000000; tap "Amount (KSh)"; adb shell input text 500
adb shell input keyevent BACK
shot 3-pay
tap "Continue in M-PESA"; shot 4-dialer 4
adb shell input keyevent BACK; sleep 3
tap Reports; tap "7 days"; shot 5-reports 3
tap "KPLC PREPAID"; shot 6-detail 3
adb shell input keyevent BACK; sleep 2
tap Share; shot 7-share 6
adb shell input keyevent BACK; sleep 2
tap "Change theme"; tap "Change theme"; tap Home; shot 8-home-dark 3

# The new updater, end to end, against a local copy of a newer build.
(cd serve && python3 -m http.server 8000 > ../http.log 2>&1 &)
adb shell appops set com.gfrox.mpesa REQUEST_INSTALL_PACKAGES allow
tap "Check for updates"; shot 9-update-available 4
tap Update; shot 10-installer 8
tap Update; sleep 25
echo "after self-update: $(adb shell dumpsys package com.gfrox.mpesa | grep -m1 -o 'versionCode=[0-9]*')" > shots/updated.txt
adb shell am start -n com.gfrox.mpesa/.MainActivity >/dev/null; shot 11-after-update 6
cp http.log shots/
adb logcat -d -b crash > shots/crash.txt

for f in inbox install compare timing updated emu missing; do [ -f shots/$f.txt ] && echo "::notice title=$f::$(tr -d '\r' < shots/$f.txt | tr '\n' ' ')"; done
[ -s shots/crash.txt ] && echo "::error title=crash::$(grep -E 'FATAL|Exception|at com.gfrox|Caused' shots/crash.txt | head -30 | sed 's/%/%25/g' | awk '{printf "%s%%0A",$0}')"
true
