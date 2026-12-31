# 6. The DHT

## 6.1. Routing

The DHT is Kademlia with 256-bit keys, the XOR metric and the sibling list of
S/Kademlia. `K` (bucket size, and the number of nodes that store an item) is
20, `ALPHA` 10, and the sibling list has 100 entries. In a network of fewer than
20 nodes every node stores everything.

A lookup sends `F` to up to `ALPHA` of the closest nodes known at a time, until
the `K` closest that answered do not change any more, or for 5 minutes. A node
that did not answer is not asked again in the same lookup.

A node that lies names only its friends, and a lookup that follows it never hears of the others. So a lookup SHOULD
go along several paths, as in S/Kademlia: each begins with other nodes, no node is asked for two of them, and what a node
answers counts only for the path it was asked for. Each goes on until the `K` closest nodes *it* knows have answered, whoever
asked them. The result is the `K` closest of each path. Where nobody lies these are the same nodes, and it costs little
more than one path. The reference implementation uses four.

Datagrams get lost, so a node SHOULD NOT wait for every answer: after 10 seconds, or
after about twice the time the others took once most have answered, it goes on
without the missing ones, and still uses an answer that comes late. When it asks the
`K` closest nodes for something, "most" is three quarters of them, one anchor among
them if there are any.

A peer that failed three times in a row is dropped, and one that failed is left
alone for 2, 4, 8, ... minutes. A datagram that was lost looks the same, and after
many requests at once nearly all peers can be left alone: a lookup that has fewer
than `ALPHA` others, or in which nobody else answers, MUST ask them all the same. Buckets are refreshed every hour.

