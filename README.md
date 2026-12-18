# gfrox – M-PESA Report

Android app that reads M-PESA SMS messages and produces a report for a chosen date range.

- Pick **From** / **To** dates from a calendar picker
- Transactions are split into **Sent** and **Received** tables
- Columns: transaction code, amount, transaction date/time, time received on the phone
- **Export PDF** saves to Downloads and opens the share sheet

Requires Android 10+ and the READ_SMS permission. Build: push to `main`; the APK is attached to the GitHub Actions run.
