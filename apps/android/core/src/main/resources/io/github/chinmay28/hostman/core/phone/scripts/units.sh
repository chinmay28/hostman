set -u
limit=$1
shift
command -v systemctl >/dev/null 2>&1 || { printf 'systemd is not installed on this host\n' >&2; exit 2; }
printf '@@user\n%s\n' "$(id -un 2>/dev/null || echo unknown)"
printf '@@uptime\n%s\n' "$(cut -d' ' -f1 /proc/uptime 2>/dev/null || echo 0)"
printf '@@now\n%s\n' "$(date +%s 2>/dev/null || echo 0)"
seen=' '
names=''
n=0
for d in "$@"; do
  [ -d "$d" ] || continue
  for f in "$d"/*.service "$d"/*.timer; do
    [ -e "$f" ] || [ -L "$f" ] || continue
    b=${f##*/}
    case "$b" in *[!A-Za-z0-9_.:@-]*) continue;; esac
    case "$seen" in *" $b "*) continue;; esac
    seen="$seen$b "
    n=$((n + 1))
    if [ "$n" -gt "$limit" ]; then printf '@@truncated\nyes\n'; break 2; fi
    names="$names $b"
  done
done
printf '@@units\n'
[ -n "$names" ] || exit 0
set -f
systemctl show --no-pager -p Id -p Description -p LoadState -p ActiveState -p SubState -p UnitFileState -p FragmentPath -p MainPID -p MemoryCurrent -p NRestarts -p Result -p LoadError -p ActiveEnterTimestampMonotonic -p InactiveEnterTimestampMonotonic -p Unit -p NextElapseUSecRealtime -p NextElapseUSecMonotonic -p LastTriggerUSec -- $names
