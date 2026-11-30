set -u
u=$1
a=$2
command -v systemctl >/dev/null 2>&1 || { printf 'systemd is not installed on this host\n' >&2; exit 2; }
systemctl --no-pager "$a" -- "$u" || exit 3
printf 'done\n'
