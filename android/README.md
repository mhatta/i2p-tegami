# Tegami for Android

The Android app: Kotlin and Jetpack Compose on `tegami-client`, which it calls
directly. Android 8.0 (API 26) or later.

## What it does

- finding and setting up the I2P router
- the store, with a password or with the device's key alone
- addresses, each with a QR code (the address only); renaming and deleting them
- reading the address of someone else from a QR code, with the camera or from
  a picture
- the inbox: reading, answering and deleting mail
- writing, signed or anonymously, with attachments; one draft, kept in the
  encrypted store
- sent mail and how far it got; contacts; settings
- the screen lock; mail is still received behind it
- changing the password, setting one later, and going without
- looking for mail in the background, with notifications that say only how
  many are unread

Left out on purpose: SMTP and IMAP servers, and backups. The app keeps
everything on the device and lets Android copy nothing off it, so whoever loses
the device loses the addresses on it and their mail.

## The camera

The camera is asked for when a code is to be read, and only used while that
screen is open. The frames stay in memory, are read on the device (CameraX and
ZXing; nothing of Google Play), and are dropped.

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

The hashes of the libraries are in `android/gradle/verification-metadata.xml`.
After changing a version in `android/gradle/libs.versions.toml`, renew it and
review the diff. Gradle adds only the `aapt2` of the system it runs on; keep
the entries for the others.

    ./gradlew -p android --write-verification-metadata sha256 \
        :app:testDebugUnitTest :app:lintDebug :app:assembleDebug :app:assembleRelease

## Releasing

The app needs a signing key of its own; the one of the plugin does not fit.
Android accepts an update only if the same key signed it, so whoever loses the
key can never update the app again. Make it once, and keep two copies apart:

    keytool -genkeypair -keystore tegami-android.jks -alias tegami \
        -keyalg RSA -keysize 4096 -validity 20000 -dname "CN=I2P-Tegami"

With `tegami.version` in `gradle.properties` set (0.2.0 becomes version code
200):

    read -rs TEGAMI_KEYSTORE_PASSWORD; export TEGAMI_KEYSTORE_PASSWORD
    ./gradlew -p android :app:assembleRelease -Ptegami.keystore=/path/to/tegami-android.jks
    apksigner verify --print-certs android/app/build/outputs/apk/release/app-release.apk

Publish the fingerprint of the certificate together with the APK. Without
`tegami.keystore` the same command makes `app-release-unsigned.apk`, from which
others can check the build, as F-Droid does: the contents are the same byte
for byte.

The texts and pictures for F-Droid are in `fastlane/metadata/android`; add a
changelog named after the version code for each release.

## Strings

English in `res/values`, Japanese in `res/values-ja`. In Japanese, an address
is 「アドレス」 and a router 「ルータ」. Lint fails on a missing translation.
