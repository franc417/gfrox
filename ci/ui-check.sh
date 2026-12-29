# Drives the test copy through every payment type, its failures, and the screens. Results land in shots/.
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
  for f in seed return flows missing; do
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

adb install -r v1.apk; perms
python3 ci/seed.py 300 > seed.sql
adb push seed.sql /data/local/tmp/seed.sql >/dev/null
DB=$(adb shell find /data -name mmssms.db | head -1 | tr -d '\r')
ERR=$(adb shell "sqlite3 $DB < /data/local/tmp/seed.sql" 2>&1 | head -2 | tr -d '\r' | tr '\n' ' ')
ROWS=$(adb shell "sqlite3 $DB 'select count(*) from sms'" 2>&1 | tr -d '\r')
if ! [[ "$ROWS" =~ ^[0-9]+$ ]] || [ "$ROWS" -lt 50 ]; then
  python3 ci/seed.py 300 content > insert.sh
  adb push insert.sh /data/local/tmp/insert.sh >/dev/null
  adb shell sh /data/local/tmp/insert.sh > insert.log 2>&1
fi
echo "db=$DB sqlite_error=${ERR:-none} sqlite_rows=$ROWS inbox=$(adb shell content query --uri content://sms/inbox --projection _id | grep -c Row) $(head -c 200 insert.log 2>/dev/null)" > shots/seed.txt
fake normal

app; shot H1-home 4
adb emu sms send +254700111222 "$(python3 ci/seed.py fake)"; sleep 8
shot H2-home-after-fake 1
tap View mid; shot H3-suspicious 2; adb shell input keyevent BACK; sleep 1

# Pay screen, then switching the service on from the app.
tap Pay bottom; shot P1-send-empty 1
field "07XX XXX XXX" 0722000000; tap "500" mid
shot P2-send-ready 1
tap "Send KSh 500" mid; shot A1-turn-on 2
tap "Open settings"; shot A2-accessibility 3
service; sleep 6; shot A3-back-in-app 1
echo "after switching on: $(resumed)" > shots/return.txt
# The "Settings" entry on the service's own page opens the app.
adb shell am start -a android.settings.ACCESSIBILITY_SETTINGS >/dev/null; sleep 3
tap "M-PESA Report payments"; shot S1-service-page 2
tap "Settings"; shot S2-from-settings 3
echo "settings entry opens: $(resumed)" >> shots/return.txt
app

# Send, step by step.
tap Pay bottom; clear; tap "Send KSh 500" mid
waitfor "state working" send 20; shot F1-working 0
waitfor "ussd left to you" send && { shot F2-pin 1; adb shell input text 1234; waitfor "state result" send 30; shot F3-result 1; }
done_ send; shot F4-home-after 2

# M-PESA reopening on a submenu.
fake resume; pay "Send KSh 500" resume; done_ resume; fake normal

# Connection problem, the late menu that follows, then Try again.
fake connection
tap Pay bottom; clear; tap "Send KSh 500" mid
waitfor "state result" connection; shot E1-connection 1
waitfor "main=cancelled" late-menu 30; shot E2-late-menu-gone 1
fake normal
pick retry
waitfor "ussd left to you" retry && { shot E3-retry-pin 1; adb shell input text 1234; waitfor "state result M-PESA says" retry 30; }
done_ connection-then-retry

# Go home from a failure.
fake connection
tap Pay bottom; clear; tap "Send KSh 500" mid
waitfor "state result" go-home; pick home
waitfor "main=cancelled" late-menu-after-home 15; sleep 2; shot E4-went-home 1
flow go-home; fake normal

# The network never answers.
fake hang
tap Pay bottom; clear; tap "Send KSh 500" mid
waitfor "state result" hang 60; shot E5-timeout 1; pick home
flow hang; fake normal; sleep 8

# Till, with the Fuliza question left to you.
tap Pay bottom; tap Till; field "Buy Goods till" 5123456; tap "100" mid
clear; tap "Pay KSh 100" mid
waitfor "state choose" till && { shot T1-fuliza 1; pick opt-1; }
waitfor "ussd left to you" till && { adb shell input text 1234; waitfor "state result" till 30; }
done_ till

tap Pay bottom; tap Paybill; field "Business number" 888880; field "Your account there" 54321; tap "200" mid
shot P3-paybill 1
pay "Pay KSh 200" paybill; done_ paybill

tap Pay bottom; tap Withdraw; field "From the agent" 123456; field "Next to the agent number" 654321; tap "1,000" mid
shot P4-withdraw 1
pay "Withdraw KSh 1,000" withdraw; done_ withdraw

tap Pay bottom; tap Airtime; tap "50" mid
shot P5-airtime 1
pay "Buy KSh 50 airtime" airtime-own; done_ airtime-own
tap Pay bottom; field "Empty for your line" 0733000000
pay "Buy KSh 50 airtime" airtime-other; done_ airtime-other

# Offers for the typed number: the app finds "Buy for Other Number" behind More.
tap Pay bottom; clear; tap "See all offers" mid
waitfor "state choose Data Bundles" offers-other && { shot O1-offers 1; pick opt-2; }
waitfor "state choose Pay with" offers-other 30 && { shot O2-pay-with 1; pick opt-1; }
waitfor "ussd left to you" offers-other 30 && { adb shell input text 1234; waitfor "state result" offers-other 30; }
done_ offers-other
# Offers for your own line.
tap Pay bottom; tap "Clear Phone number"; kb; clear; tap "See all offers" mid
waitfor "state choose Safaricom" offers-own && { shot O3-offers-own 1; pick cancel; }
flow offers-own

tap Pay bottom; field "Empty for your line" 0733000000; tap "Send from my airtime balance" mid; shot P6-share-confirm 2; tap "Cancel"

# Dark theme.
adb shell cmd uimode night yes; sleep 3; app; tap Pay bottom; shot P7-dark 1
clear; tap "See all offers" mid
waitfor "state choose Data Bundles" dark && { shot O4-offers-dark 1; pick cancel; }
adb shell cmd uimode night no; sleep 3

app; tap Reports bottom; tap "7 days"; shot C1-reports 2
tap Custom; shot C2-custom 1; tap "7 days"
tap "KPLC PREPAID"; shot C3-detail 2; adb shell input keyevent BACK; sleep 1
tap Share; shot C4-share 5; adb shell input keyevent BACK; sleep 1
app; tap Home bottom; shot H4-home 2
adb shell input swipe 500 1800 500 500; shot H5-home-scrolled 2
true
