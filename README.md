# M-PESA Report

An Android app that reads the M-PESA messages on your phone, checks how far each one can be trusted, and keeps
your records. Everything stays on the phone; the only network use is checking for and downloading updates.

## What it does

- **Home:** balance, today's money in and out, latest transactions.
- **Pay:** prepares Send money, Till, Paybill, Airtime and Withdraw, then hands over to `*334#`, where you enter
  your PIN on Safaricom's screen. Sharing airtime you already have dials `*140*amount*number#` directly.
- **Reports:** today, 7 days, this month or any range, saved or shared as PDF.
- **Fraud checks:** sender, a private log of messages seen arriving, inbox forensics, the running balance, and
  reversals.

## Limits

The app cannot move money itself (Safaricom has no public API for your own wallet), and it cannot confirm a
payment with Safaricom. It shows that a message arrived and is consistent with the others.

## Install

Download the APK from the **latest** release and open it. Android 10 or newer. Install it over an existing copy to
keep its history. Later updates come through the icon at the top right.

## Development

GitHub Actions tests and builds every branch and attaches the APK to the run. Only `main` publishes the release
that installed apps update from, so pushing to `main` ships. Signing uses the `KEYSTORE_B64` and
`KEYSTORE_PASSWORD` secrets.
