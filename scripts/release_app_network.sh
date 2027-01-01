#!/usr/bin/env bash
# Prepares an emulator so that an app finds the fake TIDAL of the device tests at the addresses of TIDAL. The release app knows no other address and trusts only the
# authorities of Android, and nothing of it changes for the checks. So the emulator changes:
#
#   1. It trusts an authority that this script makes for the run. Its key stays in FOLDER and never leaves the computer.
#   2. Every question for a name goes to the port 18053 of the phone, and every secure connection to 192.0.2.1 to the port 18443. TidalOnTheNetwork of the device tests
#      listens on both. It gives 192.0.2.1, which belongs to no computer, to the names of TIDAL, and no other name has an address. So no request can reach a real server.
#   3. Android asks no server whether the network reaches the internet, because nobody would answer.
#
# It needs adb as root, so it works only on an emulator image without the Play Store, and it refuses every other device.
# Usage: scripts/release_app_network.sh FOLDER
# FOLDER gets the certificate (server.der) and the key (server-key.der) of the fake TIDAL, which the script puts on the device as well, into /data/local/tmp/release-app.
set -euo pipefail
folder=${1:?usage: release_app_network.sh FOLDER}
there=/data/local/tmp/release-app

[ "$(adb shell getprop ro.boot.qemu | tr -d '\r')$(adb shell getprop ro.kernel.qemu | tr -d '\r')" != "" ] || { echo "::error::This is not an emulator."; exit 1; }
adb root > /dev/null 2>&1 || true
adb wait-for-device
[ "$(adb shell id -u | tr -d '\r')" = 0 ] || { echo "::error::The emulator gives no root, so the release app cannot be given a fake TIDAL."; exit 1; }

mkdir -p "$folder"
openssl req -x509 -newkey rsa:2048 -nodes -sha256 -days 3 -subj "/CN=OpenTune checks" -addext basicConstraints=critical,CA:TRUE -addext keyUsage=critical,keyCertSign \
  -keyout "$folder/authority-key.pem" -out "$folder/authority.pem" 2> /dev/null
openssl req -new -newkey rsa:2048 -nodes -sha256 -subj "/CN=tidal.com" -keyout "$folder/server-key.pem" -out "$folder/server.csr" 2> /dev/null
printf 'subjectAltName=DNS:tidal.com,DNS:*.tidal.com\nextendedKeyUsage=serverAuth\n' > "$folder/server.cnf"
openssl x509 -req -in "$folder/server.csr" -CA "$folder/authority.pem" -CAkey "$folder/authority-key.pem" -CAcreateserial -days 2 -sha256 -extfile "$folder/server.cnf" \
  -outform DER -out "$folder/server.der" 2> /dev/null
openssl pkcs8 -topk8 -nocrypt -in "$folder/server-key.pem" -outform DER -out "$folder/server-key.der"
name="$(openssl x509 -subject_hash_old -noout -in "$folder/authority.pem").0"

adb shell "rm -rf $there; mkdir -p $there; chmod 755 $there"
adb push "$folder/server.der" "$folder/server-key.der" "$there/" > /dev/null
adb push "$folder/authority.pem" "$there/$name" > /dev/null

# The list of the authorities is a folder of the system that nobody can write. A folder in memory with the same files and the new one lies over it. From Android 14 on the
# list is a part of the module Conscrypt, and each app sees the folders that the process had from which Android makes the apps, so the new folder is put there.
adb shell "
set -e
system=/system/etc/security/cacerts
module=/apex/com.android.conscrypt/cacerts
from=\$system; [ -d \$module ] && from=\$module
rm -rf $there/authorities; mkdir $there/authorities
cp \$from/* $there/authorities/
cp $there/$name $there/authorities/
mount -t tmpfs tmpfs \$system
cp $there/authorities/* \$system/
chown root:root \$system/*; chmod 644 \$system/*; chcon u:object_r:system_file:s0 \$system \$system/*
if [ -d \$module ]; then
  mount --bind \$system \$module
  for process in \$(pidof zygote64 zygote); do nsenter --mount=/proc/\$process/ns/mnt -- /system/bin/mount --bind \$system \$module; done
fi
rm -rf $there/authorities
"

adb shell settings put global captive_portal_mode 0
adb shell settings put global private_dns_mode off
adb shell "
set -e
iptables -w -t nat -I OUTPUT -p udp --dport 53 -j REDIRECT --to-ports 18053
iptables -w -t nat -I OUTPUT -p tcp -d 192.0.2.1 --dport 443 -j REDIRECT --to-ports 18443
ip6tables -w -I OUTPUT -p udp --dport 53 -j REJECT
"
echo "The emulator finds the fake TIDAL at the addresses of TIDAL."
