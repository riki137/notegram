#!/bin/sh
# Fails if the server needs 10 MB or more with 10 devices connected, or grows during a large upload.
# Usage: scripts/memory.sh <image> [upload size in MB]
set -eu
image=$1 size=${2:-1024} name=notessimo-memory-$$
tmp=$(mktemp -d)
trap 'kill $(cat "$tmp/pids" 2>/dev/null) 2>/dev/null || true; docker rm -fv $name >/dev/null; rm -rf "$tmp"' EXIT
docker run -d --name $name -p 127.0.0.1::8080 "$image" >/dev/null
url=http://$(docker port $name 8080 | head -1)
json='Content-Type: application/json'
for _ in $(seq 50); do curl -fs "$url/api/status" >/dev/null && break; sleep 0.1; done
curl -fsS -c "$tmp/cookies" -H "$json" -d '{"name":"me","password":"password1"}' "$url/api/setup" >/dev/null
for _ in $(seq 10); do
  curl -sN -b "$tmp/cookies" "$url/api/events?since=0" >/dev/null & echo $! >>"$tmp/pids"
done
for i in $(seq 100 299); do
  echo "url=\"$url/api/messages/00000000-0000-7000-8000-000000000$i\""
done >"$tmp/urls"
curl -fsS -b "$tmp/cookies" -X PUT -H "$json" -d '{"body":"hello"}' -K "$tmp/urls" >/dev/null

mb() { docker stats --no-stream --format '{{.MemUsage}}' $name | awk '{v=$1; if (v ~ /KiB/) k=1/1024; else if (v ~ /GiB/) k=1024; else k=1; sub(/[A-Za-z]+/,"",v); print v*k}'; }
check() { echo "$1: $2 MB"; awk "BEGIN{exit !($2 < $3)}" || { echo "over the $3 MB limit"; exit 1; }; }
sleep 2
check "10 devices connected" "$(mb)" 10

id=00000000-0000-7000-8000-ffffffffffff
curl -fsS -b "$tmp/cookies" -H "$json" -d "{\"id\":\"$id\",\"name\":\"big\",\"mime\":\"a/b\",\"size\":$((size * 1048576))}" "$url/api/files" >/dev/null
dd if=/dev/zero bs=1048576 count="$size" 2>/dev/null |
  curl -fsS -b "$tmp/cookies" -X PATCH -T - "$url/api/files/$id?offset=0" >"$tmp/done" & up=$!
peak=0
while kill -0 $up 2>/dev/null; do peak=$(printf '%s\n%s\n' "$peak" "$(mb)" | sort -g | tail -1); done
wait $up
grep -q "\"received\":$((size * 1048576))" "$tmp/done"
# docker stats also counts kernel buffers for data on its way to the disk, hence the wider limit.
check "peak while uploading $size MB" "$peak" 64
sleep 2
check "after the upload" "$(mb)" 10
