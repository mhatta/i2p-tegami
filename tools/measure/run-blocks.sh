#!/usr/bin/env bash
# Copyright (C) 2026 Masayuki Hatta <mhatta@mhatta.org>
# SPDX-License-Identifier: GPL-3.0-or-later
#
# Repeats the measurements of docs/milestones/m5.md on the real I2P network.
#
#   tools/measure/run-blocks.sh OUTDIR FIRST_BLOCK LAST_BLOCK
#
# A block is one run of every condition, in random order, so that what changes on
# the network over hours meets all conditions alike. A run that fails is kept and
# counted, not repeated. A run that is there already is skipped, so the same
# command goes on after an interruption.
#
# From the environment:
#   CONDITIONS     file of name, from, to (default: conditions.tsv beside this)
#   MEASURE        the program (default: the one built by installDist)
#   COUNT=1000 INTERVAL_MS=300 WAIT_S=180          datagrams
#   NODES=8 ITEMS=30 KILL=3 FIND_TIMEOUTS="10 30"  DHT
#   GAP_S=60       pause between runs
#   EXTRA=         more arguments, such as --zero-hop for a trial on one router
set -u
here=$(cd "$(dirname "$0")" && pwd)
root=$(cd "$here/../.." && pwd)
out=${1:?usage: $0 OUTDIR FIRST_BLOCK LAST_BLOCK}; first=${2:?}; last=${3:?}
conditions=${CONDITIONS:-$here/conditions.tsv}
measure=${MEASURE:-$root/tegami-daemon/build/install/tegami-node/bin/tegami-measure}
mkdir -p "$out"

meta() { # name value ...: one JSON object of strings
    python3 -c 'import json,sys; a=sys.argv[1:]; print(json.dumps(dict(zip(a[::2],a[1::2])),indent=1))' "$@"
}
images() {
    command -v docker >/dev/null || return 0
    docker ps --filter label=com.docker.compose.project=tegami-dev --format '{{.Names}}' 2>/dev/null |
        while read -r c; do
            printf '%s=%s ' "$c" "$(docker image inspect --format '{{join .RepoDigests ","}}' \
                "$(docker inspect --format '{{.Image}}' "$c")" 2>/dev/null)"
        done
}

one() { # block condition kind timeout from to
    local dir="$out/b$(printf %03d "$1")-$2-$3$([ "$3" = dht ] && echo "-ft$4")" start status
    [ -f "$dir/meta.json" ] && { echo "have $dir"; return; }
    rm -rf "$dir"; mkdir -p "$dir"
    start=$(date -u +%FT%TZ)
    echo "$start $dir"
    # shellcheck disable=SC2086
    if [ "$3" = datagram ]; then
        timeout 7200 $measure datagram --from "$5" --to "$6" --count "${COUNT:-1000}" \
            --interval-ms "${INTERVAL_MS:-300}" --wait-s "${WAIT_S:-180}" \
            --raw "$dir/raw.csv" --out "$dir/report.md" ${EXTRA:-} >"$dir/log.txt" 2>&1
    else
        timeout 7200 $measure dht --i2cp "$5,$6" --nodes "${NODES:-8}" --items "${ITEMS:-30}" \
            --kill "${KILL:-3}" --find-timeout-s "$4" \
            --raw "$dir/raw.csv" --out "$dir/report.md" ${EXTRA:-} >"$dir/log.txt" 2>&1
    fi
    status=$?
    # written last: a directory without it was interrupted
    meta block "$1" condition "$2" kind "$3" find_timeout_s "$4" from "$5" to "$6" start "$start" \
        end "$(date -u +%FT%TZ)" exit "$status" host "$(uname -srm)" \
        commit "$(git -C "$root" describe --always --dirty --tags 2>/dev/null)" images "$(images)" \
        >"$dir/meta.json.tmp" && mv "$dir/meta.json.tmp" "$dir/meta.json"
    [ $status = 0 ] || echo "  failed with $status, see $dir/log.txt"
    sleep "${GAP_S:-60}"
}

for ((b = first; b <= last; b++)); do
    while IFS=$'\t' read -r name kind ft from to <&3; do
        one "$b" "$name" "$kind" "$ft" "$from" "$to"
    done 3< <(grep -v '^#' "$conditions" | grep . | while IFS=$'\t' read -r name from to; do
        printf '%s\tdatagram\t-\t%s\t%s\n' "$name" "$from" "$to"
        for ft in ${FIND_TIMEOUTS:-10 30}; do
            printf '%s\tdht\t%s\t%s\t%s\n' "$name" "$ft" "$from" "$to"
        done
    done | shuf --random-source=<(yes "$b"))   # the same order for the same block
done
