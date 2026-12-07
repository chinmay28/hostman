package metrics

import (
	"reflect"
	"testing"

	"github.com/chinmay28/hostman/server/internal/store"
)

func TestParseAddresses(t *testing.T) {
	addr := func(iface, ip string) store.HostAddress {
		return store.HostAddress{Interface: iface, Address: ip}
	}
	tests := []struct {
		name         string
		lines        []string
		defaultIface string
		want         []store.HostAddress
	}{
		{
			name:  "one wired card",
			lines: []string{`2: eth0    inet 192.168.1.5/24 brd 192.168.1.255 scope global dynamic noprefixroute eth0\       valid_lft 80000sec preferred_lft 80000sec`},
			want:  []store.HostAddress{addr("eth0", "192.168.1.5")},
		},
		{
			name: "the default route's card leads, the rest keep the host's order",
			lines: []string{
				`2: eth0    inet 10.0.0.4/24 brd 10.0.0.255 scope global eth0`,
				`3: wlan0    inet 192.168.1.9/24 brd 192.168.1.255 scope global dynamic wlan0`,
				`4: tailscale0    inet 100.64.0.7/32 scope global tailscale0`,
			},
			defaultIface: "wlan0",
			want: []store.HostAddress{
				addr("wlan0", "192.168.1.9"), addr("eth0", "10.0.0.4"), addr("tailscale0", "100.64.0.7"),
			},
		},
		{
			name: "container plumbing is left out",
			lines: []string{
				`2: eth0    inet 192.168.1.5/24 scope global eth0`,
				`3: docker0    inet 172.17.0.1/16 brd 172.17.255.255 scope global docker0`,
				`4: br-3f2a9c1d0e4b    inet 172.18.0.1/16 scope global br-3f2a9c1d0e4b`,
				`5: virbr0    inet 192.168.122.1/24 scope global virbr0`,
				`6: vboxnet0    inet 192.168.56.1/24 scope global vboxnet0`,
			},
			want: []store.HostAddress{addr("eth0", "192.168.1.5")},
		},
		{
			name:  "a bridge someone made by hand is a real interface",
			lines: []string{`3: br0    inet 192.168.1.20/24 scope global br0`},
			want:  []store.HostAddress{addr("br0", "192.168.1.20")},
		},
		{
			name: "two addresses on one card are both listed, a repeat is not",
			lines: []string{
				`2: eth0    inet 192.168.1.5/24 scope global eth0`,
				`2: eth0    inet 192.168.1.6/24 scope global secondary eth0:1`,
				`2: eth0    inet 192.168.1.5/24 scope global eth0`,
			},
			want: []store.HostAddress{addr("eth0", "192.168.1.5"), addr("eth0", "192.168.1.6")},
		},
		{
			name: "a VLAN's parent and a peer address without a prefix",
			lines: []string{
				`5: eth0.5@eth0    inet 10.5.0.2/24 scope global eth0.5`,
				`6: wg0    inet 10.8.0.2 peer 10.8.0.1/32 scope global wg0`,
			},
			want: []store.HostAddress{addr("eth0.5", "10.5.0.2"), addr("wg0", "10.8.0.2")},
		},
		{
			name: "what is not a reachable IPv4 address is skipped",
			lines: []string{
				`1: lo    inet 127.0.0.1/8 scope host lo`,
				`2: eth0    inet 169.254.3.4/16 scope global eth0`,
				`2: eth0    inet6 2001:db8::1/64 scope global`,
				`2: eth0    inet not-an-address/24 scope global eth0`,
				`ip: command not found`,
				``,
			},
			want: []store.HostAddress{},
		},
		{name: "a host that said nothing", lines: nil, want: []store.HostAddress{}},
	}
	for _, tt := range tests {
		t.Run(tt.name, func(t *testing.T) {
			got := parseAddresses(tt.lines, tt.defaultIface)
			if !reflect.DeepEqual(got, tt.want) {
				t.Errorf("parseAddresses = %v, want %v", got, tt.want)
			}
		})
	}
}
