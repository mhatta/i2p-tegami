# Tegami for Android

The Android app: Kotlin and Jetpack Compose on `tegami-client`, which it calls
directly. Android 8.0 (API 26) or later.

## So far

- finding and setting up the I2P router
- the store, with a password or with the device's key alone
- addresses, each with a QR code (the address only)
- the inbox: reading, answering and deleting mail
- writing, signed or anonymously, with attachments; one draft, kept in the
  encrypted store
- sent mail and how far it got; contacts; settings
- the screen lock; mail is still received behind it
- looking for mail in the background, with notifications that say only how
  many are unread

Not yet: scanning QR codes, renaming and deleting addresses, and changing the
password (the store cannot do that yet).

## In the background

`CheckJob` looks for mail every hour, or as often as the user wants; Android
decides when exactly, and lets it wait while the device lies unused. It works
after a restart of the device too.

A store with a password can be opened only by the user, and its key exists
only in the memory of the process. So `StayService`, a foreground service,
keeps the process alive while such a store is open, and while a mail is being
sent. If the process ends all the same, a notification asks once to open
Tegami. Without a password the job opens the store itself, and no service
runs.

## The router

The app needs an I2P router on the same device, with I2CP open to other apps
on 127.0.0.1:7654. Both routers have it off at first:

- I2P (the Java router): Settings, Advanced, "I2CP interface"; then restart it
- i2pd: "I2CP" in its settings; then restart it

`targetSdk` stays at 36 for now. From 37 on, Android 17 lets an app reach
another over 127.0.0.1 only if both hold `USE_LOOPBACK_INTERFACE`, so the
routers have to ask for it first.

## Building

A Gradle build of its own that includes the one above it, so that the rest
needs no Android SDK. Set `ANDROID_HOME`, or `sdk.dir` in
`android/local.properties`; then, from the root of the repository:

    ./gradlew -p android :app:assembleDebug
    ./gradlew -p android :app:testDebugUnitTest :app:lintDebug

The tests run the whole app on Robolectric, with its node on the simulated
network, on Android 8.0 and 16; they leave pictures of the screens in
`android/app/build/screens`.

The debug build is a separate app (`i2p.tegami.android.debug`). The app
refuses screenshots, as do the pictures in the list of recent apps.

## Strings

English in `res/values`, Japanese in `res/values-ja`. In Japanese, an address
is 「アドレス」 and a router 「ルータ」. Lint fails on a missing translation.
