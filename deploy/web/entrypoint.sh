#!/bin/bash

if [[ ${1-} == --telegram-* ]]; then
    exec java -jar /app/app.jar "$@"
fi

child=
stopping=0
interrupted=0
terminate() {
    stopping=1
    interrupted=1
    if [[ -n $child ]]; then
        kill -TERM "$child" 2>/dev/null || true
    fi
}
trap terminate TERM

java -jar /app/app.jar "$@" &
child=$!
if (( stopping )); then
    kill -TERM "$child" 2>/dev/null || true
fi

# A trapped signal interrupts Bash's wait before Java's shutdown hooks finish.
while true; do
    interrupted=0
    wait "$child"
    status=$?
    if (( ! interrupted )); then
        break
    fi
done

if (( stopping && status == 143 )); then
    exit 0
fi
exit "$status"
