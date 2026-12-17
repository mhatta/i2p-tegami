#!/usr/bin/env bash
# Copyright (C) 2026 Masayuki Hatta <mhatta@mhatta.org>
# SPDX-License-Identifier: GPL-3.0-or-later
#
# Wait until an I2P router answers on I2CP.
#
#   dev/wait-i2cp.sh HOST:PORT [TIMEOUT_SECONDS]
#
# Sends the I2CP protocol byte and a GetDate message and waits for SetDate.
# A bare TCP connect is not enough: with Docker port mapping, docker-proxy
# accepts the connection on the host even when the router has crashed.
set -u

target=${1:?usage: $0 HOST:PORT [TIMEOUT_SECONDS]}
timeout_s=${2:-300}
host=${target%:*}
port=${target##*:}

probe() {
    exec 3<>"/dev/tcp/$host/$port" || return 1
    # 0x2a (I2CP), then GetDate: length 7, type 32, version string "0.9.66"
    printf '\x2a\x00\x00\x00\x07\x20\x060.9.66' >&3 || { exec 3>&-; return 1; }
    local header
    header=$(timeout 10 head -c 5 <&3 | od -An -tu1 | tr -s ' ' ' ')
    exec 3>&-
    # SetDate is message type 33
    [ "$(echo "$header" | awk '{print $5}')" = 33 ]
}

deadline=$((SECONDS + timeout_s))
while [ "$SECONDS" -lt "$deadline" ]; do
    if probe 2>/dev/null; then
        echo "I2CP is up on $target"
        exit 0
    fi
    sleep 5
done
echo "I2CP did not answer on $target within ${timeout_s}s" >&2
exit 1
