#!/usr/bin/env bash
app=io.github.yyan115.opentune.debug
apk=app/build/outputs/apk/debug/app-debug.apk
tests=app/build/outputs/apk/androidTest/debug/app-debug-androidTest.apk
for round in $(seq 1 16); do
  adb uninstall $app > /dev/null; adb uninstall $app.test > /dev/null
  load=no
  if [ $((round % 2)) = 0 ]; then load=yes; for n in 1 2 3 4 5 6; do (timeout 60 sh -c 'while :; do :; done' &) ; done; adb shell 'for n in 1 2 3; do (timeout 20 sh -c "while :; do :; done" &) ; done' > /dev/null 2>&1 < /dev/null; fi
  adb install -t $apk > /dev/null; adb install -t -g $tests > /dev/null
  began=$(date +%s%N); first=""; tries=0
  while :; do
    out="$(adb shell run-as $app ping -c 1 -W 1 localhost 2>&1)"; code=$?; tries=$((tries + 1))
    [ -n "$first" ] || first="code $code: $(echo "$out" | tr '\r\n' '  ' | cut -c1-120)"
    [ $code = 0 ] && break
    [ $(( ($(date +%s%N) - began) / 1000000 )) -gt 60000 ] && break
  done
  echo "NETPROBE round $round load $load tries $tries after $(( ($(date +%s%N) - began) / 1000000 )) ms, first $first"
  pkill -f 'while :; do :; done' || true
done
