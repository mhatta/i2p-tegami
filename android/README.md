# Tegami for Android

The Android app: Kotlin and Jetpack Compose on `tegami-client`, which it calls
directly. Android 8.0 (API 26) or later.

## What it does

- finding and setting up the I2P router
- the store, with a password or with the device's key alone
- addresses, each with a QR code (the address only); renaming and deleting them
- reading the address of someone else from a QR code, with the camera or from
  a picture
- the inbox: reading, answering and deleting mail; whether relays are in use and
  how many are known
- opening attachments: pictures (JPEG, PNG, GIF, WebP) and plain text in the
  app, the rest in another app of the user's choice; or saving them
- writing, signed or anonymously, with attachments; one draft, kept in the
  encrypted store
- sent mail and how far it got; contacts; settings
- the screen lock; mail is still received behind it
- changing the password, setting one later, and going without
- looking for mail in the background, with notifications that say only how
  many are unread

- a search in the inbox, and a trash
- writing down the reserve key of an address, replacing its keys, and getting an
  address back from the copy
- a backup in one encrypted file, which the plugin and tegami-mail can read
  too; restoring one at the first start; moving to another device

Left out on purpose: SMTP and IMAP servers. Android copies nothing off the
device: whoever loses it without a backup loses the addresses on it and their mail.

## The camera

The camera is asked for when a code is to be read, and only used while that
screen is open. The frames stay in memory, are read on the device (CameraX and
ZXing; nothing of Google Play), and are dropped.

## Attachments

What an attachment is, the app finds out from its content, not from the name or
type the sender gave it. HTML is shown as text, so nothing in it is loaded or
run. Pictures are decoded by Android, which is why nothing is opened, nor shown
in small, before the user taps **Open**. Pictures of more than 64 megapixels are
left to other apps: some kinds need all of it in memory. Long text is laid out in
pieces, and a mail shows the beginning of a long one, with a button for the rest.

For another app, `AttachmentProvider` lends one attachment, read-only, from
the memory of the process; it is never written to a file. Its address is
random, given to that one app, and dead once the store is locked, for an app that
has it open too. The app warns
first: the other one can keep a copy, and may go to the Internet outside I2P.

## In the background

While the app is on the screen it looks for mail on opening and every two
minutes, unless the user wants to do it by hand. It does so only while relays are
in use: otherwise the storage nodes would see when the user is there.

`CheckJob` looks for mail every hour, or as often as the user wants; Android
decides when exactly, and lets it wait while the device lies unused. It works
after a restart of the device too.

A store with a password can be opened only by the user, and its key exists
only in the memory of the process. So `StayService`, a foreground service,
keeps the process alive while such a store is open, and while a mail is being
sent. If the process ends all the same, a notification asks once to open
Tegami. Without a password the job opens the store itself, and no service
runs.

A notification tells of mail that has come since anybody last looked. The job asks
for that before and after it looks, and the service every ten seconds, since the rest of a
long mail comes after the check that found its beginning.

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

They run on the JDK, though, and lint looks only at the code of the app itself. Neither notices when one of
the modules calls a Java method that came to Android later than 8.0. This does, on the
finished APK, and CI runs it:

    ./gradlew -p android :app:assembleRelease
    python3 tools/android/check-api.py android/app/build/outputs/apk/release/app-release-unsigned.apk

The debug build is a separate app (`org.mhatta.tegami.debug`). The app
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

1. In `gradle.properties`, set `tegami.version` and `tegami.versionCode`
   together (0.2.1 and 201). The build refuses two that do not fit.
2. In `fastlane/metadata/android/*/changelogs/`, add what is new in a file
   named after the version code, of 500 characters at most.
3. Commit and tag (`v0.2.1`). `./gradlew release` does the next two steps along
   with the rest of the release ([docs/releases](../docs/releases/README.md)).
   By hand, build from a clean clone of the tag, with
   JDK 21:

       ./gradlew -p android :app:assembleRelease

4. Sign the result by hand. F-Droid copies the signature onto its own build and
   checks it, which works only without the old v1 signature (it would add
   files; Android 8.0 does not need it). F-Droid also says that `apksigner`
   from build-tools newer than 34 can fail there, so use 34.

       B=$ANDROID_HOME/build-tools/34.0.0
       $B/apksigner sign --ks /path/to/tegami-android.jks \
           --v1-signing-enabled false --out tegami-android-0.2.1.apk \
           android/app/build/outputs/apk/release/app-release-unsigned.apk
       $B/apksigner verify --print-certs tegami-android-0.2.1.apk

5. Put the APK under exactly that name into the release on GitHub, where
   F-Droid looks for it, and publish the SHA-256 of the certificate with it.

6. Keep `android/app/build/outputs/mapping/release/mapping.txt` with the
   release (`./gradlew release` puts it there): it turns the line numbers of a stack trace back into those of the
   source (`retrace`, in the command-line tools of the SDK).

F-Droid builds the tag itself and publishes this APK only if both are the same
apart from the signature. CI builds the APK twice and compares.

R8 leaves out what nothing uses, which F-Droid's reviewers ask for; the APK is
a quarter of the size. The tests run without it, so try the release build
itself on a device after changing a library or `proguard-rules.pro`. Code that
is found by name needs a rule there, as I2P's library has.

The app's ID, `org.mhatta.tegami`, can never change; the Kotlin packages are
called `i2p.tegami.android` all the same.

The texts and pictures for F-Droid are in `fastlane/metadata/android`. The
English pictures come from the test `picturesInEnglish`, which leaves them in
`android/app/build/screens`.

## Strings

English in `res/values`, Japanese in `res/values-ja`. In Japanese, an address
is 「アドレス」 and a router 「ルータ」. Lint fails on a missing translation. To
add a language, see [docs/translating.md](../docs/translating.md).
