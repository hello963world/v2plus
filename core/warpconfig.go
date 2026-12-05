package libv2ray

import (
	"encoding/json"
	"fmt"
	"net"
	"strconv"
	"strings"
)

// Warp data plane: sing-box WireGuard endpoint (research section 3.2a), replacing
// the old warp-plus wiresocks SOCKS hop. Identity registration + endpoint
// scanning live in warp.go; this file turns an identity into sing-box
// configs and parses server-supplied WireGuard outbound JSON.

// warpEndpointObject renders the sing-box WireGuard endpoint for an
// identity at a chosen endpoint (host:port). Tag is "proxy-singbox" so
// existing route.final / DNS detour references keep working.
func warpEndpointObject(id *warpIdentity, endpoint string) (map[string]any, error) {
	host, portStr, err := net.SplitHostPort(endpoint)
	if err != nil {
		return nil, fmt.Errorf("warp endpoint %q: %w", endpoint, err)
	}
	port, err := strconv.Atoi(portStr)
	if err != nil || port <= 0 || port > 65535 {
		return nil, fmt.Errorf("warp endpoint %q: bad port", endpoint)
	}
	addresses := []string{}
	if id.IPv4 != "" {
		addresses = append(addresses, id.IPv4)
	}
	if id.IPv6 != "" {
		addresses = append(addresses, id.IPv6)
	}
	if len(addresses) == 0 {
		return nil, fmt.Errorf("warp identity has no interface addresses")
	}
	reserved := make([]int, 0, 3)
	for _, b := range id.Reserved {
		reserved = append(reserved, int(b))
	}
	peer := map[string]any{
		"address":                       host,
		"port":                          port,
		"public_key":                    id.PeerPublicKey,
		"allowed_ips":                   []string{"0.0.0.0/0", "::/0"},
		"persistent_keepalive_interval": 25,
	}
	if len(reserved) == 3 {
		peer["reserved"] = reserved
	}
	return map[string]any{
		"type":        "wireguard",
		"tag":         "proxy-singbox",
		"mtu":         1408,
		"address":     addresses,
		"private_key": id.PrivateKey,
		"peers":       []any{peer},
	}, nil
}

// genWarpSocksConfig builds the WarpToSPoint/WarpPoint config: mixed
// (SOCKS+HTTP) inbound on listenIP:listenPort routed to the WG endpoint.
// This preserves the old dispatch shape (sing-box TUN -> local SOCKS ->
// Warp) while the Warp hop itself is now a sing-box endpoint.
func genWarpSocksConfig(id *warpIdentity, endpoint, listenIP string, listenPort int64) (string, error) {
	ep, err := warpEndpointObject(id, endpoint)
	if err != nil {
		return "", err
	}
	cfg := map[string]any{
		"log": map[string]any{"disabled": true, "level": "fatal"},
		"dns": map[string]any{
			"servers": []any{
				map[string]any{"type": "udp", "tag": "dns-remote", "server": "8.8.8.8", "detour": "proxy-singbox"},
				map[string]any{"type": "local", "tag": "dns-direct", "detour": "direct"},
			},
			"strategy": "prefer_ipv4",
			"final":    "dns-remote",
		},
		"inbounds": []any{
			map[string]any{"type": "mixed", "tag": "mixed-in", "listen": listenIP, "listen_port": listenPort},
		},
		"endpoints": []any{ep},
		"outbounds": []any{
			map[string]any{"type": "direct", "tag": "direct"},
		},
		"route": map[string]any{
			"override_android_vpn": true,
			"final":                "proxy-singbox",
			"rules": []any{
				map[string]any{"port": []int{53}, "action": "hijack-dns"},
			},
		},
	}
	b, err := json.Marshal(cfg)
	if err != nil {
		return "", err
	}
	return string(b), nil
}

// GenWarpTunJson registers (or loads the cached) Warp identity, scans for
// an endpoint per SetWarpSettings, and returns a full sing-box TUN config
// whose route.final is the WireGuard endpoint -- the no-SOCKS-hop dispatch
// variant for the Kotlin port. It performs network I/O (registration/scan)
// and blocks; call it off the UI thread. Returns "" on failure.
func GenWarpTunJson(listenIP string, listenPort int64, irDirect bool) string {
	id, endpoint, err := prepareWarp()
	if err != nil {
		return ""
	}
	ep, err := warpEndpointObject(id, endpoint)
	if err != nil {
		return ""
	}
	epJSON, err := json.Marshal(ep)
	if err != nil {
		return ""
	}
	// Reuse template B shape but move the endpoint out of "outbounds":
	// build via GenSingBoxConnJson with a direct placeholder is wrong, so
	// assemble from the template pieces directly.
	mixed := fmt.Sprintf(
		`, { "listen": %s, "listen_port": %d, "tag": "mixed-in", "type": "mixed" }`,
		strconv.Quote(listenIP), listenPort)
	out, err := substitute(singBoxTemplate,
		"%%INBOUNDS%%", tunInbound+mixed,
		"%%OUTBOUND%%", `{ "type": "direct", "tag": "proxy-singbox-direct" }`,
		"%%IRDIRECTRULES%%", irRules(irDirect),
		"%%ASSETSPATH%%", assetsPath(),
	)
	if err != nil {
		return ""
	}
	// Inject endpoints array before the closing brace. route.final and
	// the DNS detour already reference tag "proxy-singbox", which the
	// endpoint carries.
	out = strings.TrimSuffix(strings.TrimSpace(out), "}") +
		`, "endpoints": [` + string(epJSON) + `] }`
	if !json.Valid([]byte(out)) {
		return ""
	}
	return out
}

