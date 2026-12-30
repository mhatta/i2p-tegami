# tegami-echo

An address that answers every signed mail by itself. A new user writes to it and
sees two things at once: that their mail went out, and that mail reaches them.
The answer says when the mail came, how large it was, and the SHA-256 of each
attachment. Then both the mail and the answer are deleted.

The author runs one, which [Getting started](../docs/getting-started.md#nobody-to-write-to) names:
`tg1ak6eupqhan54ayjgefyfar7fapzplv7docsai7zuzckph4hcbhq5bcmgtrfa@tegami`

This is the program for whoever wants to run another. It is in no package and
no release: build it from the source, with JDK 21.

```
./gradlew :tegami-echo:installDist
tegami-echo/build/install/tegami-echo/bin/tegami-echo --config echo.conf
```

It needs an I2P router with I2CP (i2pd or Java I2P), like `tegami-node`, and is a
node of the network itself. It can run next to a `tegami-node` on the same machine:
they share nothing but the router.

## Setting it up

1. Copy `tegami-echo/build/install/tegami-echo` to `/opt/tegami-echo`.
2. Copy `conf/echo.conf` to `/etc/tegami-echo/echo.conf` and set `operator`: every
   answer names who runs the address. Set `data.dir` and `builtin.nodes` too, as
   `systemd/tegami-echo.service` describes, which also creates the user.
3. Start it. The first start makes the address, and each start prints it.
4. Stop it and write down the reserve key, as the user that runs it:
   `tegami-echo --config /etc/tegami-echo/echo.conf --show-reserve-key`.
5. Back up the data directory while it is stopped. Without `store.key` the rest
   opens to nobody, and with it to everybody.

## What it does, and what it does not

- It answers a mail that is signed, once, to the address that signed it and to
  nobody else, whatever the mail says in `From` or `Reply-To`. Anonymous mail is not
  taken at all, for it cannot be answered.
- It answers up to 5 mails in 24 hours to one address and 60 in an hour to all, and
  deletes what is above that unanswered. An answer from another echo is not answered.
- An answer that cannot be sent is tried three times, 20 minutes apart. Then the
  mail is deleted.
- With less than 1 GB of free disk it fetches nothing.
- It keeps no list of who wrote. The counts for the limits are in memory only,
  under hashes with a key that is made anew at each start. The log gets the totals of
  a day. When a mail was answered, the store forgets the address, too.
- It offers no private mailbox to those it answers, for it would have to read each of
  them for half a year. So it takes mail up to about 100 KB only.
- There is no password: a service must start by itself. So whoever can read the
  data directory can read the mail that is there at that moment. The answers say
  that the operator could read what comes in.
