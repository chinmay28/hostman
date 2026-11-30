set -u
u=$1
cgroot=$2
procdir=$3
command -v systemctl >/dev/null 2>&1 || { printf 'systemd is not installed on this host\n' >&2; exit 2; }
printf '@@user\n%s\n' "$(id -un 2>/dev/null || echo unknown)"
printf '@@uptime\n%s\n' "$(cut -d' ' -f1 /proc/uptime 2>/dev/null || echo 0)"
printf '@@now\n%s\n' "$(date +%s 2>/dev/null || echo 0)"
shown=$(systemctl show --no-pager -p Id -p Description -p LoadState -p ActiveState -p SubState -p UnitFileState -p FragmentPath -p MainPID -p MemoryCurrent -p NRestarts -p Result -p LoadError -p ActiveEnterTimestampMonotonic -p InactiveEnterTimestampMonotonic -p Unit -p NextElapseUSecRealtime -p NextElapseUSecMonotonic -p LastTriggerUSec -p TriggeredBy -p BoundBy -p RequiredBy -p UpheldBy -p WantedBy -p ControlGroup -p ExecMainPID -- "$u") || exit 3
printf '@@units\n%s\n' "$shown"

cg=$(printf '%s\n' "$shown" | sed -n 's/^ControlGroup=//p' | head -n 1)
pids=
mem=
from=
if [ -n "$cg" ] && [ "$cg" != / ]; then
  for f in "$cgroot$cg/cgroup.procs" "$cgroot/systemd$cg/cgroup.procs"; do
    [ -r "$f" ] || continue
    pids=$(tr '\n' ' ' <"$f")
    break
  done
  for f in "$cgroot$cg/memory.current" "$cgroot/memory$cg/memory.usage_in_bytes"; do
    [ -r "$f" ] || continue
    mem=$(head -n 1 "$f" 2>/dev/null) || continue
    from=cgroup
    break
  done
  if [ -z "$mem" ] && [ -n "$pids" ]; then
    page=$(getconf PAGESIZE 2>/dev/null || echo 4096)
    case "$page" in ''|*[!0-9]*) page=4096;; esac
    total=0
    for p in $pids; do
      r=$(cut -d' ' -f2 "$procdir/$p/statm" 2>/dev/null) || continue
      case "$r" in ''|*[!0-9]*) continue;; esac
      total=$((total + r))
    done
    if [ "$total" -gt 0 ]; then mem=$((total * page)); from=rss; fi
  fi
fi
printf '@@cgroup\n'
if [ -n "$mem" ]; then printf 'memory=%s\nfrom=%s\n' "$mem" "$from"; fi
if [ -n "$pids" ]; then printf 'procs=%s\n' "$pids"; fi
exit 0
