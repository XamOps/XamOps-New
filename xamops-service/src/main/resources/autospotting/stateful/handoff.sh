#!/bin/bash
# xamops-stateful-handoff v1. Parameters are substituted by Systems Manager; each has an allowedPattern.
A='{{ Action }}'; T='{{ Token }}'; O='{{ SlotOwner }}'; S='{{ SlotId }}'; G='{{ Generation }}'
M='{{ MountPath }}'; V='{{ VolumeIds }}'; F='{{ FormatIfBlank }}'; TO='{{ ScriptTimeout }}'
W=${XAMOPS_STATE_DIR:-/var/lib/xamops/handoff}; H=${XAMOPS_HOOK_DIR:-/opt/xamops/hooks}
IMDS=${XAMOPS_IMDS:-http://169.254.169.254}
mkdir -p "$W"; exec 9>"$W/lock"; flock 9
tk=$(curl -sf -X PUT -H 'X-aws-ec2-metadata-token-ttl-seconds: 60' "$IMDS/latest/api/token") || exit 3
id=$(curl -sf -H "X-aws-ec2-metadata-token: $tk" "$IMDS/latest/meta-data/instance-id") || exit 3
[ "$id" = "$O" ] || exit 3
if [ "$A" = probe ]; then
  [ -x "$H/pre-detach" ] || { echo "missing pre-detach"; exit 8; }
  [ -x "$H/post-attach" ] || { echo "missing post-attach"; exit 8; }
  exit 0
fi
case "$M" in *..*) exit 3;; esac
st="$W/$S.json"
if [ -f "$st" ]; then
  sg=$(sed -n 's/.*"g":\([0-9]*\).*/\1/p' "$st"); sk=$(sed -n 's/.*"t":"\([^"]*\)".*/\1/p' "$st")
  [ "$G" -lt "${sg:-0}" ] && exit 4
  [ "$G" = "$sg" ] && [ "$T" = "$sk" ] && exit 0
fi
vol=${V%%,*}; d="/dev/disk/by-id/nvme-Amazon_Elastic_Block_Store_${vol//-/}"
inuse() {
  local p l r
  for p in /proc/[0-9]*; do for l in "$p"/fd/* "$p/cwd"; do
    r=$(readlink "$l" 2>/dev/null) || continue
    case "$r" in "$M"|"$M"/*) return 0;; esac
  done; done; return 1
}
fence() {
  if [ -x "$H/pre-detach" ]; then timeout "$TO" "$H/pre-detach" || exit 10; else echo "no pre-detach"; fi
  sync
  if mountpoint -q "$M"; then umount "$M" || exit 10; fi
  chattr +i "$M" || { mount "$d" "$M" 2>/dev/null; exit 7; }
}
mount_slot() {
  if mountpoint -q "$M"; then
    [ "$(findmnt -n -o SOURCE --target "$M")" = "$(readlink -f "$d")" ] || exit 6
  else
    inuse && exit 6
    chattr -i "$M" 2>/dev/null; mkdir -p "$M"
    for _ in $(seq 1 30); do [ -e "$d" ] && break; sleep 1; done
    [ -e "$d" ] || exit 11
    blkid -p "$d" >/dev/null 2>&1; rc=$?
    if [ $rc -eq 2 ]; then [ "$F" = true ] && { mkfs.xfs "$d" >/dev/null || exit 5; } || exit 5
    elif [ $rc -ne 0 ]; then exit 5; fi
    mount "$d" "$M" || exit 12
  fi
  [ -x "$H/post-attach" ] || exit 8
  timeout "$TO" "$H/post-attach" || exit 13
}
case "$A" in
  fence) fence;;
  attach|unfence) mount_slot;;
  *) exit 3;;
esac
printf '{"g":%s,"t":"%s"}\n' "$G" "$T" > "$st"
exit 0
