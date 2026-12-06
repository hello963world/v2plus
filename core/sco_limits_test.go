package libv2ray

import (
	"context"
	"fmt"
	"strings"
	"sync/atomic"
	"testing"
	"time"
)

func scoPayload(n int) string {
	var b strings.Builder
	b.WriteString("[")
	for i := 0; i < n; i++ {
		if i > 0 {
			b.WriteString(",")
		}
		fmt.Fprintf(&b, `{"address":"203.0.113.10:443","class":1,"core":"singbox","id":"%d","outbound":%s}`,
			i+1, singboxVless)
	}
	b.WriteString("]")
	return b.String()
}

// Audit F7: Sco must never run more than scoProbeConcurrency probes
// at once, however many entries the subscription carries.
func TestScoCapsProbeConcurrency(t *testing.T) {
	old := outboundProbe
	t.Cleanup(func() { outboundProbe = old })

	var running, maxRunning atomic.Int64
	outboundProbe = func(ctx context.Context, e OutboundEntry) (int64, string) {
		cur := running.Add(1)
		for {
			m := maxRunning.Load()
			if cur <= m || maxRunning.CompareAndSwap(m, cur) {
				break
			}
		}
		defer running.Add(-1)
		time.Sleep(60 * time.Millisecond)
		return 42, ""
	}

	co := Sco(scoPayload(12))
	if co.Delay != 42 {
		t.Fatalf("Sco delay = %d, want 42", co.Delay)
	}
	if got := maxRunning.Load(); got > scoProbeConcurrency {
		t.Fatalf("max concurrent probes = %d, want <= %d", got, scoProbeConcurrency)
	} else if got < 2 {
		t.Fatalf("max concurrent probes = %d, want some parallelism", got)
	}
}

// Audit F7: a probe that never answers must not hang Sco. The
// whole-call deadline (here shrunk for the test) cuts it off and Sco
// returns the all-unreachable shape instead.
func TestScoGlobalDeadline(t *testing.T) {
	oldProbe, oldDeadline, oldTimeout := outboundProbe, scoDeadline, probeTimeout
	t.Cleanup(func() {
		outboundProbe, scoDeadline, probeTimeout = oldProbe, oldDeadline, oldTimeout
	})
	scoDeadline = 300 * time.Millisecond
	probeTimeout = 10 * time.Second // per-probe budget must NOT extend past the call deadline

	outboundProbe = func(ctx context.Context, e OutboundEntry) (int64, string) {
		<-ctx.Done() // a hung core start / dead server: only the context saves us
		return -1, "timeout"
	}

	start := time.Now()
	co := Sco(scoPayload(6))
	elapsed := time.Since(start)
	if elapsed > 3*time.Second {
		t.Fatalf("Sco took %v with hung probes; global deadline not enforced", elapsed)
	}
	if co.Delay != -1 || co.ProbeError != "timeout" {
		t.Fatalf("Sco with all probes cut off = delay %d reason %q, want -1/timeout",
			co.Delay, co.ProbeError)
	}
}

// Audit F7: each probe's context carries the per-probe budget
// (probeTimeout), which is what makes core start part of the timeout:
// throughOutboundProbe derives every stage's budget from this ctx.
func TestScoProbeContextHasDeadline(t *testing.T) {
	old := outboundProbe
	t.Cleanup(func() { outboundProbe = old })

	var sawDeadline atomic.Bool
	outboundProbe = func(ctx context.Context, e OutboundEntry) (int64, string) {
		if dl, ok := ctx.Deadline(); ok && time.Until(dl) <= probeTimeout {
			sawDeadline.Store(true)
		}
		return 7, ""
	}
	if co := Sco(scoPayload(2)); co.Delay != 7 {
		t.Fatalf("Sco delay = %d, want 7", co.Delay)
	}
	if !sawDeadline.Load() {
		t.Fatal("probe context had no deadline within probeTimeout")
	}
}
