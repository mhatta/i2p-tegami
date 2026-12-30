# 8. Mail

## 8.1. Message format

A message is MIME mail as in RFC 5322. Before sending, all headers but `From`,
`To`, `Cc`, `Subject`, `Date`, `Message-ID`, `In-Reply-To`, `References`,
`MIME-Version` and `Content-*` MUST be removed. `Date` SHOULD be cut to the
minute and given in `+0000`, and `Message-ID` be `<Base32(MSID)@tegami>`.

A mail without a signature is anonymous. The sender MUST remove `From`,
`In-Reply-To` and `References` from it, and MUST NOT use a private mailbox: only
one person knows that mailbox. (What the text gives away is up to its author.)

The recipient applies the same list of headers again. In a signed mail it MUST
replace the address in `From` by the one computed from `SSIGPK` and `SRH`; the display name
MAY stay, but nothing vouches for it. From an unsigned mail it MUST remove
`From`. It SHOULD then add

    X-Tegami-Signature: valid; signer=ADDR@tegami; ...
    X-Tegami-Signature: none; ...

and MUST have removed any such header that came with the mail.

## 8.2. Sending

1. Get the recipient's key bundle: one kept for at most 24 hours, or from the DHT.
   Check it as in [3.2](03-identities.md#32-key-bundles). If the DHT returns none,
   or one of VER 0x03 whose certificate cannot be found, a sender SHOULD ask once more, through other relays: anybody can
   make up such a bundle. If there is still none, or only one with a smaller `FROM`, it SHOULD go on with the one it has until
   `UNTIL`. If the bundle has VER 0x03, get the certificate it names, unless it is known already, and check it. Refuse
   a bundle of a key that is known to be replaced.
2. Take the private mailbox, if the mail is signed and the recipient gave one
   (8.4); else the public one. Its epoch is the current one.
3. Filter the headers, compress, split and seal, each fragment on its own.
4. For each fragment store the Email packet, with proof of work, and then its Index
   entry, with proof of work. Without relays, the entry MUST wait until the packet
   is stored; through relays, until the first relay took the packet. Repeat a store
   that failed, at growing intervals.

A sender who has replaced the signing key sets REPLACED in every signed mail, and SHOULD attach the certificate until
the recipient has answered with a mail to the new key; afterwards they know it. It SHOULD attach it again once the recipient
has a new encryption key, until they answer again: they may have gone back to a backup from before.

If the sender learns, on the way to the recipient's bundle, that the *recipient* has replaced the signing key, a mail that was
meant for the private mailbox MUST go to the public one instead (8.4).

If the user stops the sending, the client just stores no more. It MUST NOT delete the
fragments that are stored: deleted together, they would show the storage nodes that they
belong together. They expire like any other. A recipient gets the mail if all of them were
stored by then.

A mail to several people is sent to each of them separately, with an `MSID` of its
own for each copy. (With a common one, whoever has their copy first could send
another recipient a mail under it, and the real one would then be ignored.) No copy
SHOULD be sent unless the mail fits the mailbox of every recipient. A signed mail to
several that answers none SHOULD have one random ID in `References`, the same in all
copies: then mail programs show the answers together.

A copy MUST NOT name those who get a blind one (`Bcc`), and does not tell who gets
it that it is blind, but for the missing name. Blind copies SHOULD go out at random
times in the quarter of an hour after the others, not together with them (see
[10](10-security.md)). The reference implementation keeps copies that wait in its
store, and gives those that came due while it was stopped, or had no router, new times.

## 8.3. Receiving

At intervals the recipient reads its public mailbox, and each private one it gave
out, for every epoch from the last one it read (and at least yesterday) to
tomorrow. New mail is nearly always in today's, so the other days MAY be read less
often, but at least once an hour, and each time from an hour before to an hour after
midnight UTC. The interval SHOULD NOT depend on whether somebody is using the
program: it would tell the storage nodes. A phone, which cannot look often all day,
MAY look more often while the program is on the screen, but only through relays.
While a long mail is arriving in a private mailbox, the recipient MAY read that mailbox more often: the nodes that see it
are the ones it fetches the packets from, or that see so much traffic anyway. It MUST stop that some time after the last
fragment, for a correspondent can begin mail that never becomes whole. It MUST choose
the times for each mailbox at random and on their own: read in step, the mailboxes of two addresses show that they belong
together. The reference implementation reads it after 10 to 30 seconds each time, also while some packets are still being
fetched, until 15 minutes after the last fragment, and 540 times a day at the most.
In the public mailbox it asks with MINPOW set to its own bundle's `POW`,
and MUST ignore entries with less.

After it raised `POW` ([3.3](03-identities.md#33-rotation)), senders still use the bundle
they have, for up to 24 hours. So in the mailboxes up to and including that of the day after
the new bundle was published, the recipient SHOULD take what the bundle before asked for;
otherwise their mail is lost without anybody knowing. A lower `POW` counts at once.

A program with several addresses MUST treat each as if it were alone: what it has
fetched, or looked for in vain, for one address must not change what it asks for
another. Otherwise someone who puts one entry into the mailboxes of both can tell
from the requests that they belong together.

A long mail has thousands of entries, which stay in the mailbox for some hours after they
were read if deletions wait. So a recipient that reads only so many pages at a time
SHOULD NOT count those that brought mail or that it has dealt with before; the reference
implementation reads up to 10 pages that brought nothing, and 100 in all. If it stops
before the end, it has not read that day.

A mailbox for which no storage node answered has not been read, and MUST NOT be
taken for empty.

For each entry not seen before it

1. fetches the Email packet and checks `KEY`;
2. tries to open it with each of its encryption keys. The packet does not say
   which one, and MUST NOT;
3. saves the fragment, and then deletes the packet with `D` and the entry with
   `X`;
4. when all fragments are there, checks and assembles the mail.

If no key opens a packet it is not for this recipient, who leaves it alone and
does not try it again.

If the Email packet is not found, the recipient SHOULD try again for a day *by
its own clock*, at growing intervals, before it gives up. It MUST NOT decide
by the entry's TIME, which any storage node can make up.

A signed mail with REPLACED counts as signed only if the certificate comes with it, or is known from before. One without
REPLACED does not count if a certificate of its sender is known. In both cases the recipient MUST treat the mail as unsigned,
and SHOULD say so, and whom it names, for it may be a mail from before the key was replaced, or one from a thief. It MUST NOT
look for the certificate in the DHT because of a mail: anybody who knows both addresses could then send a mail with a made-up `SHC`, and
the storage nodes around the sender's `BKEY` would see when it is opened. The reference implementation adds

    X-Tegami-Signature: none; replaced-key; claimed=ADDR@tegami
    X-Tegami-Signature: none; no-certificate; claimed=ADDR@tegami

A second mail with an `MSID` that is there already MUST NOT replace the first.

A recipient MAY drop mail that its user does not want, such as that of a certain
signer, or all that is not signed. Who signed is known only when the mail is
complete. It SHOULD fetch and delete such mail exactly like any other (8.5), so that
neither the sender nor the storage nodes learn of it, and SHOULD ignore the `PAIRSEC` in
it.

## 8.4. Private mailboxes

An identity B makes a secret `P` for each correspondent A, and sends it in every
signed mail to A: `PAIRSEC` = `P`, and `PAIRFROM` = the first epoch it reads that
mailbox for. A MUST accept it only from a mail that carries B's valid signature.
B MAY leave it out, as a program does that answers whoever writes: it would have to read a mailbox for each
of them. Then A goes on writing to the public mailbox.

From the epoch PAIRFROM on, A writes to `MBX_pair(P, d)` as long as the last mail with `P` came no more than
90 days ago, and to the public mailbox after that. B reads the mailbox, from
`PAIRFROM` - 1 on, for 90 + 100 days after it last sent `P`.

Signed mail can come from any number of addresses, so A MUST limit how many secrets it
keeps, and SHOULD first drop those of senders it has never written to; mail to them goes
to the public mailbox again. The reference implementation keeps 10000.

**When a signing key is replaced**, whoever has the one before may have the secrets of both sides, too, and an owner who had only the
copy of the reserve key left has none of them. So

- the owner makes a new `P` for each correspondent, and offers it in the next mail. The one before is read for as long as
  they may still write to it: 90 + 100 days, or some days after their first mail in the new one;
- a correspondent who learns of the certificate MUST NOT write to the `P` they had from the owner any more, but to the public
  mailbox until they have another, and makes a new one for the owner as well.

## 8.5. Deletion and delivery

The sender knows the `KEY` and `DV` of what it sent, and can ask with `Y`, or `G`
with DTYP `T`, whether the recipient deleted it, that is, got it. As that also
tells when the recipient was there, a recipient SHOULD wait a random time, up
to 6 hours, before deleting; and a sender's program SHOULD NOT ask unless its
user wants it to.

## 8.6. Local interfaces

SMTP and IMAP listen on 127.0.0.1 only. They MUST NOT take a password before
STARTTLS, nor take commands that arrived together with it. SMTP accepts only
addresses of the form `ADDR@tegami`, and relays nothing to the Internet.
