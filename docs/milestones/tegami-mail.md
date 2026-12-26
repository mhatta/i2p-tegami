# tegami-mail: Tegami without the router console

The plugin needs the Java I2P router. `tegami-mail` is for everybody else, i2pd's
users above all: the same mail client, page and mail servers as a program that a
user starts. It connects to a router through I2CP and is a node as well, so
`tegami-node` is not needed beside it.

What it shares with the plugin is in `tegami-engine`: the JSON API, SMTP and
IMAP (docs/milestones/m8.md), and the page. Its own are the web server, the way in,
the configuration and the packages.

## Building

```
./gradlew :tegami-mail:installDist    # build/install/tegami-mail/bin/tegami-mail
./gradlew :tegami-mail:deb            # build/distributions/tegami-mail_VERSION_all.deb
./gradlew :tegami-mail:mailPackage    # build/distributions/tegami-mail-VERSION-OS-ARCH.zip, with its own Java
```

It works without a configuration file. The settings are explained in
[tegami-mail.conf.example](../../tegami-mail/src/dist/tegami-mail.conf.example).

## Who can open the page

The console protects the plugin's page. Here nothing does, and other users of the
computer can reach 127.0.0.1 as well as its owner.

- **The page is opened with a code**, `http://127.0.0.1:7674/#open=CODE`. What
  follows the `#` is not sent; the page takes the code out of the address and
  changes it for a token, which every request then needs, the status too.
- **A code works once**, within ten minutes, because the browser's command line
  shows it to every user. If it comes a second time, one of the two was somebody
  else, and the token given for it ends too. Whoever took the code first is
  thrown out when the user's browser comes with it, and the page says so.
- **Only the page opened last works.** Starting `tegami-mail` again asks the one
  that runs for a new page, with a key from the file `control` in the data
  directory, which only the user can read.
- **Requests for another host name are refused**: only `127.0.0.1`, `localhost`
  and `[::1]`, so that no site can reach the page by pointing its name here.
- **No other site can frame it** (`frame-ancestors 'none'`), and there are no
  cookies for one to use.
- **It listens on 127.0.0.1 only**, and there is no setting for more. From another
  computer, use `ssh -L 7674:127.0.0.1:7674 HOST`.
- **Locking and closing empty the page**: what was read is taken out of it, not only
  hidden. A mail being written stays.
- **The store locks itself** after 30 minutes without use, as in the plugin, and
  no mail is fetched while it is locked.

This does not protect from programs that run as the same user, or from an
administrator: they can read the browser's memory as well.

**Do not offer its destination as a built-in node.** A built-in node and who runs
it are public; the same destination reading mail would tie the two together.

## One program on a directory

The plugin, `tegami-mail` and `tegami-node` each lock their data directory (the
file `lock`), so that no two work on the same files. The lock ends with the
program, also when it is killed.

## Tests

- `DoorTest`, `WebServerTest`: every point above, over real connections.
- `MailMainTest`: the program itself: started, started again, quit, and started
  on the same data.
- By hand: two of them on one i2pd with zero-hop tunnels and no other router; a
  signed mail with an attachment arrived. The page in Chromium, with a code
  that was used before.

## To check by hand

- on Windows: the browser opens, and closing the window stops the program
- a computer with i2pd alone, on the real network: mail with the plugin and the
  Android app, and Thunderbird

## Left out for now

Updates by itself, an icon in the notification area, a package for macOS, and more
than one user at a time. It never looks for new versions.
