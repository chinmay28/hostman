set -u
u=$1
n=$2
cap=$3
command -v journalctl >/dev/null 2>&1 || { printf 'journalctl is not installed on this host\n' >&2; exit 2; }
tmp=$(mktemp /tmp/hostman-log.XXXXXX) || { printf 'cannot write a temporary file\n' >&2; exit 3; }
trap 'rm -f "$tmp"' EXIT
journalctl --no-pager --no-hostname -o short-iso -n "$n" -u "$u" >"$tmp" 2>/dev/null ||
  journalctl --no-pager -o short-iso -n "$n" -u "$u" >"$tmp" || exit 4
printf '@@user\n%s\n' "$(id -un 2>/dev/null || echo unknown)"
printf '@@size\n%s\n' "$(wc -c <"$tmp" | tr -d ' ')"
printf '@@log\n'
tail -c "$cap" "$tmp" | base64
