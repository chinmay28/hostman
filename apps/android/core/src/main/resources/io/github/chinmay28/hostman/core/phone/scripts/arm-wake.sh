set -u
i=$(awk '$2 == "00000000" { print $1; exit }' "$1" 2>/dev/null)
if [ -z "$i" ] || [ -d "$2/$i/wireless" ] || ! command -v ethtool >/dev/null 2>&1; then
  echo unarmed; exit 0
fi
cards=$i
if [ -d "$2/$i/brif" ]; then cards=$(ls "$2/$i/brif" 2>/dev/null); fi
state=unarmed
for c in $cards; do
  ethtool -s "$c" wol g >/dev/null 2>&1
  if ethtool "$c" 2>/dev/null | grep -q '^[[:space:]]*Wake-on:.*g'; then state=armed; fi
done
echo $state
