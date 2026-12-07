package metrics

import (
	"net/netip"
	"sort"
	"strings"

	"github.com/chinmay28/hostman/server/internal/store"
)

// plumbingPrefixes name the interfaces a container or VM runtime makes for
// its own guests. They carry addresses nobody outside the host can reach it
// on, and a host running Docker has one per compose project, so listing them
// would bury the one address that was asked for.
var plumbingPrefixes = []string{
	"docker", "br-", "veth", "virbr", "lxcbr", "lxdbr", "cni", "flannel", "podman", "cali", "vboxnet",
}

func isPlumbing(iface string) bool {
	for _, p := range plumbingPrefixes {
		if strings.HasPrefix(iface, p) {
			return true
		}
	}
	return false
}

// parseAddresses reads `ip -o -4 addr show scope global` — one line per
// address, "2: eth0    inet 192.168.1.5/24 brd … scope global …" — into the
// addresses the host can be reached on, each with the interface holding it.
//
// The interface carrying the default route comes first, since that is the
// address a caller showing only one means; the rest keep the order the host
// gave. Lines that are not an IPv4 address on a named interface are skipped,
// as are loopback, link-local and container plumbing, and an address is
// listed once however many times the host repeats it. The result is never
// nil, so it encodes as a list.
func parseAddresses(lines []string, defaultIface string) []store.HostAddress {
	addrs := []store.HostAddress{}
	seen := map[store.HostAddress]bool{}
	for _, line := range lines {
		f := strings.Fields(line)
		if len(f) < 4 || f[2] != "inet" {
			continue
		}
		// A VLAN or veth is "eth0.5@eth0"; the part before the @ is its name.
		iface, _, _ := strings.Cut(f[1], "@")
		if iface == "" || isPlumbing(iface) {
			continue
		}
		// A point-to-point address has no prefix length: "inet 10.0.0.1 peer …".
		raw, _, _ := strings.Cut(f[3], "/")
		ip, err := netip.ParseAddr(raw)
		if err != nil || !ip.Is4() || ip.IsLoopback() || ip.IsLinkLocalUnicast() || ip.IsUnspecified() {
			continue
		}
		a := store.HostAddress{Interface: iface, Address: ip.String()}
		if seen[a] {
			continue
		}
		seen[a] = true
		addrs = append(addrs, a)
	}
	sort.SliceStable(addrs, func(i, j int) bool {
		return addrs[i].Interface == defaultIface && addrs[j].Interface != defaultIface
	})
	return addrs
}
