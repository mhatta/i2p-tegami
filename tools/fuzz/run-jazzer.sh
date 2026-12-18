#!/bin/sh
# Coverage-guided fuzzing of the packet decoders with Jazzer.
#
# Usage: tools/fuzz/run-jazzer.sh JAZZER_DIR [SECONDS_PER_TARGET] [TARGET...]
#
# JAZZER_DIR holds the `jazzer` launcher from a Jazzer release
# (https://github.com/CodeIntelligenceTesting/jazzer/releases).
# Targets: DataPacket CommPacket Fragment RelayLayer ReturnHop Destination.
# Findings (crashing inputs and Java reproducers) go to
# tegami-protocol/build/fuzz-findings/<target>/.
set -eu

# Jazzer takes any JAZZER_<OPTION> environment variable as an option; drop
# the ones we inherit so that only the flags below apply.
for v in $(env | sed -n 's/^\(JAZZER_[A-Za-z0-9_]*\)=.*/\1/p'); do
    unset "$v"
done

JAZZER_DIR=$1
SECONDS_PER_TARGET=${2:-3600}
if [ $# -ge 2 ]; then shift 2; else shift 1; fi
TARGETS=${*:-DataPacket CommPacket Fragment RelayLayer ReturnHop Destination}

./gradlew -q :tegami-protocol:fuzzClasspath
CP=$(cat tegami-protocol/build/fuzz-classpath.txt)
CORPUS=tegami-protocol/build/fuzz-corpus
FINDINGS=tegami-protocol/build/fuzz-findings
java -cp "$CP" i2p.tegami.protocol.fuzz.Seeds "$CORPUS"

status=0
for t in $TARGETS; do
    mkdir -p "$FINDINGS/$t"
    echo "=== $t for ${SECONDS_PER_TARGET}s"
    "$JAZZER_DIR/jazzer" \
        --cp="$CP" \
        --target_class="i2p.tegami.protocol.fuzz.${t}Fuzzer" \
        --reproducer_path="$FINDINGS/$t" \
        "$CORPUS/$t" \
        -max_total_time="$SECONDS_PER_TARGET" \
        -artifact_prefix="$FINDINGS/$t/" || status=1
done
exit $status
