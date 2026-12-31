# 9. Parameters

Fixed for version 1; a node that uses other values does not interoperate:

| Name | Value | Meaning |
|---|---|---|
| `VERSION` | 1 | protocol version |
| `MAX_DGRAM` | 30720 | largest message, bytes |
| `EMAIL_SIZE` | 8192 | Email packet, bytes |
| `FRAGMENT_SIZE` | 6960 | fragment inside it, bytes |
| `BUNDLE_SIZE` | 6642 | key bundle, bytes |
| `BUNDLE_SIZE_REPLACED` | 6706 | key bundle after the signing key was replaced, bytes |
| `CERT_SIZE` | 18299 | certificate, bytes |
| `CERT_PARTS` | 3 | pieces it travels in |
| `RELAY_SIZE` | 16384 | relay request, bytes |
| `RETURN_DATA_SIZE` | 9216 | fetched data in a relay return, bytes |
| `RET_BLOCK_SIZE` | 1584 | block of the way back, bytes |
| `MAX_RET_HOPS` | 4 | blocks of the way back |
| `MAX_FRAGMENTS` | 3000 | fragments of a mail |
| `PUB_MAX_FRAGMENTS` | 16 | fragments of a mail to a public mailbox |
| `K` | 20 | nodes that store an item; bucket size |
| `INDEX_RESPONSE_MAX` | 100 | entries in one Index response |
| `POW_FLOOR` | 12 | least proof of work for an Email packet and an Index entry, bits |
| `BUNDLE_POW` | 18 | least proof of work for a key bundle, bits |
| `RETENTION` | 100 | days that items are kept |
| `BUNDLE_MAX_VALIDITY` | 90 | days between `FROM` and `UNTIL` |
| `BUNDLE_MAX_FUTURE` | 1 | days that `FROM` and `SINCE` may be ahead |
| `CERT_RETENTION` | 400 | days that a certificate is kept after it was last stored |

Choices of the reference implementation:

| Name | Value | Meaning |
|---|---|---|
| `ALPHA` | 10 | parallel requests in a lookup |
| `LOOKUP_PATHS` | 4 | separate paths of a lookup |
| `SIBLINGS` | 100 | sibling list |
| `REGION_SAMPLES` | 16 | lookups of random keys from which the size of the network is estimated |
| `REGION_NODES` | 80 | most nodes of a crowded region used besides the closest |
| `STORE_MIN_ACK` | 3 | nodes that must confirm a store |
| `POW_DEFAULT` | 16 | proof of work a bundle asks for, bits |
| `POW_MAX_SEND` | 20 | most proof of work a sender does, bits |
| `BETTER_TIME` | 1 | days that a second TIME must be later to count |
| `REQUEST_TIMEOUT` | 30 | seconds |
| `KEM_LIFETIME` | 30 | days that an encryption key is valid |
| `KEM_ROTATE_BEFORE` | 7 | days before the end that the next is made at the latest; half as many more at random |
| `BUNDLE_REPUBLISH` | 24 | hours |
| `PAIR_VALID` | 90 | days that a private mailbox is written to |
| `PAIR_REST` | 3 | days that one given up is read after the first mail in the new one |
| `NODE_KEY_LIFETIME` | 30 | days that a relay key is valid |
| `NODE_KEY_GRACE` | 7 | days that it is kept after that |
| `RELAY_SEEN` | 24 | hours that a relay remembers what it opened |
| `RELAY_MAX_DELAY` | 600 | seconds |
| `MAX_INDEX_ENTRIES` | 10000 | entries of a mailbox per storage node |

`SpecParametersTest` compares these tables with the code.
