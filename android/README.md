# Tegami for Android

The Android app: Kotlin and Jetpack Compose on `tegami-client`, which it calls
directly. Android 8.0 (API 26) or later.

## So far

- finding and setting up the I2P router
- the store, with a password or with the device's key alone
- making an address, showing it with a QR code (the address only)
- the inbox, reading and deleting mail, adding a sender to the contacts
- the screen lock; mail is still received behind it

Not yet: writing mail, sent mail, the list of contacts, settings, scanning QR
codes, and waking up in the background to check for mail, with notifications. For now it checks when asked, and every hour for as
long as Android lets its process live.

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
