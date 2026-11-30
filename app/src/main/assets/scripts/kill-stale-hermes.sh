#!/system/bin/sh
# Kill Hermes runtime processes left behind by a previous app session.
#
# Why this exists: the runtime is launched as `su -c sh run-hermes.sh`, and that
# script exec's proot. When the app is force-stopped / updated / killed by MIUI,
# only the app process dies -- the su/sh/proot/python children are reparented to
# init and keep running. An orphaned hermes-webui keeps 127.0.0.1:@PORT@ bound,
# so the next start dies with
#   OSError: [Errno 98] Address already in use
# and the app then reports "WebUI did not become ready in time".
#
# Safe by construction: only kills
#   (a) our own proot instance (cmdline contains @BASE@),
#   (b) our launcher script,
#   (c) python runtimes under /root/.hermes/tools/ (webui + `hermes gateway run`,
#       which are started inside our rootfs so their argv shows the guest path),
#   (d) `hermes dashboard`,
# and never this process nor its parent.

BASE=@BASE@
PORT=@PORT@

SELF=$$

# Never kill our own process tree: this script is started from
# `su -c sh run-hermes.sh`, so the ancestor chain (su -> sh -> run-hermes.sh)
# carries the very paths we match on. Killing an ancestor takes the whole
# session down and the runtime never starts.
ANCESTORS=" "
walk=$SELF
while [ -n "$walk" ] && [ "$walk" != "0" ] && [ "$walk" != "1" ]; do
  ANCESTORS="$ANCESTORS$walk "
  next=
  while read -r key value; do
    if [ "$key" = "PPid:" ]; then next=$value; break; fi
  done < "/proc/$walk/status" 2>/dev/null
  [ -z "$next" ] && break
  walk=$next
done

is_ancestor() {
  case "$ANCESTORS" in *" $1 "*) return 0 ;; esac
  return 1
}

kill_stale() {
  for p in /proc/[0-9]*; do
    pid=${p#/proc/}
    case "$pid" in ''|*[!0-9]*) continue ;; esac
    [ "$pid" = "1" ] && continue
    is_ancestor "$pid" && continue
    [ -r "$p/cmdline" ] || continue
    cmd=$(tr '\0' ' ' < "$p/cmdline" 2>/dev/null) || continue
    [ -z "$cmd" ] && continue
    case "$cmd" in
      *"$BASE/bin/proot"*|*"/root/.hermes/tools/"*|*"hermes dashboard"*)
        kill -9 "$pid" 2>/dev/null && echo "killed stale pid $pid"
        ;;
    esac
  done
}

port_busy() {
  nc -w 1 127.0.0.1 "$PORT" </dev/null >/dev/null 2>&1
}

kill_stale

# Give the kernel a moment to release the listening socket.
n=0
while port_busy; do
  n=$((n + 1))
  if [ "$n" -ge 15 ]; then
    echo "warning: port $PORT still busy after ${n}s"
    break
  fi
  sleep 1
done

if port_busy; then
  echo "stale-runtime cleanup done (port $PORT STILL BUSY)"
else
  echo "stale-runtime cleanup done (port $PORT free)"
fi
exit 0
