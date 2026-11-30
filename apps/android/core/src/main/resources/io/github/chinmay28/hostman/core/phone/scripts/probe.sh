
walk='{
  o = index($0, "(")
  c = 0
  for (i = o + 16; i > o; i--) if (substr($0, i, 1) == ")") { c = i; break }
  if (c == 0) next
  n = split(substr($0, c + 2), f, " ")
  if (n < 22) next
  split(FILENAME, path, "/")
  print path[3], f[12] + f[13], f[22], substr($0, o + 1, c - o - 1)
}'
printf '@@facts\n'
hostname 2>/dev/null || echo unknown
uname -r 2>/dev/null || echo unknown
uname -m 2>/dev/null || echo unknown
(. /etc/os-release 2>/dev/null; echo "${PRETTY_NAME:-${NAME:-unknown}}")
printf '@@sudo\n'
if sudo -n true 2>/dev/null; then echo yes; else echo no; fi
printf '@@machineid\n'
cat /etc/machine-id 2>/dev/null || cat /var/lib/dbus/machine-id 2>/dev/null || true
printf '@@tools\n'
if command -v VBoxManage >/dev/null 2>&1 || command -v vboxmanage >/dev/null 2>&1; then echo virtualbox; fi
if command -v ollama >/dev/null 2>&1 || [ -x /usr/local/bin/ollama ]; then echo ollama; fi
case " $(cat /sys/power/state 2>/dev/null) " in *" mem "*) echo sleep ;; esac
printf '@@wake\n'
wi=$(awk '$2 == "00000000" { print $1; exit }' /proc/net/route 2>/dev/null)
if [ -n "$wi" ] && [ ! -d "/sys/class/net/$wi/wireless" ]; then cat "/sys/class/net/$wi/address" 2>/dev/null; fi
printf '@@pagesize\n'
getconf PAGESIZE 2>/dev/null || echo 4096
printf '@@cpu1\n'
grep '^cpu ' /proc/stat
printf '@@proc1\n'
awk "$walk" /proc/[0-9]*/stat 2>/dev/null
printf '@@uptime\n'
cat /proc/uptime
printf '@@loadavg\n'
cat /proc/loadavg
printf '@@meminfo\n'
grep -E '^(MemTotal|MemAvailable|MemFree|Buffers|Cached|SwapTotal|SwapFree):' /proc/meminfo
printf '@@df\n'
df -P -k -x tmpfs -x devtmpfs -x squashfs -x overlay 2>/dev/null || df -P -k
printf '@@temp\n'
for z in /sys/class/thermal/thermal_zone*/temp; do
  if [ -r "$z" ]; then cat "$z"; break; fi
done
sleep 1
printf '@@cpu2\n'
grep '^cpu ' /proc/stat
printf '@@proc2\n'
awk "$walk" /proc/[0-9]*/stat 2>/dev/null
