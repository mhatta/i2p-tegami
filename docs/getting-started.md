# Getting started

**Tegami is mail that no company keeps for you.** You write, send and read as with
any mail program. But there is no account and no mail server, and nobody but the
recipient can read what you wrote.

- [What am I walking into?](#what-am-i-walking-into)
- [Before you start](#before-you-start): what not to rely on yet
- [Which one do I want?](#which-one-do-i-want) and how to install it:
  [the plugin](#the-plugin), [tegami-mail](#tegami-mail), [the Android app](#android)
- [Your first mail](#your-first-mail), with pictures, and [an address that answers it](#nobody-to-write-to)
- [Questions](#questions): fake senders, anonymous mail and abuse, ordinary e-mail
- [Running a node](#running-a-node), to help the network
- [When something goes wrong](#when-something-goes-wrong)

## What am I walking into?

With ordinary mail, a company such as Google keeps your letters, and knows who writes
to whom. With Tegami, the computers of its users do that work together:

1. Your Tegami locks the mail so that only the recipient's Tegami can open it.
2. It leaves the locked mail with several other computers that run Tegami. They
   cannot open it.
3. The recipient's Tegami looks there from time to time, fetches the mail and opens
   it. The two of you need not be online at the same time.

All of this goes through [I2P](https://i2p.net/), a network that hides where its
users are. So you need I2P first, and then Tegami.

The words you will meet:

| Word | What it means |
| --- | --- |
| I2P router | The program that connects you to the I2P network. It has nothing to do with the router box of your internet connection. There are two: Java I2P and i2pd |
| Identity, address | An address looks like `tg1…@tegami` and is 63 letters and digits long. You make it yourself, on your own computer, as many as you like; Tegami calls each an identity |
| Node, peer | A computer that runs Tegami and keeps locked mail for others. Yours is one, too, while Tegami runs |
| Relay | A node that passes on a request for another, so that it is harder to see who asked |

## Before you start

This is an early, 0.x release, and the network is tiny. Try it with mail that does not
matter.

- **Do not count on anonymity yet.** The design aims at it, but it needs many
  nodes run by different people. Today there are four built-in nodes, all run
  by the author, who can see when packets of which size arrive for which
  mailbox. What the mail says is encrypted from end to end.
- Nobody outside the project has reviewed the protocol or the code.
- The protocol may change before 1.0, and then everyone has to update. 0.4.0 was such a
  change: it does not work together with 0.3.0, and everybody got a new address. If you
  come from 0.3.0, read [its notes](releases/0.4.0.md) before you update. 0.5.0 to
  0.6.1 work together with 0.4.0, but [there is no way back](releases/0.5.0.md#updating) without a copy
  of your data.

## Which one do I want?

**New to all this?** Install Java I2P from [i2p.net](https://i2p.net/), let it run for
some minutes, and take the plugin. You already use i2pd? Take `tegami-mail`.

| | Plugin | `tegami-mail` (from 0.3.0) | `tegami-node` |
| --- | --- | --- | --- |
| Read and write mail | yes | yes | no |
| Supports the network | yes | while it runs | yes |
| Screen | in the router console | in the browser | none |
| Router | Java I2P 2.9.0 or later | i2pd or Java I2P | Java I2P or i2pd |

With i2pd, take `tegami-mail` for mail, or `tegami-node` to support the network
without a mailbox. Few people need both: see
[tegami-mail and tegami-node together](#tegami-mail-and-tegami-node-together).
The plugin runs inside Java I2P and does not work with i2pd.

For Android there is [an app](#android) (from 0.3.0), which needs I2P or i2pd on the same
device.

The files are on the [releases page](https://github.com/mhatta/i2p-tegami/releases),
under "Assets" of the topmost release. You need only these:

| For | Download |
| --- | --- |
| The plugin | `tegami-VERSION.su3` and `tegami_at_mail.i2p.crt` |
| `tegami-mail` on Windows | `tegami-mail-VERSION-windows-x64.zip` |
| `tegami-mail` on Debian or Ubuntu | `tegami-mail_VERSION-1_all.deb` |
| Android | `tegami-android-VERSION.apk` |
| `tegami-node` | see [Running a node](#running-a-node) |

`VERSION` stands for the number of the release, such as 0.6.1.

## The plugin

You need Java 17 or later.

1. Download `tegami_at_mail.i2p.crt` and `tegami-VERSION.su3`.
2. Put the `.crt` file into `certificates/plugin/` in the router's
   configuration directory. Make the directory if it is not there, and keep
   the file's name.

   | System | Configuration directory |
   | --- | --- |
   | Windows | `%LOCALAPPDATA%\I2P` |
   | Linux | `~/.i2p` |
   | Debian or Ubuntu package, run as a service | `/var/lib/i2p/i2p-config` |

3. In the router console, open <http://127.0.0.1:7657/configplugins> and
   install the `.su3` from file.
4. Open <http://127.0.0.1:7657/tegami/> and choose a password. **Nobody can
   reset it**: forgetting it loses your keys and your mail.
5. Wait until the top of the page shows some peers, such as `I2P: 3 peers`.
   After a router start this can take some minutes.

## Setting up i2pd

`tegami-mail` and `tegami-node` both reach the router over I2CP, on
`127.0.0.1:7654`. i2pd has it off by default, and allows itself only 32 KB/s,
which is little for Tegami. Change both in `i2pd.conf` (`/etc/i2pd/i2pd.conf`
with the Debian and Ubuntu package). `bandwidth` belongs at the top of the file,
before the first section:

```ini
bandwidth = P

[i2cp]
enabled = true
address = 127.0.0.1
port = 7654
```

If the file already has these lines, change them there instead of adding them
again. Then restart i2pd, with `sudo systemctl restart i2pd` on Debian or Ubuntu.
One i2pd serves both programs, and whatever else uses it.

If you would rather keep i2pd's default bandwidth, set `send.rate = 16` in the
configuration of the Tegami program instead, so that i2pd does not have to drop
packets. Sending is then slower.

## tegami-mail

For i2pd, or for Java I2P if you do not want the plugin.

1. Set up the router: [i2pd as above](#setting-up-i2pd). In Java I2P, see
   Configure → Clients → "I2P Client Interface".
2. On Debian or Ubuntu, install the `.deb` with
   `sudo apt install ./tegami-mail_VERSION-1_all.deb` and start **Tegami** from
   the menu, or `tegami-mail` in a terminal. On Windows, unpack the zip and start
   `tegami-mail.exe`; Java is inside.
3. The page opens in your browser. Choose a password. **Nobody can reset it.**
4. Wait for some peers, as above.

To open the page again later, start tegami-mail once more; the page opened
last is the one that works. **Quit** stops it. Mail is fetched only while it
runs and is unlocked.

While it runs, locked or not, it is also a node: it keeps packets for others as
`tegami-node` does. You need no `tegami-node` beside it. **To help the network,
lock it instead of quitting when you are done.** If you have a computer that is
always on, such as a small server, a [`tegami-node`](#running-a-node) there helps
even more.

It works without a configuration file. To change something, such as `send.rate`,
make `~/.config/tegami-mail.conf`, or `%LOCALAPPDATA%\Tegami\tegami-mail.conf` on
Windows; [the example](../tegami-mail/src/dist/tegami-mail.conf.example) lists
the settings.

## Android

For Android 8.0 or later. **On Android 11 and before, take 0.6.1 or later**: from 0.5.0 to 0.6.0 the app ended there as soon as it
showed the inbox.

1. Install one of the two routers, and start it: [I2P](https://i2p.net/) or [i2pd](https://i2pd.website/).
2. Let other apps in, which both routers forbid at first. In I2P, open **Settings → Advanced**, turn on "I2CP interface" and
   restart the router. In i2pd, turn on I2CP in its settings and restart it.
3. Install `tegami-android-VERSION.apk`. Android asks whether you allow apps from where you downloaded it.
4. Open Tegami. It looks for the router, lets you choose a password or go without one, and then makes your address.

The names differ a little from those below: your identities are in the list at the top of the inbox, and
**Your address** there has the QR code, the reserve key and **Replace the key**.

- The app looks for mail every hour, and every two minutes while you look at it. **Settings** changes that. Android decides when exactly,
  and waits longer while the phone lies unused.
- With a password, nothing arrives after a restart of the phone until you have opened Tegami once. A notification says so.
- To go on with another phone, or from a phone to a computer, see "Move to another device" [below](#good-to-know).

## Your first mail

The pictures show `tegami-mail`. The plugin's page is the same, inside the router
console and without the **Quit** button.

**1. Choose a password.** It locks your mail and keys on this computer. There is no
"forgot my password".

![The first page: "Welcome to Tegami", a note on what is hidden, and two fields for the password](images/welcome.png)

**2. Make an address.** Under **Identities**, type a name and press **New identity**.
**Copy address** copies it, to give to the people who should write to you. "Key bundle
published" means that others can write to you now; it takes a minute or so.

![The page Identities, with an identity called Alice, her address, and buttons for the reserve key and for replacing the key](images/identity.png)

**3. Write.** Press **Write**, paste the other person's address under **To**, and send.
If you keep them under **Contacts**, you can choose them by name.

![The page Write: from Alice, to the address of Bob, with a subject and a message](images/write.png)

**4. Wait a little.** Under **Sent** the mail goes from `sending` to `sent`. It usually
takes some minutes to arrive; one with large attachments can take an hour. **Sent** shows
how many of its parts are stored, and **Stop sending** stops it.

![The page Sent: three mails to Bob, all of them "sent"](images/sent.png)

**5. Read.** On the other side it appears in the **Inbox** by itself, or sooner with
**Check now**. **Reply** answers.

![Bob's inbox: a mail from Alice, one that is anonymous, and one from an unknown sender](images/inbox.png)

The inbox shows who a mail is from:

- **a name** you gave to an address in your contacts;
- **Unknown sender**: signed, but by an address that is not in your contacts;
- **Anonymous**: not signed, so nobody can tell who wrote it.

### Nobody to write to?

Write to the test address. A program there answers by itself, in English and Japanese. From 0.6.2, **Write to the test address** is
in the empty inbox and with your addresses; before that, copy it from here:

```
tg1ak6eupqhan54ayjgefyfar7fapzplv7docsai7zuzckph4hcbhq5bcmgtrfa@tegami
```

Leave **Sign** ticked, for it cannot answer an anonymous mail. The answer usually comes after some
minutes, from **Unknown sender**. It shows that your mail went out and that mail reaches you, and
says when yours came and how large it was. If you attached files, compare their SHA-256 to see
that they arrived whole. It takes about 100 KB, also after it has answered you.

- **Send nothing there that matters.** The author runs it. Your mail is deleted once the answer has
  gone out, and no person reads it, but the author could, and could see your address. If nobody
  should know that address, make another identity for the test.
- It answers up to five mails a day from one address, and it can be down. If nothing comes within an
  hour, see [When something goes wrong](#when-something-goes-wrong).

You can also make a second identity and write to that, or ask where you heard of Tegami. An
address posted in public is tied to the name you post it under, so make one just for that.

### Good to know

- **QR code**, next to an identity, shows its address for a phone to read; the
  list under **To** takes the address from your contacts.
- **Cc and Bcc** open more fields. Blind copies (Bcc) go out up to 15 minutes later, so that
  the nodes cannot easily tell who got the same mail.
- Untick **Sign** to write anonymously. The recipient then sees no sender, and
  cannot answer. See also [the questions below](#how-do-you-prevent-abuse-of-anonymous-mail).
- The first mail to someone carries about 100 KB of attachments. More fits once
  they have answered.
- The inbox says when Tegami **last looked for mail** (from 0.6.2): what was sent later is not there yet. That time is of a look that
  got through to all mailboxes. With several addresses, the number of unread mails is beside each of them.
- **Photos** often say where and when they were taken, and with which camera. From 0.6.2 Tegami tells you when you attach
  one, and takes it out before sending unless you untick that. The picture itself is not changed. It knows JPEG, PNG, WebP, HEIC and AVIF;
  of videos and raw pictures it can only tell that they name a place. It looks neither into documents, which may name their author, nor at
  file names, nor at what you send with Thunderbird or another mail program.
- `delivered` can take some seven hours to show, though the mail has long
  arrived: the recipient's side waits before it deletes.
- The network keeps mail for 100 days. It is fetched only while Tegami is
  unlocked.
- **Settings → Privacy** shows whether relays are in use.
- To use Thunderbird or another mail program, see **Settings → Mail programs**
  and [these notes](milestones/m8.md#setting-up-a-mail-program).
- Your keys and mail are in `tegami/` in the router's configuration directory, or
  for tegami-mail in `~/.local/share/tegami` or `%LOCALAPPDATA%\Tegami`.
- **Make a backup** now and then: **Settings → Save a backup** (from 0.5.0) puts everything in one
  encrypted file, which opens with your password. Keep it on another device. With 0.4.0 and
  before, stop Tegami and copy the directory above.
- **Write down the reserve key** (from 0.5.3): **Identities → Write down the reserve key**. If this
  computer is lost, or somebody steals your keys, it lets you keep your address. The copy has to be made
  before you need it. Keep it on paper, away from
  the computer, and show it to nobody: **whoever has it can take your address over**. It does not
  open your mail, so it does not replace a backup.
- **If somebody may have your keys** (from 0.6.0): **Identities → Replace the key**. Your address stays. It gets new keys,
  and whoever has the old ones can no longer sign mail as you or read what is sent to the new ones. Tegami asks whom you want to tell.
  Change your password as well, and make a new backup.
- **If all you have left is the copy of the reserve key** (from 0.6.0): install Tegami and choose **Identities → Get an address back
  with its reserve key**. Mail that was sent to the old keys is lost, and so are your contacts. If you have a backup, use that instead.
- **Do not use one address on two devices.** Whichever fetches a mail first takes it off the network.
  To go on with another device, use **Settings → Move to another device** (from 0.5.0) and choose
  the file on the first page there.
- Mail you delete is in the **Trash** until you empty it, also if you delete it in a mail program
  (from 0.5.0).
- What you write is kept under **Drafts** until you send it, but for attachments, and the inbox can be
  searched (from 0.5.0).
- The page is in your browser's language if it has it, so far English or Japanese; the list
  at the top changes it (from 0.5.0). [You can add yours](translating.md).

## Questions

### Can someone else send mail in my name?

Not from your address. Tegami signs your mail with a secret key that never leaves
your computer, and your address is made from the public half of that key. The recipient's
Tegami checks that the two belong together. Nobody can make a signature that fits your
address without the key, not even those who run the nodes.

But a *name* is only a label, and anybody can call themselves "Alice". So Tegami shows
the name from your contacts, not the one the sender claims. If a stranger uses the name of one
of your contacts, it warns you:

![A mail from "Alice" at another address, with the warning "It may be someone else"](images/warning.png)

What you have to do yourself: get someone's address from them in a way you trust, such as in
person or on their website, and then keep it in your contacts. And whoever gets hold of
your unlocked computer, or of your files and your password, can write as you.

### How do you prevent abuse of anonymous mail?

We cannot prevent it altogether. Nobody can read the mail on its way, so nobody can filter it
there, and nobody can find out for you who sent an anonymous one. What there is:

- **Strangers need your address first.** There is no public list of addresses, though those
  who run nodes can see addresses of people whose public keys they keep.
- **Every mail costs work.** The sender's computer has to solve a small puzzle for each
  piece of a mail. For one mail you do not notice it; for a flood it adds up. It slows
  spammers down, but does not stop one with strong hardware.
- **There are limits.** An anonymous mail, like the first mail to anybody, holds about 100 KB
  of attachments, not more.
- **You see what it is.** Anonymous mail is marked **Anonymous** in the inbox. Nothing in it
  proves who wrote it, whatever it says.
- **You can block a sender** (from 0.5.0): open a mail from them and press **Block sender**.
  Their mail is then deleted when it arrives, and they are not told. But an address costs nothing,
  so they can make another.
- **You can refuse anonymous mail** (from 0.5.0), for each identity: **Identities**, **Unwanted
  mail**. There you can also ask strangers for more work, if you get much junk.
- **You can walk away.** Use one address for the public and another for friends. If the public
  one attracts abuse, delete that identity and make a new one.

There is no filter that recognizes spam.

### Can I write to ordinary e-mail addresses, such as Gmail?

No, only to Tegami addresses. A bridge would have to be a server that can read the mail.
But you can use both in one mail program, such as Thunderbird: see
[these notes](milestones/m8.md#setting-up-a-mail-program).

### What is on my computer for others?

Locked pieces of other people's mail, which neither you nor Tegami can open, for at most
100 days. You cannot tell whose they are or what they say.

### What if I forget my password or lose my computer?

There is nobody who could give them back to you. What helps is what you made before:

- **A [backup](#good-to-know), and its password.** Install Tegami on the new computer and choose the file on its first page (from
  0.5.0). You have the same addresses again, and all mail but what came after the backup.
- **The copy of the [reserve key](#good-to-know)** (from 0.6.0). It brings back the address it belongs to, with new keys, but
  neither your mail nor your contacts.

With neither of them, your mail and your addresses are gone.

## Running a node

`tegami-node` keeps packets and relays for others. It has no mailbox and no
screen, and works with Java I2P and i2pd.

**The router** has to offer I2CP on `127.0.0.1:7654`. For i2pd, see
[Setting up i2pd](#setting-up-i2pd); in Java I2P, Configure → Clients → "I2P
Client Interface".

**Debian or Ubuntu:**

```sh
sudo apt install ./tegami-node_VERSION-1_all.deb
curl http://127.0.0.1:7673/status
```

It starts by itself, now and after a reboot. The configuration is
`/etc/tegami/tegami.conf`, the log `journalctl -u tegami-node`.

**Windows:** unpack `tegami-node-VERSION-windows-x64.zip` and follow
`windows/README.txt`. No Java is needed.

The package brings the list of built-in nodes since 0.5.0. If you set up the service with
0.4.0 or before, its configuration does not know of it yet: see "To update" in
`windows/README.txt`.

## tegami-mail and tegami-node together

They can run on one computer, at the same time and on the same router, with
nothing to change:

| | `tegami-mail` | `tegami-node` |
| --- | --- | --- |
| Runs | when you start it, as you | always, as a service |
| Port on 127.0.0.1 | 7674, and 2525 and 1143 for mail programs | 7673 |
| Data on Debian or Ubuntu | `~/.local/share/tegami` | `/var/lib/tegami-node` |
| I2P destination | its own | its own |

It is worth it only if the computer stays on, and you want to support the network
also while `tegami-mail` is closed or after a restart. On a computer that is
switched off every day, `tegami-mail` alone does as much: the network needs nodes
that stay, on different computers, more than two on one.

With i2pd, raise the bandwidth as above: the two share it. If you limit them with `send.rate` instead, it is the sum of the two
that has to stay below i2pd's limit.

**Do not keep an address that has to stay anonymous on the computer of a
[built-in node](#becoming-a-built-in-node).** Who runs a built-in node is public.
Two programs on one computer go away and come back together, whenever it or its
router restarts, and somebody who watches for long can conclude that they belong
together. Use another computer with its own router for such an address. For an
address that is public under the same name anyway, it does not matter.

**The plugin and `tegami-mail`** use the same ports for mail programs. To run
both on one computer, give `tegami-mail` others with `smtp.port` and `imap.port`
in its configuration, or `0` to turn them off.

## Becoming a built-in node

Built-in nodes are the ones a new installation contacts first, and for now they
also keep a copy of everything. If your router runs day and night, yours could
be one. The more people run them, the less depends on any one of them.

You need a machine that stays up, `tegami-node` running for a week or so
without trouble, and the will to keep it updated while the protocol is young.

1. Back up `node.key` and `relay.keys`. They decide the node's destination and the key it is known by, and lost ones cannot
   be replaced. **Never send them to anyone.** On Debian they are in
   `/var/lib/tegami-node/`.
   When you update or move the node, take its data directory along. With an empty one it becomes another node, and the one in the
   list is gone. From 0.6.2 the log warns of new keys, and `/status` has the node's number in the list as `builtinNumber`.
2. Send the content of `builtin-line.txt` (from 0.6.1), from the same directory, in an
   [issue](https://github.com/mhatta/i2p-tegami/issues), with the name to list
   you under. A pseudonym is fine.

A later release can then carry your node. The list is public.

## When something goes wrong

- **The releases page looks empty:** all releases are marked "Pre-release", and some
  places show only finished ones. Open
  [the full list](https://github.com/mhatta/i2p-tegami/releases), and look under "Assets".
  If there is really nothing, please open an issue.
- **The plugin does not install:** the `.crt` file is probably not in
  `certificates/plugin/`, or has another name.
- **`I2P: 0 peers`:** give the router ten minutes. If it stays, open an issue.
- **`I2P: not connected`:** the node cannot reach the router. Hold the pointer
  over the message to see the reason. With i2pd, I2CP is probably still off:
  see [Setting up i2pd](#setting-up-i2pd), and restart i2pd after the change.
- **Android: mail comes only while the app is open.** With a password, open Tegami once after each restart of the phone. If that is not it,
  Android may have put the *router* to sleep: exempt I2P or i2pd from battery optimization in the settings of Android.
- **The test address does not answer:** look under **Sent** whether your mail says `sent`, and whether it
  was signed: the test address takes no anonymous mail. If both are right, wait for another hour, for the test
  address may be down, and then open an issue.
- **Something else:** open an
  [issue](https://github.com/mhatta/i2p-tegami/issues), and say which version you
  have: it is at the end of **Settings**. For a weakness, please see
  [SECURITY.md](../SECURITY.md) instead.
