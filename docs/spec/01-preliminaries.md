# 1. Preliminaries

## 1.1. Notation and encoding

MUST, MUST NOT, SHOULD, SHOULD NOT and MAY are used as in RFC 2119.

| Notation | Meaning |
|---|---|
| `a \| b` | concatenation |
| `[N]` | a field of N bytes |
| `u8`, `u16`, `u32`, `u64` | unsigned integers, big-endian |
| `H(label, x)` | SHA-256(label \| x); the label is ASCII, with no terminator |
| `x[0:n]` | the first n bytes of x |
| `"..."` | the ASCII bytes of the string |

Times are Unix time in milliseconds, as `u64`. A value with the top bit set is
malformed.

An epoch is a UTC day: `floor(time / 86400000)`, as `u32`.

Base32 is RFC 4648 with the lower-case alphabet and no padding. Decoders MUST
reject padding, characters outside the alphabet and non-zero trailing bits.

A parser MUST check every length against what is left of the packet, and
against the limit for that field, before it allocates memory. Bytes left over
after the last field make a packet malformed, unless the text says otherwise.
Comparisons of secrets MUST take constant time.

## 1.2. Overview

Tegami is mail without servers. All nodes together form a Kademlia DHT over
I2P. A sender encrypts a mail to the recipient, cuts it into packets of equal
size, stores them in the DHT, and stores a pointer to each in the recipient's
*mailbox*, a DHT key that changes every day. The recipient reads the mailbox
when convenient, fetches the packets, and asks for their deletion. Sender and
recipient need not be online at the same time.

| Term | Meaning |
|---|---|
| node | one running program with one I2P destination |
| identity | the long-term keys behind one mail address; a node can have several |
| key bundle | an identity's current public keys, signed; the address is a hash of the first signing keys and the reserve key |
| certificate | says that an identity has replaced its signing key; signed with its reserve key |
| storage node | a node that keeps a packet because its ID is close to the packet's key |
| relay | a node that passes a request on for another |
| public mailbox | a mailbox that anyone who knows the address can compute |
| private mailbox | a mailbox that only one correspondent can compute |

## 1.3. Threat model

The adversary can run some of the storage nodes and relays, watch part of the
network, keep every ciphertext it sees and have a quantum computer later.
Against it Tegami tries to protect

- what a mail says;
- who writes to whom, from storage nodes and relays;
- that a signed mail comes from the address it names;
- that a mail arrives although some storage nodes drop it.

It does not protect against

- an adversary who sees the whole network; I2P does not either;
- somebody who controls the sender's or the recipient's computer;
- a recipient who passes a mail on;
- an adversary who runs most of the nodes. While the network is small this is
  easy, and the author runs the built-in nodes: see [section 10](10-security.md).
