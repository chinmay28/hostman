set -u
case "${1:-}" in
  reboot) c='systemctl reboot || shutdown -r now || reboot' ;;
  shutdown) c='systemctl poweroff || shutdown -h now || poweroff' ;;
  sleep)
    case " $(cat "$2" 2>/dev/null) " in
      *" mem "*) ;;
      *) printf 'this machine has no sleep state to enter\n' >&2; exit 3 ;;
    esac
    c="systemctl suspend || pm-suspend || echo mem > $2" ;;
  *) printf 'unknown power action\n' >&2; exit 64 ;;
esac
[ "$(id -u)" = 0 ] || { printf 'this needs root\n' >&2; exit 2; }
if command -v setsid >/dev/null 2>&1; then
  nohup setsid sh -c "sleep 3; $c" >/dev/null 2>&1 </dev/null &
else
  nohup sh -c "sleep 3; $c" >/dev/null 2>&1 </dev/null &
fi
printf 'scheduled\n'
