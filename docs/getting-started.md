# Getting started

I2P-Tegami is mail without a mail server. Your I2P router runs a small node;
all the nodes together keep encrypted mail until its recipient fetches it.
There is no account to register: you make an address on your own computer.

## Before you start

This is an early, 0.x release, and the network is tiny.

- **Do not count on anonymity yet.** The design aims at it, but it needs many
  nodes run by different people. Today there are four built-in nodes, all run
  by the author, who can see when packets of which size arrive for which
  mailbox. What the mail says is encrypted from end to end.
- Nobody outside the project has reviewed the protocol or the code.
- The protocol may change before 1.0, and then everyone has to update. 0.4.0 was such a
  change: it does not work together with 0.3.0, and everybody got a new address. If you
  come from 0.3.0, read [its notes](releases/0.4.0.md) before you update.

So try it with mail that does not matter.

## Which one do I want?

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

For Android there is an app (from 0.3.0), which needs I2P or i2pd on the same
device. The files are on the
[releases page](https://github.com/mhatta/i2p-tegami/releases).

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

## Your first mail

1. Under **Identities**, make an identity. It gets an address like
   `tg1…@tegami`. This is what you give to people.
2. Choose **Write**, paste someone's address, and send. Under **Sent** the mail
   goes from `sending` to `sent`.
3. It usually takes some minutes to arrive. The other side can look at once
   with **Check now**.

Nobody to write to? Make a second identity and write to that, or ask where you
heard of Tegami. An address posted in public is tied to the name you post it
under, so make one just for that.

Good to know:

- **QR code**, next to an identity, shows its address for a phone to read; the
  list under **To** takes the address from your contacts.
- **Cc and Bcc** open more fields. Blind copies (Bcc) go out up to 15 minutes later, so that
  the nodes cannot easily tell who got the same mail.
- Untick **Sign** to write anonymously. The recipient then sees no sender, and
  cannot answer.
- The first mail to someone carries about 100 KB of attachments. More fits once
  they have answered.
- `delivered` can take some seven hours to show, though the mail has long
  arrived: the recipient's side waits before it deletes.
- The network keeps mail for 100 days. It is fetched only while Tegami is
  unlocked.
- **Settings → Privacy** shows whether relays are in use.
- To use Thunderbird or another mail program, see **Settings → Mail programs**
  and [these notes](milestones/m8.md#setting-up-a-mail-program).
- Your keys and mail are in `tegami/` in the router's configuration directory, or
  for tegami-mail in `~/.local/share/tegami` or `%LOCALAPPDATA%\Tegami`.
  To back them up, stop the plugin and copy that directory.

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

The Windows package of 0.4.0 and before lacks the list of built-in nodes, and without it
the node finds nobody. Download
[builtin-nodes.txt](https://github.com/mhatta/i2p-tegami/raw/v0.4.0/tegami-plugin/src/plugin/builtin-nodes.txt)
and put it next to the `tegami.conf` the node uses: in `conf\`, or in
`%ProgramData%\tegami-node\` if the node runs as a service. Then restart the node.
Later versions bring the list.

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

1. Back up `node.key`. It decides the node's destination, and a lost one cannot
   be replaced. **Never send it to anyone.** On Debian it is in
   `/var/lib/tegami-node/`.
2. Send the content of `destination.txt`, from the same directory, in an
   [issue](https://github.com/mhatta/i2p-tegami/issues), with the name to list
   you under. A pseudonym is fine.

A later release can then carry your node. The list is public.

## When something goes wrong

- **The plugin does not install:** the `.crt` file is probably not in
  `certificates/plugin/`, or has another name.
- **`I2P: 0 peers`:** give the router ten minutes. If it stays, open an issue.
- **`I2P: not connected`:** the node cannot reach the router. Hold the pointer
  over the message to see the reason. With i2pd, I2CP is probably still off:
  see [Setting up i2pd](#setting-up-i2pd), and restart i2pd after the change.
- **Something else:** open an
  [issue](https://github.com/mhatta/i2p-tegami/issues), and say which version you
  have: it is at the end of **Settings**. For a weakness, please see
  [SECURITY.md](../SECURITY.md) instead.
