# Getting started

I2P-Tegami is mail without a mail server. Your I2P router runs a small node;
all the nodes together keep encrypted mail until its recipient fetches it.
There is no account to register: you make an address on your own computer.

## Before you start

This is an early, 0.x release, and the network is tiny.

- **Do not count on anonymity yet.** The design aims at it, but it needs many
  nodes run by different people. Today there are three built-in nodes, all run
  by the author, who can see when packets of which size arrive for which
  mailbox. What the mail says is encrypted from end to end.
- Nobody outside the project has reviewed the protocol or the code.
- The protocol may change before 1.0, and then everyone has to update.

So try it with mail that does not matter.

## Which one do I want?

| | Plugin | `tegami-mail` (from 0.3.0) | `tegami-node` |
| --- | --- | --- | --- |
| Read and write mail | yes | yes | no |
| Supports the network | yes | while it runs | yes |
| Screen | in the router console | in the browser | none |
| Router | Java I2P 2.9.0 or later | i2pd or Java I2P | Java I2P or i2pd |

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

## tegami-mail, for i2pd

1. Turn on I2CP in the router. For i2pd, in `i2pd.conf`:

   ```
   [i2cp]
   enabled = true
   ```

   Then restart it. i2pd is slow by default; `bandwidth = P` helps.
2. On Debian or Ubuntu, install the `.deb` with
   `sudo apt install ./tegami-mail_VERSION-1_all.deb` and start **Tegami** from
   the menu, or `tegami-mail` in a terminal. On Windows, unpack the zip and start
   `tegami-mail.exe`; Java is inside.
3. The page opens in your browser. Choose a password. **Nobody can reset it.**
4. Wait for some peers, as above.

To open the page again later, start tegami-mail once more; the page opened
last is the one that works. **Quit** stops it. Mail is fetched only while it
runs and is unlocked.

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

**The router** has to offer I2CP on `127.0.0.1:7654`. In Java I2P, see
Configure → Clients → "I2P Client Interface". i2pd has it off by default: turn
it on in `i2pd.conf`, and give i2pd more than its default 32 KB/s. `bandwidth`
belongs at the top of the file, before the first section:

```ini
bandwidth = P

[i2cp]
enabled = true
address = 127.0.0.1
port = 7654
```

If you would rather keep i2pd's default bandwidth, set `send.rate = 16` in the
node's own configuration instead.

**Debian or Ubuntu:**

```sh
sudo apt install ./tegami-node_VERSION-1_all.deb
curl http://127.0.0.1:7673/status
```

It starts by itself, now and after a reboot. The configuration is
`/etc/tegami/tegami.conf`, the log `journalctl -u tegami-node`.

**Windows:** unpack `tegami-node-VERSION-windows-x64.zip` and follow
`windows/README.txt`. No Java is needed.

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
  over the message to see the reason.
- **Something else:** open an
  [issue](https://github.com/mhatta/i2p-tegami/issues). For a weakness, please
  see [SECURITY.md](../SECURITY.md) instead.
