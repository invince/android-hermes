#!/system/bin/sh
# Print "<inode>|<pid>|<cmdline>" for every process holding one of the given
# socket inodes. Used by PortDoctor to explain who occupies the WebUI port.
#
# Only /proc is touched, so this works with plain root (no lsof/ss on Android).

for inode in "$@"; do
  ls -l /proc/[0-9]*/fd/* 2>/dev/null | grep "socket:\[$inode\]" | while read -r line; do
    rest=${line#*/proc/}
    pid=${rest%%/*}
    case "$pid" in ''|*[!0-9]*) continue ;; esac
    cmd=$(tr '\0' ' ' < "/proc/$pid/cmdline" 2>/dev/null)
    echo "$inode|$pid|$cmd"
  done
done
