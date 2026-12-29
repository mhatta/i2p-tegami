# Making a release

The notes of each version are in this directory. This is how its files are
made: one command builds, signs, checks and collects them in
`release/VERSION/`, which git ignores.

## Before

1. In `gradle.properties`, set `tegami.version` and `tegami.versionCode`.
2. Write `docs/releases/VERSION.md`, and for Android
   `fastlane/metadata/android/*/changelogs/CODE.txt`, in both languages and of at
   most 500 characters. Without them the build stops, and the tag would have to move.
3. Commit, push, and wait until CI has passed: the packages for Windows come from
   there. Then tag the same commit, `vVERSION`.

## The files

In a clean clone of the tag, on Linux with JDK 21, `dpkg-deb`, the Android SDK with
`build-tools;34.0.0` (`ANDROID_HOME`), and `gh`, logged in to GitHub:

```
export TEGAMI_KEYSTORE=~/.i2p-plugin-keys/tegami_at_mail.i2p.ks
export TEGAMI_ANDROID_KEYSTORE=/path/to/tegami-android.jks
read -rs -p 'plugin, key store password: ' TEGAMI_KEYSTORE_PASSWORD; echo
read -rs -p 'plugin, key password: ' TEGAMI_KEY_PASSWORD; echo
read -rs -p 'Android, key store password: ' TEGAMI_ANDROID_KEYSTORE_PASSWORD; echo
export TEGAMI_KEYSTORE_PASSWORD TEGAMI_KEY_PASSWORD TEGAMI_ANDROID_KEYSTORE_PASSWORD
./gradlew --no-daemon release
unset TEGAMI_KEYSTORE_PASSWORD TEGAMI_KEY_PASSWORD TEGAMI_ANDROID_KEYSTORE_PASSWORD
```

`--no-daemon`, so that no Gradle process stays behind that knows the passwords. An
Android key with a password of its own needs `TEGAMI_ANDROID_KEY_PASSWORD` too.

| File | From |
| --- | --- |
| `tegami-VERSION.su3` | the plugin, signed, and checked against the certificate |
| `tegami_at_mail.i2p.crt` | next to the plugin's key store, or `-Ptegami.certificate=FILE` |
| `tegami-node_VERSION-1_all.deb`, `tegami-mail_VERSION-1_all.deb` | |
| `tegami-android-VERSION.apk` | signed as F-Droid needs it |
| `tegami-android-VERSION-mapping.txt.gz` | to read stack traces of this APK |
| `tegami-node-VERSION-windows-x64.zip`, `tegami-mail-VERSION-windows-x64.zip` | made by CI of the same commit |
| `SHA256SUMS` | of all of them |

It refuses to start if the version is a snapshot, the commit does not have the tag,
something is not committed, notes are missing, or a password is not set.

- `-Ptegami.release.without=android,windows` leaves parts out: `plugin`, `deb`,
  `android`, `windows`.
- `-Ptegami.release.trial=true` tries it on any commit. Do not publish the result.

## Publishing

```
cd release/VERSION
gpg --armor --detach-sign SHA256SUMS
gh release create vVERSION --draft --prerelease --title "I2P-Tegami VERSION" \
    --notes-file ../../docs/releases/VERSION.md *
```

Update the built-in nodes first. Then look at the draft and publish it:

```
gh release edit vVERSION --draft=false
```

Open the [releases page](https://github.com/mhatta/i2p-tegami/releases) in a
browser that is not logged in, and download a file: a draft is visible only to
its owner. Then put the `.su3` on the I2P site as
[m6.md](../milestones/m6.md) says, and announce the release last.

## After

Move main on to the next version, higher than the one just released. A snapshot comes
*before* the version it names: after 0.5.0, `0.5.0-SNAPSHOT` would be a step back. So
after 0.5.0, in `gradle.properties`:

```
tegami.version=0.5.1-SNAPSHOT
tegami.versionCode=501
```

If a mistake in the notes turns up later, correct `docs/releases/VERSION.md` on main, and
then the release's page, but leave the tag and the files alone:

```
gh release edit vVERSION --notes-file docs/releases/VERSION.md
```
