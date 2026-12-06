package libv2ray

import (
	"fmt"
	"net/http"
	"net/http/httptest"
	"testing"
)

// Audit F1: the subscription fetch must verify TLS. The transport
// builder is the single construction site for the fetch client, so
// pin its configuration here: InsecureSkipVerify must stay false.
func TestSubscriptionTransportVerifiesTLS(t *testing.T) {
	transport := newSubscriptionTransport()
	if transport.TLSClientConfig == nil {
		t.Fatal("TLSClientConfig is nil; want an explicit verifying config")
	}
	if transport.TLSClientConfig.InsecureSkipVerify {
		t.Fatal("InsecureSkipVerify is true; subscription fetch must verify the server certificate (audit F1)")
	}
	client := prepareClient()
	ct, ok := client.Transport.(*http.Transport)
	if !ok {
		t.Fatalf("prepareClient transport = %T, want *http.Transport", client.Transport)
	}
	if ct.TLSClientConfig == nil || ct.TLSClientConfig.InsecureSkipVerify {
		t.Fatal("prepareClient must not construct an insecure transport (audit F1)")
	}
}

// Audit F1: a server presenting an untrusted (self-signed) certificate
// must be REFUSED — Bja reports "err", Gsh reports "err", and the raw
// fetch returns a TLS error. httptest's TLS server uses a self-signed
// cert for 127.0.0.1 that the system roots do not trust, which is
// exactly the MITM shape this fix defends against.
func TestSubscriptionFetchRejectsUntrustedCertificate(t *testing.T) {
	srv := httptest.NewTLSServer(http.HandlerFunc(func(w http.ResponseWriter, r *http.Request) {
		fmt.Fprintf(w, `{"configs":%s,"expire":"2027-01-01","size":"1 GB","hash":"abc123"}`, mockServers)
	}))
	t.Cleanup(srv.Close)
	t.Setenv(endpointEnvOverride, srv.URL+"/")

	if _, _, err := fetchSubscription(mockToken); err == nil {
		t.Fatal("fetchSubscription succeeded against a self-signed server; want a TLS verification error")
	} else if !isTLSError(err) {
		t.Fatalf("fetchSubscription error = %v; want a TLS error", err)
	}
	if gsi := Bja(mockToken); gsi.Servers != "err" {
		t.Fatalf("Bja against self-signed server = %.40q, want Servers=err", gsi.Servers)
	}
	if h := Gsh(mockToken); h != "err" {
		t.Fatalf("Gsh against self-signed server = %q, want err", h)
	}
}
