# 10. Security considerations

What follows is known, and not solved in version 1.

**The network is small.** As long as there are fewer than `K` nodes, each stores
everything, and as long as most are run by one person, relays hide little from
that person. If too few relays are known for 90 seconds, the reference implementation
goes directly, unless told not to; storage nodes then see which node reads which mailbox.

**Sybil and eclipse attacks.** I2P destinations cost nothing, so someone can
make enough of them to surround a DHT key: a public mailbox can be computed for
days to come, and a key bundle's place never changes. Such a person can drop
or hide mail, though not read or forge it. Against that, a node also uses others in the region of a key that has more nodes near it
than chance would put there, its lookups go along separate paths ([6.1](06-dht.md#61-routing)), and for now the built-in nodes keep a copy of
everything ([6.8](06-dht.md#68-crowded-keys-and-anchors)). So hiding mail takes some hundreds of nodes
near the key instead of twenty, and the built-in nodes, too. That is dearer, but not out of reach: somebody who runs that many wins. *Watching* what is stored at a key and asked for takes only one node close to
it, and none of this helps against that; relays hide who asks. Through a relay, a store or a fetch is only as good as the program that
the last relay runs, and programs up to 0.5.3 know nothing of regions and paths.

**The public mailbox** can be watched by all who know the address: they see how
many packets of what age are in it, and link the days. Key bundles are public and
contain the signing keys, so storage nodes know the addresses of the bundles
they hold. This is what private mailboxes are for.

**Several addresses in one program.** The addresses themselves have nothing in
common, but one program reads the mailboxes of all of them at the same times, and
stops for all of them when it is closed. Someone who can watch several mailboxes,
as the operator of storage nodes near them can, may conclude after a while that they
belong together, with relays too. Without relays the same destination asks for
all of them, which says so at once. The key bundles of all of them are stored again at the same times, too.

Up to 0.5.3 no watching was needed: the reference implementation made the next encryption key of all addresses at the same
moment, and their bundles then had the same `FROM` to the millisecond ([3.3](03-identities.md#33-rotation)). It came to that when a store was
restored from a backup; the regular renewal would have begun in January 2027. Whoever kept such bundles can still tell.
After a restore the new keys now come 20 to 60 minutes apart ([A](a-local-storage.md)). That is no proof any more, but still a hint: few addresses
renew their keys long before they have to, and these do so within hours of each other. If
the signing keys of several addresses are replaced one after the other, their certificates say so with `SINCE`.

**Sizes and times.** All Email packets have one size, but the number of entries
that arrive together shows how long a mail is. The certificate of a sender who has replaced the signing key adds two or three
packets to each mail until the recipient has answered. Who has replaced a key is public, and there may be few of
them: a short mail of four packets is then likely to be from one of these. `SLEN` in `R` and `DLEN` in `K`
differ from hop to hop, and can tell a relay its place in the path.

**Several recipients.** Copies for those under `To` and `Cc` are sent together. Who
runs storage nodes near their mailboxes sees entries of the same number arrive at
the same time, and can guess that they got the same mail, though not from whom.
Blind copies that go out later are harder to connect, but not on a network with
little mail, nor when the mail has an unusual length.

**Relays** can drop what they carry. A relay that fetches can say that it found
nothing; the reader notices no difference and asks again later, through others.
A relay sends in its own name what others ask for, up to its limits, so load can
be put on storage nodes through it.

**Replays through relays.** A relay forgets after 24 hours, or when it is
restarted, what it opened, but keeps its key for up to 37 days. Someone who
recorded an `R` or `K` can then send it once more and see where the next packet
goes; in the case of `K` two answers are encrypted with one key and nonce.

**Quantum computers, and other ways to break elliptic curves.** The contents of mail, and signatures on mail and
bundles, do not rest on classical cryptography alone: the address commits to both signing keys. The authentication of I2P
datagrams and destinations rests on Ed25519 alone. Whoever can forge that can pose as any node, a built-in one, too:
answer for it, say that there is no mail, and see what it would have been asked. Mail that is left with such a node stays closed.

Node records are in between. Their signature has both halves, but only Ed25519 ties the ML-DSA key to the destination
([4.2](04-nodes.md#42-node-ids-and-records)). A forger can therefore not become a relay in the place of a node whose key is in the list of
built-in nodes, or was seen before, and cannot open what is sealed to its true relay key. But they can in the place of a node at first
sight, and then open the layers meant for it; with all relays of a path they learn who asks for what. A node that others have
met only in its forged form is refused by them later, when it answers itself. The reference implementation did not compare the keys at all up to 0.6.0.

**Changed addresses.** Nothing tells the recipient that a new address belongs to someone
they know, not even when an identity moved from an address of version 0x01 to one of
0x02. Anyone can claim it under any name, so addresses have to be exchanged in a way that is
trusted for other reasons. Whoever has the key bundles of both versions sees that they
have the same signing key.

**A stolen signing key** can be used until its owner replaces it ([3.4](03-identities.md#34-replaced-signing-keys)). The thief of a whole store
also opens all that was sealed to the encryption keys in it, for as long as it is in the network, and mail that others go on sealing
to them until they learn of the new ones, which can take a day. Even then
the thief can write to those who have not heard of it: a recipient learns of the certificate from the owner's next mail or bundle, and
does not look for it. Storage nodes that never got the certificate, or say so, still hand out a bundle of the old key.
Who has the reserve key, too, has the address for good, and nobody can tell the two apart. So it
SHOULD be kept elsewhere ([3.5](03-identities.md#35-the-copy-of-a-reserve-key)). The reference implementation keeps it in the same store
until the user has made a copy and asks for it to be erased.

A thief of the files also has the node's own keys, which are not encrypted ([A](a-local-storage.md)): its destination, and those it relays
with. The thief can see when that node is there, take its place, and open what is relayed through it. Replacing the
signing key of an address does not change them. That takes a new node: without `node.key` and `relay.keys` the program makes new ones. Both have to go: with a new `relay.keys` alone,
others refuse the node as a relay.

**Telling others of a replaced key** shows the storage nodes as many mails as there are people to tell. The reference
implementation asks its user whom to tell, and spreads the mails over a day. Whoever is told also gets to know that something happened.

**A replaced key can be seen.** The bundle of such an identity has another version and size, and its certificate is public and says
when the key was replaced. `KH` and `RPK` in it show nothing that the address did not commit to.

**Signatures cannot be denied.** The recipient of a signed mail can prove to
others who wrote it. Whoever does not want that has to write anonymously.

**Spam and floods.** The proof of work a bundle asks for by default, 16 bits,
takes a PC some 30 milliseconds, and `POW_FLOOR` two. They make a flood dearer,
but do not stop someone with graphics cards. A storage node takes 100,000 Email
packets; at the floor that is 400 million hashes, minutes on one PC. It takes as many key
bundles, at 26 billion hashes: hours on a PC, but seconds on a few graphics cards. A
node that is full takes no bundle of a new identity until others end, after at most 90
days.

**Deletion.** Storage nodes may ignore it. What they keep stays encrypted, and
cannot be opened by anyone once the recipient has erased the key.

**Made-up deletion records.** A storage node that has no copy of an Email packet
cannot tell which of two `DA` for its `KEY` is real, and keeps the first. The
worst that follows is that an entry its owner has deleted comes back by
replication; the owner ignores it, and it expires.
