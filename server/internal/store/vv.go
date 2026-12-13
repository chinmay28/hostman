package store

import "encoding/json"

// VV is a version vector: for each HostMan instance that has changed a record,
// how many changes it has made. It is what lets two instances that were out of
// touch tell "you have a newer copy than mine" from "we both changed it", which
// a clock or a single counter cannot.
type VV map[string]int64

// Order is how one version stands to another.
type Order int

const (
	// Equal: the same changes have been seen by both.
	Equal Order = iota
	// Newer: the receiver has seen everything the argument has, and more.
	Newer
	// Older: the argument has seen everything the receiver has, and more.
	Older
	// Concurrent: each has a change the other has not seen.
	Concurrent
)

// Compare reports how a stands to b.
func (a VV) Compare(b VV) Order {
	ahead, behind := false, false
	for k, n := range a {
		if n > b[k] {
			ahead = true
		}
	}
	for k, n := range b {
		if n > a[k] {
			behind = true
		}
	}
	switch {
	case ahead && behind:
		return Concurrent
	case ahead:
		return Newer
	case behind:
		return Older
	}
	return Equal
}

// Merge returns a version that has seen everything either a or b has. Neither
// argument is changed.
func (a VV) Merge(b VV) VV {
	out := make(VV, len(a)+len(b))
	for k, n := range a {
		out[k] = n
	}
	for k, n := range b {
		if n > out[k] {
			out[k] = n
		}
	}
	return out
}

// Bump returns a with one more change by instance. a is not changed.
func (a VV) Bump(instance string) VV {
	out := a.Merge(nil)
	out[instance]++
	return out
}

func (a VV) encode() string {
	if len(a) == 0 {
		return "{}"
	}
	b, err := json.Marshal(a)
	if err != nil {
		return "{}"
	}
	return string(b)
}

// decodeVV never fails a read over a damaged column: what is not a version is
// the empty one, which everything is newer than.
func decodeVV(s string) VV {
	v := VV{}
	if s == "" || json.Unmarshal([]byte(s), &v) != nil || v == nil {
		return VV{}
	}
	return v
}
