# M-PESA Report

An Android app that reads the M-PESA messages on your phone, checks how far each one can be trusted, and keeps
your records. Everything stays on the phone; the only network use is checking for and downloading updates.

## What it does

- **Home:** balance, today's money in and out, latest transactions.
- **Pay:** enter the number and amount and tap Pay. The app dials `*334#` and fills in the menu until Safaricom
  asks for your PIN. Anything the app doesn't recognise appears on its own page to tap or type, and it
  remembers the answer. Airtime offers from `*544#` are listed to tap through.
- **Reports:** today, 7 days, this month or any range, saved or shared as PDF.
- **Fraud checks:** sender, a private log of messages seen arriving, inbox forensics, the running balance, and
  reversals.

## Limits

The app cannot move money itself (Safaricom has no public API for your own wallet), and it cannot confirm a
payment with Safaricom. It shows that a message arrived and is consistent with the others.

## Payments

Android only lets an app drive a multi-step USSD menu through an accessibility service. Turn on "M-PESA Report
payments" once. The service is limited to the phone app, acts only after you tap Pay, never types a PIN, and stops
as soon as a screen is not one it recognises.

## Install

Download the APK from the **latest** release and open it. Android 10 or newer. Install it over an existing copy to
keep its history. After that the app updates itself: it checks at
launch and every few hours, and on Android 12 or newer installs without asking once you've closed it. A
notification says when it has. The switch for this is behind the icon at the top right.

## Development

GitHub Actions tests and builds every branch and attaches the APK to the run. Only `main` publishes the release
that installed apps update from, so pushing to `main` ships. Signing uses the `KEYSTORE_B64` and
`KEYSTORE_PASSWORD` secrets.
