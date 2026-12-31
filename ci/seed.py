# Synthetic M-PESA-format messages for the emulator only.
import sys, time, datetime
TZ = datetime.timezone(datetime.timedelta(hours=3))
def when(ms):
    d = datetime.datetime.fromtimestamp(ms / 1000, TZ)
    return f"on {d.day}/{d.month}/{d.year % 100} at {d.hour % 12 or 12}:{d.minute:02d} {'AM' if d.hour < 12 else 'PM'}"
def k(x): return f"Ksh{x:,.2f}"
def text(kind, code, t, a, bal, ref=""):
    b = f"New M-PESA balance is {k(bal)}."
    return {
        "recv": f"{code} Confirmed.You have received {k(a)} from JANE NJERI 0712000111 {when(t)} {b}",
        "till": f"{code} Confirmed. {k(a)} paid to MAMA MBOGA SHOP. {when(t)}.{b} Transaction cost, Ksh0.00.",
        "send": f"{code} Confirmed. {k(a)} sent to MARY WANJIKU 0722000000 {when(t)}. {b} Transaction cost, Ksh7.00.",
        "bill": f"{code} Confirmed. {k(a)} sent to KPLC PREPAID for account 14250000000 {when(t)} {b} Transaction cost, Ksh0.00.",
        "airtime": f"{code} confirmed.You bought {k(a)} of airtime {when(t)}.{b} Transaction cost, Ksh0.00.",
        "deposit": f"{code} Confirmed. {when(t)} Give {k(a)} cash to ABC AGENCY {b}",
        "other": f"{code} Confirmed. You have invested {k(a)} in a money market fund {when(t)}. {b}",
        "reversal": f"{code} Confirmed. Reversal of transaction {ref} has been successfully reversed {when(t)} and {k(a)} is credited to your M-PESA account. New M-PESA account balance is {k(bal)}.",
    }[kind]
def change(kind, a): return a if kind in ("recv", "deposit", "reversal") else -(a + (7 if kind == "send" else 0))
now = int(time.time() * 1000)
if sys.argv[1] in ("live", "fake"):
    bal = float(open("balance.txt").read())
    if sys.argv[1] == "live":
        print(f"LIVE000001 Confirmed.You have received Ksh800.00 from PETER KAMAU 0733000222 {when(now)} New M-PESA balance is {k(bal + 800)}.")
    else:
        print(f"FAKE000001 Confirmed.You have received Ksh5,000.00 from PETER K 0700000000 {when(now)} New M-PESA balance is Ksh99,999.00.")
    sys.exit()
n = int(sys.argv[1])
cycle = [("recv", 1000), ("till", 120), ("send", 150), ("bill", 300), ("airtime", 50)]
tail = [("recv", 1200), ("till", 350), ("deposit", 1000), ("send", 150), ("other", 100), ("bill", 500), ("reversal", 350)]
old = n - len(tail)
rows = []
bal = 60000.0
for i in range(old):
    kind, a = cycle[i % 5]
    rows.append((kind, a, now - 200 * 86400000 + i * (199 * 86400000 // old), ""))
for i, (kind, a) in enumerate(tail):
    rows.append((kind, a, now - (len(tail) - i) * 60000, f"S{old + 1:09d}" if kind == "reversal" else ""))
out = []
for i, (kind, a, t, ref) in enumerate(rows):
    bal += change(kind, a)
    out.append((text(kind, f"S{i:09d}", t, a, bal, ref), t))
# Fuliza: a repaid debt states the limit, then a send takes the balance to zero on it.
extra = [f"F00000001A Confirmed. Ksh 1.00 from your M-PESA has been used to fully pay your outstanding Fuliza M-PESA. Your available Fuliza M-PESA limit is Ksh 1,000.00. M-PESA balance is {k(bal - 1)}.",
         f"F00000002B Confirmed. {k(bal - 1 + 100)} sent to MARY WANJIKU 0722000000 {when(now - 15000)}. New M-PESA balance is Ksh0.00. Transaction cost, Ksh0.00.",
         "F00000002B Confirmed. Fuliza M-PESA amount is Ksh 100.00. Access Fee charged Ksh 1.00. Total Fuliza M-PESA outstanding amount is Ksh101.00 due on 25/01/27."]
out += [(body, now - 20000 + j * 5000) for j, body in enumerate(extra)]
# Money arrives while 101 is owed; Fuliza's text is stamped a minute earlier, as a slow phone clock does.
out += [(f"G00000003C Confirmed.You have received Ksh400.00 from PETER N 0700123456 {when(now - 4000)} New M-PESA balance is Ksh400.00.", now - 3000),
        ("G00000003C Confirmed. Ksh 101.00 from your M-PESA has been used to fully pay your outstanding Fuliza M-PESA. "
         "Available Fuliza M-PESA limit is Ksh 1,000.00. M-PESA balance is Ksh299.00.", now - 75000)]
if len(sys.argv) > 2 and sys.argv[2] == "content":
    for body, t in out[-60:]:
        quoted = "'" + body.replace("'", "'\\''") + "'"
        print(f"content insert --uri content://sms/inbox --bind address:s:MPESA --bind body:s:{quoted} --bind date:l:{t} "
              f"--bind date_sent:l:{t} --bind read:i:1 --bind protocol:i:0 --bind service_center:s:+254722000000")
else:
    print("BEGIN;")
    for body, t in out:
        body = body.replace("'", "''")
        print("INSERT INTO sms(thread_id,address,body,date,date_sent,read,seen,type,protocol,service_center,creator) "
              f"VALUES(1,'MPESA','{body}',{t},{t},1,1,1,0,'+254722000000','com.google.android.apps.messaging');")
    print("COMMIT;")
open("balance.txt", "w").write("0.0")