A new node sends `A` to the built-in nodes, whose destinations come with the
program, and SHOULD come with their `NKH` ([4.2](04-nodes.md#42-node-ids-and-records)), and then looks up its own ID.

## 6.2. Storing

A node finds the `K` closest nodes and sends `S` to all of them, to others in their region if the key is crowded, and to
the anchors ([6.8](#68-crowded-keys-and-anchors)). A store succeeded when min(3, number of closest nodes
found) nodes answered with status 0 or 7.

## 6.3. TIME

A storage node treats the TIME of an `E`, or of an Index entry, like this,
whether it comes from a sender or from another storage node:

- 0, or a time in the future, becomes the time of receipt;
- an earlier time is kept, so that replication does not keep items longer;
- if `RETENTION` has passed since, the item is refused with status 3.

## 6.4. What a storage node checks

It MUST do the following when it gets an `S`.

**Email packet.** Check the length and `KEY`, else status 3, and the proof of
work: status 4 if it is invalid, 5 if its difficulty is below `POW_FLOOR`. If there is a
deletion record for `KEY` whose `DA` matches the packet's `DV`: status 7. If it
holds the packet already: take over a TIME that is more than one day later than
its own, with status 0; else status 7.

**Index entry.** Check the proof of work: status 4 if it is invalid, 5 if its
difficulty is below `POW_FLOOR`. If there is a deletion record for `KEY` whose
`DA` matches the entry's `DV`: status 7. If the mailbox has an entry with the
same `KEY` *and* `DV`:

- if the new one has more difficulty, take its POW;
- if its TIME is more than one day later, take its TIME;
- status 0 if anything changed, else 7.

Entries with the same `KEY` and different `DV` are kept side by side.

> Whoever sees an Email packet knows the `KEY` and `DV` of the entry that will
> follow it, and can store that entry first: without proof of work, so that the
> recipient ignores it, or with a TIME about to expire. This is why an entry must
> be open to improvement, and why the comparison includes `DV`.

**Key bundle.** Check it as in [3.2](03-identities.md#32-key-bundles), and refuse
it if its work is too little or wrong, `FROM` is more than one day in the future, or
`UNTIL` has passed. Of two bundles for one
`BKEY`, keep the one with the larger `FROM`; status 7 for the other. If the node holds a certificate for `BKEY`, refuse a
bundle of VER 0x02, with status 3: its key was replaced, perhaps because it was stolen. Take one of VER 0x03 only if
the node holds the certificate with its `HC`; without it, answer status 2, and whoever stores the bundle stores the certificate
first.

**Part of a certificate.** Check its hash, its proof of work as for a key bundle, and that `SINCE` is not more than one day in
the future. If the node holds a certificate for `BKEY` whose `SINCE` is the same or larger: status 7. Else keep the part, with
status 0, until all three are there, but only for a while and only so many (10 minutes, 256 certificates, and 8 of one address in the reference
implementation). Then check the certificate, and that its address belongs to `BKEY`: status 3 if not. A valid one takes the place
of an older one, and the bundle held for `BKEY` is deleted.

A node MUST limit what it stores, and answers status 6 when it is full. If a
mailbox is full (10000 entries in the reference implementation), a new entry
with more difficulty than the weakest one takes its place; among the weakest
the oldest goes first.

Email packets and Index entries are kept for `RETENTION` from TIME, deletion
records for `RETENTION` from the deletion, and bundles SHOULD be dropped
at `UNTIL`: nobody may use them after that. A certificate is kept for `CERT_RETENTION` after it was last stored.

## 6.5. Retrieving

`Q` for `E` or `B` returns the packet or status 2. The one who asks MUST check
the packet by itself. Of several bundles it takes the one with the largest
`FROM`.

`Q` for `C` returns one part of a certificate, or status 2: `KEY` is the `BKEY` of the address, `MINPOW` the number of the part,
`BTIME` 0, and the `BKEY` of the request the `HC` of the certificate.

`Q` for `I` returns at most 100 entries: those with a difficulty of at least
`MINPOW` which come after the cursor (`BTIME`, `BKEY`), newest first; among
equal times the larger `KEY` first. An entry comes after the cursor if its TIME
is smaller, or equal and its `KEY` smaller. A cursor of zeros means from the
newest.

A reader asks all `K` nodes and the anchors, and merges the answers. If several entries for one
`KEY` differ, it SHOULD take the one with the most difficulty, then the latest.
If some node returned 100 entries, there may be more: the next cursor is
the newest among the last entries of such full answers, so that nothing is
skipped.

## 6.6. Deleting

`D` and `X` carry `DA`, which only the recipient learns, by opening the packet.
A storage node MUST delete an item only if `H("tegami/dv/v1", DA)` is its `DV`.
It then keeps a deletion record (`KEY`, `DA`, time).

There is one record per `KEY`. A record proven by the Email packet itself
replaces one with another `DA`, which can only come from a made-up Index entry.

The answers are 0 for deleted now or before, 2 for unknown, 3 for a `DA` that does
not match. For an `X` with several items: 3 if any does not match, else 0 if any
was deleted, else 2.

`Y` returns the record for `KEY` in a `T`, or status 2. The one who asks MUST
check `DA` against the `DV` it knows.

## 6.7. Replication

Every hour, give or take five minutes, a node looks up its own ID, and then for
each Email packet and Index entry it holds:

1. asks the `K` nodes closest to the item's DHT key with `Y`;
2. if one returns a record whose `DA` matches: deletes its own copy, records the
   deletion with the time in the record, and sends `D` or `X` to those that had
   no record;
3. else sends them the item with `S`, with its TIME.

Key bundles are sent without step 1, and certificates, too, but once a day only. If a node answers a bundle of VER 0x03 with
status 2, it gets the certificate and then the bundle again. A node that is no longer among the closest
MAY keep an item until it expires.

## 6.8. Crowded keys, and anchors

Whoever puts `K` nodes closer to a key than all others can make what is stored
there disappear. In a network of 100 nodes, trying about 2000 destinations is
enough. There are two defences.

**The region of a key** is the part of the key space around it in which `K` nodes are expected: all keys closer to it than

    R = 2^256 K / N

where `N` is the number of nodes in the network. A node estimates `N` from lookups of random keys, for which nobody can
prepare: if the `K`-th closest node to a random key is at the distance `D`, then `N` is about `(K - 1) 2^256 / D`. Several such
values are needed, and one near the lower end SHOULD count: an attacker's nodes can only make a place look denser. The reference
implementation takes the lower quartile of 16. With the median, as in 0.6.0, somebody who filled the region of one key made the
network look several times larger to one node in some thirty, which then took the region for too small. If fewer than `K` nodes answer, they are all there are, and there is no region.

A key is *crowded* if its `K` closest nodes are all closer than `R/2`. Without an attacker that happens once in some 40
keys, with an estimate that is rather low. For a crowded key, whoever stores, retrieves, asks with `Y` or deletes SHOULD also use other nodes of the region, chosen at
random. It finds them by looking up a random key in each quarter of the region, since all that is known near the
key itself may be the attacker's. A node that replicates does the same with the nodes in its routing table. An attacker who wants to
hide something then has to fill the whole region, with so many nodes that hardly any of those picked at random is an honest one: some hundreds that
all answer, instead of `K`.

As long as `N` is not known, after the start, only the `K` closest nodes and the anchors are used.

**Anchors.** Everything that is stored, retrieved, asked about with `Y` or
deleted at the `K` closest nodes also goes to the built-in nodes of
[6.1](#61-routing), the *anchors*, whether they are close or not.

A sender SHOULD try an anchor that does not answer a second time, whatever the
others answer. A reader that asks a few nodes at a time SHOULD have an anchor, and one from the region of a crowded key,
among the first. Anchors that are away MUST NOT make a store fail.

Lookups do not treat anchors differently, and replication does not go to them:
they replicate like all other nodes what they hold.

Anchors are for a young network. They leave the built-in nodes with a copy of everything, and let those who run them
see more. They are to go once enough nodes use the regions, which programs do from 0.6.0 on: a store that comes
through a relay is as good as the relay that carries it out.
