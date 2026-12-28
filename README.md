# M-PESA Report

An Android app that reads the M-PESA messages on your phone, checks how far each one can be trusted, and keeps
your records. Everything stays on the phone; the only network use is checking for and downloading updates.

## What it does

- **Home:** balance, today's money in and out, latest transactions.
- **Pay:** send, pay a till or paybill, buy airtime or withdraw. Enter the details and tap the button: the app
  dials `*334#` and fills in M-PESA's menus behind its own screen until Safaricom's PIN prompt. Airtime offers from
  `*544#` are listed to pick from, and bought for the number typed, or your own line if it's empty.
- **Reports:** today, 7 days, this month or any range, saved or shared as PDF.
- **Fraud checks:** sender, a private log of messages seen arriving, inbox forensics, the running balance, and
  reversals.

## Limits

The app cannot move money itself (Safaricom has no public API for your own wallet), and it cannot confirm a
payment with Safaricom. It shows that a message arrived and is consistent with the others.

## Payments

Android only lets an app drive a multi-step USSD menu through an accessibility service. Turn on "M-PESA Report
payments" once. The service is limited to the phone app and acts only after you tap a payment button. It reads menus
by their words, types only what you entered, and never types a number or amount into a menu, or a PIN. Anything
that agrees to something (a confirmation, Fuliza) is yours to tap. A connection problem, a screen it doesn't
recognise or a long silence ends the attempt, closes M-PESA's dialog and offers to try again or go home. The screens
seen can be shared for fixing, with numbers and names hidden.

## Install

Download the APK from the **latest** release and open it. Android 10 or newer. Install it over an existing copy to
keep its history. After that the app updates itself. It checks GitHub when opened, when a connection comes back
and every hour; allow installs from the app once when asked. Android 12 or newer then installs new builds without
asking once you've closed the app (the first may still ask you to confirm), and a notification says when it has.
The switch for this is behind the icon at the top right.

## Development

GitHub Actions tests and builds every branch and attaches the APK to the run. Only `main` publishes the release
that installed apps update from, so pushing to `main` ships. Signing uses the `KEYSTORE_B64` and
`KEYSTORE_PASSWORD` secrets.