// prepareWarp registers/loads the identity and applies endpoint scanning
// per the env Warp settings pushed via SetWarpSettings.
func prepareWarp() (*warpIdentity, string, error) {
	env.mu.RLock()
	v4, v6, scan := env.warpV4, env.warpV6, env.warpScan
	env.mu.RUnlock()
	id, err := registerWarp(cachePath(), "")
	if err != nil {
		return nil, "", err
	}
	endpoint, err := scanWarpEndpoint(id.Endpoint, v4, v6, scan)
	if err != nil {
		// Scanner failure is non-fatal: it returns the default endpoint.
		endpoint = id.Endpoint
	}
	return id, endpoint, nil
}

// parseWarpOutbound interprets a server-supplied wireguard-core outbound
// JSON as a Warp identity. Accepted shapes (dialect-neutral, tolerant):
//   - sing-box WG endpoint/outbound: {private_key, address:[...],
//     peers:[{address, port, public_key, reserved:[...]}]}
//   - flat warp-plus style: {private_key, public_key/peer_public_key,
//     endpoint:"host:port", ipv4/address_v4, ipv6/address_v6,
//     reserved:"base64"|[b,b,b], license}
//
// Returns ok=false when the JSON carries no usable key material (caller
// then registers a fresh identity; a "license" field is still honoured
// via warpLicenseFromOutbound).
func parseWarpOutbound(outbound string) (id *warpIdentity, endpoint string, ok bool) {
	var obj map[string]any
	if err := json.Unmarshal([]byte(outbound), &obj); err != nil {
		return nil, "", false
	}
	id = &warpIdentity{}
	id.PrivateKey, _ = obj["private_key"].(string)
	if id.PrivateKey == "" {
		return nil, "", false
	}
	if v, isStr := obj["license"].(string); isStr {
		id.License = v
	}
	// Addresses: sing-box list or flat fields.
	if arr, isArr := obj["address"].([]any); isArr {
		for _, a := range arr {
			if s, isStr := a.(string); isStr {
				if strings.Contains(s, ":") {
					id.IPv6 = s
				} else {
					id.IPv4 = s
				}
			}
		}
	}
	for _, k := range []string{"ipv4", "address_v4", "v4"} {
		if s, isStr := obj[k].(string); isStr && s != "" {
			id.IPv4 = s
		}
	}
	for _, k := range []string{"ipv6", "address_v6", "v6"} {
		if s, isStr := obj[k].(string); isStr && s != "" {
			id.IPv6 = s
		}
	}
	// Peer: sing-box peers[0] or flat fields.
	if peers, isArr := obj["peers"].([]any); isArr && len(peers) > 0 {
		if peer, isObj := peers[0].(map[string]any); isObj {
			id.PeerPublicKey, _ = peer["public_key"].(string)
			addr, _ := peer["address"].(string)
			port := intOf(peer["port"])
			if addr != "" && port != 0 {
				endpoint = net.JoinHostPort(addr, strconv.Itoa(port))
			}
			id.Reserved = reservedBytes(peer["reserved"])
		}
	}
	if id.PeerPublicKey == "" {
		for _, k := range []string{"peer_public_key", "public_key"} {
			if s, isStr := obj[k].(string); isStr && s != "" {
				id.PeerPublicKey = s
				break
			}
		}
	}
	if endpoint == "" {
		if s, isStr := obj["endpoint"].(string); isStr {
			endpoint = s
		}
	}
	if len(id.Reserved) == 0 {
		id.Reserved = reservedBytes(obj["reserved"])
	}
	if id.PeerPublicKey == "" || endpoint == "" || (id.IPv4 == "" && id.IPv6 == "") {
		return nil, "", false
	}
	return id, endpoint, true
}

func reservedBytes(v any) []byte {
	switch r := v.(type) {
	case []any:
		out := make([]byte, 0, len(r))
		for _, n := range r {
			out = append(out, byte(intOf(n)))
		}
		if len(out) == 3 {
			return out
		}
	case string:
		// base64 client_id form; decode via JSON []byte semantics.
		var b []byte
		if err := json.Unmarshal([]byte(strconv.Quote(r)), &b); err == nil && len(b) == 3 {
			return b
		}
	}
	return nil
}

func warpLicenseFromOutbound(outbound string) string {
	var obj map[string]any
	if err := json.Unmarshal([]byte(outbound), &obj); err != nil {
		return ""
	}
	license, _ := obj["license"].(string)
	return license
}
