# Measuring

`tegami-measure` comes with `tegami-node`. This page is about the two commands that measure the Tegami network that is in use;
`pow`, `datagram` and `dht` are in [milestones/m5.md](milestones/m5.md).

It needs Java 21 and an I2P router with I2CP on, as `tegami-node` does. It does not touch any mail store: it runs nodes of its own, with
new destinations, and made-up packets that nobody can open. These nodes do not relay for others, since they are
gone soon. What they stored they delete again. If you stop the program with Ctrl-C, up to a dozen packets of 8 KB stay in the
network until they expire.

## Each step by itself

    tegami-measure network --i2cp 127.0.0.1:7654 --builtin conf/builtin-nodes.txt --csv network.csv

It joins the network, waits until it knows enough relays, and then does ten rounds. In each it

1. asks five nodes something (`ask`), and looks a random key up (`lookup`);
2. stores an Email packet directly at the storage nodes, and fetches it (`store`, `fetch`): what everything else is compared with;
3. stores one through 1, 2, 3 and 4 relays, each time once, and sees whether and when it arrives (`relay-store`). `relay-taken` is the time until
   the first relay has it, which is all that the sender sees;
4. fetches through as many relays there, and as many back (`relay-fetch`);
5. stores and fetches as the mail programs do, through two relays: they look whether a store has arrived, and fetch
   through others if it takes long (`mail-store`, `mail-fetch`, `mail-index`).

A round takes several minutes. The times contain the random delay that each relay is asked for: up to 5 seconds for a store, and up to one second for a
fetch.

| Option | |
|---|---|
| `--rounds 10` | how many rounds |
| `--hops 1,2,3,4` | through how many relays. N of them each way need N + 1 that are known |
| `--dir DIR` | keeps the node's destination, peers and relays for the next run, which starts faster then; without it, each run is a new node |
| `--leave-out NAME` | does without this node; several names with commas. See below |
| `--csv FILE` | writes each measurement to this file at once, and adds to it if it is there |
| `--out FILE` | adds the report to this file, too |

### On a server that runs a node

Programs on one router reach each other without any tunnel, so that the node there answers much faster than all others, and
nearly always. Leave it out, and the measurement never asks it or stores with it:

    curl -s http://127.0.0.1:7673/status | grep -o '"destination":"[^"]*"' | head -1
    tegami-measure network --i2cp 127.0.0.1:7654 --builtin /usr/share/tegami-node/builtin-nodes.txt \
        --leave-out NAME.b32.i2p --csv network.csv

The first line shows the name. At least one other built-in node has to be there. Name every Tegami program on that router: `tegami-echo` and the others are nodes, too. For one without `/status`, this makes
the name from the file `node/destination.txt` in its data directory, which for the plugin is `tegami` in the router's configuration
directory (`/var/lib/i2p/i2p-config/tegami` with the Debian package):

    sudo cat /var/lib/tegami-echo/node/destination.txt | tr -- '~-' '/+' | base64 -d | openssl dgst -sha256 -binary | base32 -w0 | tr -d = | tr A-Z a-z; echo .b32.i2p

If that says `4oymiquy7q...`, it could not read the file. `tegami-measure` tells for each name whether it has seen the node, and it names any node
that answers too soon to be on another router.

They still share the bandwidth of the router, and other relays may still use that node, which then is as far away as any other. A router elsewhere says more.

### Which node is it?

At the end, and when you stop it with Ctrl-C, the program shows on the screen how much each node answered of all it was asked, the worst first, and
how long it took. Built-in nodes have their number from the list. This is neither in the report nor in the files, which name no node. A node
that answers, but loses what it was to pass on as a relay, does not stand out here.

What to look at:

- **How many relays?** Tegami uses two. Compare `relay-store` and `relay-fetch` for 2 with those for 3. Each relay more costs time, and
  is one more that can fail.
- **Do stores arrive?** `relay-store` tries once. The programs try again, so `mail-store` should be better. If it is much worse than `store`,
  relays drop packets, or are gone before others notice.
- **With so few attempts**, 10 of 10 can mean anything from 72 to 100 %. The report says so. Make more rounds, or run it on several days.

## Mail

    tegami-measure mail --i2cp 127.0.0.1:7654 --builtin conf/builtin-nodes.txt --kb 0,100,1000 --csv mail.csv

Two nodes write to each other. `mail-received` is the time until the recipient has all of a mail, and `mail-sent` until the sender knows that all of it is
stored; the variant is the size of the attachment in KiB. The recipient looks for mail every minute. With `--to HOST:PORT` the second node uses
another router, which says more than two nodes on one. The key bundles of the two addresses stay in the network for up to 30 days.

## One report from several runs

    tegami-measure report --in monday.csv,tuesday.csv

The files have the time of each measurement, what was measured, and the result, but not with which nodes: they name no destination and no
address, and can be sent to others. The times tell when you ran it.

## What not to do

- Do not measure from the node you use for your own mail, and not with its `--dir`.
- Do not run several at once, or with hundreds of rounds, as long as the network is small. A round sends some hundreds of
  datagrams, and all nodes together have to answer them.
