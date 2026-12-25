# Security

I2P-Tegami has had no outside review yet. Reports of weaknesses, in the
protocol as well as in the code, are very welcome.

## Reporting

Please do not open a public issue. Write to Masayuki Hatta
<mhatta@mhatta.org>, or use "Report a vulnerability" under the Security tab of
https://github.com/mhatta/i2p-tegami. If the mail itself should be
encrypted, say so first, without details, and we agree on a way.

Useful to know: the version, the router (Java I2P or i2pd) and its version,
what an attacker has to be able to do, and what they gain by it. Never send
your own store, keys or password.

You get an answer within a week. A fix comes out before the details do; if
that takes longer than 90 days, we talk about it. You are named in the
release notes unless you would rather not be.

## What is supported

Only the latest release. Before 1.0 there are no fixes for older ones.

## What is known

These are limits of the design or of a young network, not news.
[Section 10 of the specification](docs/spec/10-security.md) has more:

- While few nodes are known, or relays are off, storage nodes see which
  mailboxes a node reads, and when. While most nodes are run by one person,
  relays hide little from that person.
- Someone who runs many nodes can come to hold a mailbox, or many relays.
- Whoever can read the memory of the router, or runs code in it, can read an
  open mail store.
- A relay forgets after a day, or when restarted, which packets it has passed
  on, and could be given an old one again.
- The key of the node, not of the mail, is stored unencrypted.

## Is this file ours?

Plugins (`.su3`) are signed by `tegami@mail.i2p`. The router refuses one that
is not, or is damaged. A release also has `SHA256SUMS`, signed with the
maintainer's OpenPGP key.
