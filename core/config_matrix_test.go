package libv2ray

// Protocol x dialect x mode config-validation matrix.
//
// The app crashed on connect with the new core; the prime suspect class
// is a generated config the new sing-box/xray rejects (server-supplied
// outbounds in either dialect, possibly with legacy fields from the
// sing-box 1.10 / older xray era). Every sample below goes through the
// exact glue path Kotlin uses at connect time:
//
//   core "singbox":   Sco-convert -> GenSingBoxConnJson -> libbox
//                     ParseConfig + box construction (Iran .srs loaded)
//   core "xray":      Sco-convert -> GenXrayJson -> xray
//                     DecodeJSONConfig + Build; plus the TUN->SOCKS
//                     sing-box config that fronts it
//   core "wireguard": parseWarpOutbound -> genWarpSocksConfig -> box
//                     construction; legacy sing-box WireGuard outbound
//                     shape also via GenSingBoxConnJson
//
// Samples intentionally mix modern and legacy fields (allowInsecure,
// domain_strategy, sniff, inet4_address, udp_over_tcp bool, alter_id,
// spiderX, ...) because the subscription server may still emit them.

import (
	"encoding/json"
	"fmt"
	"testing"

	"github.com/sagernet/sing-box/experimental/libbox"
)

const (
	testUUID       = "11111111-2222-3333-4444-555555555555"
	testRealityPub = "AQIDBAUGBwgJCgsMDQ4PEBESExQVFhcYGRobHB0eHyA="
	testWGPriv     = "BwcHBwcHBwcHBwcHBwcHBwcHBwcHBwcHBwcHBwcHBwc="
	testWGPub      = "CQkJCQkJCQkJCQkJCQkJCQkJCQkJCQkJCQkJCQkJCQk="
	testWGPSK      = "AwMDAwMDAwMDAwMDAwMDAwMDAwMDAwMDAwMDAwMDAwM="
)

// singBoxSamples: protocol name -> server-supplied outbound (sing-box
// dialect, legacy fields included where the old server may emit them).
func singBoxSamples() map[string]string {
	return map[string]string{
		"vless-ws": fmt.Sprintf(`{
			"type":"vless","server":"example.com","server_port":443,
			"uuid":%q,"packet_encoding":"xudp",
			"domain_strategy":"prefer_ipv4",
			"tls":{"enabled":true,"server_name":"example.com","insecure":false,
				"alpn":["h2","http/1.1"],
				"utls":{"enabled":true,"fingerprint":"chrome"}},
			"transport":{"type":"ws","path":"/ws","headers":{"Host":"example.com"},
				"max_early_data":2048,"early_data_header_name":"Sec-WebSocket-Protocol"}
		}`, testUUID),
		"vless-reality-vision": fmt.Sprintf(`{
			"type":"vless","server":"203.0.113.10","server_port":443,
			"uuid":%q,"flow":"xtls-rprx-vision","domain_strategy":"prefer_ipv4",
			"tls":{"enabled":true,"server_name":"www.microsoft.com",
				"utls":{"enabled":true,"fingerprint":"chrome"},
				"reality":{"enabled":true,"public_key":%q,"short_id":"abcd"}}
		}`, testUUID, testRealityPub),
		"trojan": `{
			"type":"trojan","server":"example.com","server_port":443,
			"password":"secret","domain_strategy":"prefer_ipv4",
			"tls":{"enabled":true,"server_name":"example.com","insecure":true,
				"alpn":["h2","http/1.1"]}
		}`,
		"vmess-ws": fmt.Sprintf(`{
			"type":"vmess","server":"example.com","server_port":443,
			"uuid":%q,"security":"auto","alter_id":0,
			"tls":{"enabled":true,"server_name":"example.com"},
			"transport":{"type":"ws","path":"/vmess","headers":{"Host":"example.com"}}
		}`, testUUID),
		"shadowsocks": `{
			"type":"shadowsocks","server":"example.com","server_port":8388,
			"method":"aes-256-gcm","password":"secret","udp_over_tcp":true
		}`,
		"shadowsocks-2022": `{
			"type":"shadowsocks","server":"example.com","server_port":8388,
			"method":"2022-blake3-aes-256-gcm",
			"password":"AAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAA="
		}`,
		"hysteria2": `{
			"type":"hysteria2","server":"example.com","server_port":443,
			"password":"secret","up_mbps":100,"down_mbps":200,
			"obfs":{"type":"salamander","password":"obfs-secret"},
			"tls":{"enabled":true,"server_name":"example.com","insecure":true,"alpn":["h3"]}
		}`,
		"tuic": fmt.Sprintf(`{
			"type":"tuic","server":"example.com","server_port":443,
			"uuid":%q,"password":"secret","congestion_control":"bbr",
			"udp_relay_mode":"native","zero_rtt_handshake":false,
			"tls":{"enabled":true,"server_name":"example.com","insecure":true,"alpn":["h3"]}
		}`, testUUID),
		// Legacy pre-endpoint sing-box WireGuard outbound (1.10 era).
		"wireguard-legacy-outbound": fmt.Sprintf(`{
			"type":"wireguard","server":"162.159.192.1","server_port":2408,
			"private_key":%q,"peer_public_key":%q,"pre_shared_key":%q,
			"reserved":[1,2,3],"mtu":1408,
			"local_address":["172.16.0.2/32","2606:4700:110::2/128"]
		}`, testWGPriv, testWGPub, testWGPSK),
		// Junk legacy fields a 1.10-era server might attach to any
		// outbound; generation must not choke on them.
		"vless-legacy-junk-fields": fmt.Sprintf(`{
			"type":"vless","server":"example.com","server_port":443,
			"uuid":%q,"sniff":true,"sniff_override_destination":true,
			"inet4_address":"172.19.0.1/30","domain_strategy":"prefer_ipv4",
			"tls":{"enabled":true,"server_name":"example.com"}
		}`, testUUID),
		// detour to an outbound that is not embedded in the generated
		// config must not fail box construction.
		"trojan-detour-missing": `{
			"type":"trojan","server":"example.com","server_port":443,
			"password":"secret","detour":"some-other-outbound",
			"tls":{"enabled":true,"server_name":"example.com"}
		}`,
		"vless-grpc": fmt.Sprintf(`{
			"type":"vless","server":"example.com","server_port":443,
			"uuid":%q,
			"tls":{"enabled":true,"server_name":"example.com"},
			"transport":{"type":"grpc","service_name":"grpc-service"}
		}`, testUUID),
		"vless-httpupgrade": fmt.Sprintf(`{
			"type":"vless","server":"example.com","server_port":443,
			"uuid":%q,
			"tls":{"enabled":true,"server_name":"example.com"},
			"transport":{"type":"httpupgrade","host":"example.com","path":"/upgrade"}
		}`, testUUID),
		// Panels sometimes emit server_port as a string.
		"trojan-string-port": `{
			"type":"trojan","server":"example.com","server_port":"443",
			"password":"secret",
			"tls":{"enabled":true,"server_name":"example.com"}
		}`,
		// R1: numeric fields as strings at any depth (audit shapes).
		"hysteria2-string-mbps": `{
			"type":"hysteria2","server":"example.com","server_port":443,
			"password":"secret","up_mbps":"100","down_mbps":"200",
			"tls":{"enabled":true,"server_name":"example.com","alpn":["h3"]}
		}`,
		"vmess-string-alter-id": fmt.Sprintf(`{
			"type":"vmess","server":"example.com","server_port":443,
			"uuid":%q,"alter_id":"0","security":"auto",
			"tls":{"enabled":true,"server_name":"example.com"}
		}`, testUUID),
		"vless-string-multiplex-limits": fmt.Sprintf(`{
			"type":"vless","server":"example.com","server_port":443,
			"uuid":%q,
			"multiplex":{"enabled":true,"protocol":"smux","max_connections":"4","min_streams":"2"},
			"tls":{"enabled":true,"server_name":"example.com"}
		}`, testUUID),
		"trojan-float-string-port": `{
			"type":"trojan","server":"example.com","server_port":"443.0",
			"password":"secret",
			"tls":{"enabled":true,"server_name":"example.com"}
		}`,
		// R3: xray mux block in a sing-box entry (panel reusing one
		// outbound template for both cores) — translated to smux
		// multiplex instead of failing the strict decoder.
		"vless-xray-mux-translated": fmt.Sprintf(`{
			"type":"vless","server":"example.com","server_port":443,
			"uuid":%q,"mux":{"enabled":true,"concurrency":8,"xudpConcurrency":16},
			"tls":{"enabled":true,"server_name":"example.com"}
		}`, testUUID),
		// R3: Vision flow + multiplex — converter disables multiplex;
		// the remaining config is the vless-reality-vision shape.
		"vless-vision-multiplex-disabled": fmt.Sprintf(`{
			"type":"vless","server":"203.0.113.10","server_port":443,
			"uuid":%q,"flow":"xtls-rprx-vision",
			"multiplex":{"enabled":true,"protocol":"smux"},
			"tls":{"enabled":true,"server_name":"www.microsoft.com",
				"utls":{"enabled":true,"fingerprint":"chrome"},
				"reality":{"enabled":true,"public_key":%q,"short_id":"abcd"}}
		}`, testUUID, testRealityPub),
		// R2: xray-only top-level keys in a sing-box entry are
		// stripped (strict decoder rejects them); sni is preserved
		// as tls.server_name.
		"vless-xray-junk-keys": fmt.Sprintf(`{
			"type":"vless","server":"example.com","server_port":443,
			"uuid":%q,"protocol":"vless","sni":"example.com",
			"streamSettings":{"network":"ws"},
			"tls":{"enabled":true}
		}`, testUUID),
		"anytls": `{
			"type":"anytls","server":"example.com","server_port":443,
			"password":"secret","idle_session_check_interval":"30s",
			"idle_session_timeout":"30s","min_idle_session":5,
			"tls":{"enabled":true,"server_name":"example.com","insecure":false,
				"utls":{"enabled":true,"fingerprint":"chrome"}}
		}`,
		"vless-multiplex-smux": fmt.Sprintf(`{
			"type":"vless","server":"example.com","server_port":443,
			"uuid":%q,"packet_encoding":"xudp",
			"multiplex":{"enabled":true,"protocol":"smux","max_connections":4,
				"min_streams":4,"padding":true},
			"tls":{"enabled":true,"server_name":"example.com"}
		}`, testUUID),
		"trojan-multiplex-h2mux-ws": `{
			"type":"trojan","server":"example.com","server_port":443,
			"password":"secret",
			"multiplex":{"enabled":true,"protocol":"h2mux","max_streams":32},
			"tls":{"enabled":true,"server_name":"example.com"},
			"transport":{"type":"ws","path":"/trojan","headers":{"Host":"example.com"}}
		}`,
		"vmess-multiplex-yamux-grpc": fmt.Sprintf(`{
			"type":"vmess","server":"example.com","server_port":443,
			"uuid":%q,"security":"auto",
			"multiplex":{"enabled":true,"protocol":"yamux","max_connections":2},
			"tls":{"enabled":true,"server_name":"example.com"},
			"transport":{"type":"grpc","service_name":"vmess-grpc"}
		}`, testUUID),
		"vless-http-h2-transport": fmt.Sprintf(`{
			"type":"vless","server":"example.com","server_port":443,
			"uuid":%q,
			"tls":{"enabled":true,"server_name":"example.com","alpn":["h2"]},
			"transport":{"type":"http","host":["example.com"],"path":"/h2",
				"method":"GET","idle_timeout":"15s","ping_timeout":"15s"}
		}`, testUUID),
		"trojan-grpc": `{
			"type":"trojan","server":"example.com","server_port":443,
			"password":"secret",
			"tls":{"enabled":true,"server_name":"example.com"},
			"transport":{"type":"grpc","service_name":"trojan-grpc","idle_timeout":"15s"}
		}`,
		// ECH (stdlib in 1.14, no with_ech tag) + TLS fragment + uTLS.
		"vless-tls-ech-fragment-utls": fmt.Sprintf(`{
			"type":"vless","server":"example.com","server_port":443,
			"uuid":%q,"packet_encoding":"packetaddr",
			"tls":{"enabled":true,"server_name":"example.com","fragment":true,
				"record_fragment":true,"min_version":"1.3",
				"ech":{"enabled":true,"query_server_name":"example.com"},
				"utls":{"enabled":true,"fingerprint":"firefox"}},
			"transport":{"type":"ws","path":"/ws","headers":{"Host":"example.com"}}
		}`, testUUID),
		"shadowsocks-plugin-obfs": `{
			"type":"shadowsocks","server":"example.com","server_port":8388,
			"method":"aes-256-gcm","password":"secret",
			"plugin":"obfs-local","plugin_opts":"obfs=http;obfs-host=example.com",
			"network":"tcp"
		}`,
		"shadowsocks-uot-object": `{
			"type":"shadowsocks","server":"example.com","server_port":8388,
			"method":"chacha20-ietf-poly1305","password":"secret",
			"udp_over_tcp":{"enabled":true,"version":2},"network":"tcp,udp"
		}`,
		"hysteria2-port-hopping": `{
			"type":"hysteria2","server":"example.com","server_port":443,
			"server_ports":["20000:30000"],"hop_interval":"30s",
			"password":"secret","up_mbps":50,"down_mbps":100,
			"tls":{"enabled":true,"server_name":"example.com","alpn":["h3"]}
		}`,
		"tuic-udp-over-stream": fmt.Sprintf(`{
			"type":"tuic","server":"example.com","server_port":443,
			"uuid":%q,"password":"secret","congestion_control":"cubic",
			"udp_relay_mode":"quic","udp_over_stream":true,"heartbeat":"10s",
			"tls":{"enabled":true,"server_name":"example.com","alpn":["h3"]}
		}`, testUUID),
		// Legacy dialer fields panels may still emit.
		"vless-legacy-dialer-fields": fmt.Sprintf(`{
			"type":"vless","server":"example.com","server_port":443,
			"uuid":%q,"network":"tcp,udp","udp_fragment":true,
			"domain_resolver":"dns-direct","connect_timeout":"5s",
			"tls":{"enabled":true,"server_name":"example.com","disable_sni":false}
		}`, testUUID),
	}
}

// xraySamples: protocol name -> server-supplied outbound (xray dialect,
// legacy fields included).
func xraySamples() map[string]string {
	return map[string]string{
		"vless-ws": fmt.Sprintf(`{
			"protocol":"vless",
			"settings":{"vnext":[{"address":"example.com","port":443,
				"users":[{"id":%q,"encryption":"none","flow":""}]}]},
			"streamSettings":{"network":"ws","security":"tls",
				"tlsSettings":{"serverName":"example.com","allowInsecure":true,
					"alpn":["h2","http/1.1"],"fingerprint":"chrome"},
				"wsSettings":{"path":"/ws","headers":{"Host":"example.com"}}}
		}`, testUUID),
		"vless-reality-vision": fmt.Sprintf(`{
			"protocol":"vless",
			"settings":{"vnext":[{"address":"203.0.113.10","port":443,
				"users":[{"id":%q,"encryption":"none","flow":"xtls-rprx-vision"}]}]},
			"streamSettings":{"network":"tcp","security":"reality",
				"realitySettings":{"serverName":"www.microsoft.com",
					"fingerprint":"chrome","publicKey":%q,"shortId":"abcd",
					"spiderX":"/"}}
		}`, testUUID, testRealityPub),
		"trojan": `{
			"protocol":"trojan",
			"settings":{"servers":[{"address":"example.com","port":443,
				"password":"secret","level":0}]},
			"streamSettings":{"network":"tcp","security":"tls",
				"tlsSettings":{"serverName":"example.com","allowInsecure":true}}
		}`,
		"vmess-ws": fmt.Sprintf(`{
			"protocol":"vmess",
			"settings":{"vnext":[{"address":"example.com","port":443,
				"users":[{"id":%q,"alterId":0,"security":"auto"}]}]},
			"streamSettings":{"network":"ws","security":"tls",
				"tlsSettings":{"serverName":"example.com","allowInsecure":false},
				"wsSettings":{"path":"/vmess","headers":{"Host":"example.com"}}}
		}`, testUUID),
		"shadowsocks": `{
			"protocol":"shadowsocks",
			"settings":{"servers":[{"address":"example.com","port":8388,
				"method":"aes-256-gcm","password":"secret","ota":false,"level":0}]},
			"streamSettings":{"network":"tcp"}
		}`,
		"hysteria2": `{
			"protocol":"hysteria",
			"settings":{"version":2,"address":"example.com","port":443},
			"streamSettings":{"network":"hysteria","security":"tls",
				"tlsSettings":{"serverName":"example.com","allowInsecure":true,"alpn":["h3"]},
				"hysteriaSettings":{"version":2,"auth":"secret"}}
		}`,
		"wireguard": fmt.Sprintf(`{
			"protocol":"wireguard",
			"settings":{"secretKey":%q,"address":["172.16.0.2/32","2606:4700:110::2/128"],
				"peers":[{"publicKey":%q,"preSharedKey":%q,
					"endpoint":"162.159.192.1:2408","keepAlive":25}],
				"mtu":1408,"reserved":[1,2,3]}
		}`, testWGPriv, testWGPub, testWGPSK),
		// Real subscription payloads carry a mux object (device log shape:
		// outbound {mux,protocol,settings,streamSettings,tag}).
		"vmess-mux-ws": fmt.Sprintf(`{
			"protocol":"vmess","mux":{"enabled":true,"concurrency":8,"xudpConcurrency":16},
			"settings":{"vnext":[{"address":"example.com","port":443,
				"users":[{"id":%q,"alterId":0,"security":"auto"}]}]},
			"streamSettings":{"network":"ws","security":"tls",
				"tlsSettings":{"serverName":"example.com"},
				"wsSettings":{"path":"/vmess","headers":{"Host":"example.com"}}}
		}`, testUUID),
		// R1: nested vnext port / alterId / level as strings
		// (V2Board-style panels stringify numbers at any depth).
		"vmess-string-port": fmt.Sprintf(`{
			"protocol":"vmess",
			"settings":{"vnext":[{"address":"example.com","port":"443",
				"users":[{"id":%q,"alterId":"0","level":"0","security":"auto"}]}]},
			"streamSettings":{"network":"ws","security":"tls",
				"tlsSettings":{"serverName":"example.com"},
				"wsSettings":{"path":"/vmess","headers":{"Host":"example.com"}}}
		}`, testUUID),
		// R3: Vision flow + enabled mux — converter removes mux;
		// the remaining config is the vless-reality-vision shape.
		"vless-vision-mux-disabled": fmt.Sprintf(`{
			"protocol":"vless","mux":{"enabled":true,"concurrency":8},
			"settings":{"vnext":[{"address":"203.0.113.10","port":443,
				"users":[{"id":%q,"encryption":"none","flow":"xtls-rprx-vision"}]}]},
			"streamSettings":{"network":"tcp","security":"reality",
				"realitySettings":{"serverName":"www.microsoft.com",
					"fingerprint":"chrome","publicKey":%q,"shortId":"abcd",
					"spiderX":"/"}}
		}`, testUUID, testRealityPub),
		"vless-xhttp": fmt.Sprintf(`{
			"protocol":"vless",
			"settings":{"vnext":[{"address":"example.com","port":443,
				"users":[{"id":%q,"encryption":"none"}]}]},
			"streamSettings":{"network":"xhttp","security":"tls",
				"tlsSettings":{"serverName":"example.com","alpn":["h2"]},
				"xhttpSettings":{"path":"/xhttp","host":"example.com","mode":"auto"}}
		}`, testUUID),
		"vless-splithttp-legacy-name": fmt.Sprintf(`{
			"protocol":"vless",
			"settings":{"vnext":[{"address":"example.com","port":443,
				"users":[{"id":%q,"encryption":"none"}]}]},
			"streamSettings":{"network":"splithttp","security":"tls",
				"tlsSettings":{"serverName":"example.com"},
				"splithttpSettings":{"path":"/split","host":"example.com"}}
		}`, testUUID),
		"vless-grpc-multimode": fmt.Sprintf(`{
			"protocol":"vless",
			"settings":{"vnext":[{"address":"example.com","port":443,
				"users":[{"id":%q,"encryption":"none"}]}]},
			"streamSettings":{"network":"grpc","security":"tls",
				"tlsSettings":{"serverName":"example.com"},
				"grpcSettings":{"serviceName":"grpc-service","multiMode":true}}
		}`, testUUID),
		"trojan-ws": `{
			"protocol":"trojan",
			"settings":{"servers":[{"address":"example.com","port":443,"password":"secret"}]},
			"streamSettings":{"network":"ws","security":"tls",
				"tlsSettings":{"serverName":"example.com"},
				"wsSettings":{"path":"/trojan","headers":{"Host":"example.com"}}}
		}`,
		"vmess-tcp-http-header": fmt.Sprintf(`{
			"protocol":"vmess",
			"settings":{"vnext":[{"address":"example.com","port":80,
				"users":[{"id":%q,"alterId":0,"security":"auto"}]}]},
			"streamSettings":{"network":"tcp","security":"none",
				"tcpSettings":{"header":{"type":"http","request":{"path":["/"],
					"headers":{"Host":["example.com"]}}}}}
		}`, testUUID),
		"shadowsocks-2022": `{
			"protocol":"shadowsocks",
			"settings":{"servers":[{"address":"example.com","port":8388,
				"method":"2022-blake3-aes-256-gcm",
				"password":"AAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAA="}]},
			"streamSettings":{"network":"tcp,udp"}
		}`,
	}
}

func TestConfigMatrixSingBoxDialect(t *testing.T) {
	InitV2Env(assetsDir(t), "", t.TempDir())
	for name, outbound := range singBoxSamples() {
		t.Run(name, func(t *testing.T) {
			entry := OutboundEntry{Core: "singbox", Outbound: json.RawMessage(outbound)}
			converted, err := convertOutbound(entry)
			if err != nil {
				t.Fatalf("convertOutbound: %v", err)
			}
			for _, irDirect := range []bool{true, false} {
				cfg := GenSingBoxConnJson(converted, "0.0.0.0", 20800, irDirect)
				if cfg == "" {
					t.Fatalf("GenSingBoxConnJson(irDirect=%v) empty", irDirect)
				}
				if err := libbox.ParseConfig(cfg); err != nil {
					t.Errorf("irDirect=%v libbox.ParseConfig: %v", irDirect, err)
				}
				if err := checkSingBoxConfig(cfg); err != nil {
					t.Errorf("irDirect=%v checkSingBoxConfig: %v", irDirect, err)
				}
			}
			mixed := GenSingBoxMixedJson(converted, "127.0.0.1", 20801)
			if mixed == "" {
				t.Fatal("GenSingBoxMixedJson empty")
			}
			if err := checkSingBoxConfig(mixed); err != nil {
				t.Errorf("mixed checkSingBoxConfig: %v", err)
			}
		})
	}
}

func TestConfigMatrixXrayDialect(t *testing.T) {
	InitV2Env(assetsDir(t), "", t.TempDir())
	for name, outbound := range xraySamples() {
		t.Run(name, func(t *testing.T) {
			entry := OutboundEntry{Core: "xray", Outbound: json.RawMessage(outbound)}
			converted, err := convertOutbound(entry)
			if err != nil {
				t.Fatalf("convertOutbound: %v", err)
			}
			cfg := GenXrayJson(converted, "127.0.0.1", GetFreePort())
			if cfg == "" {
				t.Fatal("GenXrayJson empty")
			}
			if err := buildXrayConfig(cfg); err != nil {
				t.Errorf("buildXrayConfig: %v", err)
			}
			// Build alone does not create the outbound handler; Start
			// catches unregistered protocols/transports (e.g. a missing
			// proxy/hysteria import) that would crash connect on device.
			instance, err := startXray(cfg)
			if err != nil {
				t.Errorf("startXray: %v", err)
			} else {
				_ = instance.Close()
			}
			// The sing-box TUN front-end that pairs with XrayPoint.
			tun := GenSingBoxTunToSocks("0.0.0.0", 20800, true)
			if err := libbox.ParseConfig(tun); err != nil {
				t.Errorf("tunToSocks ParseConfig: %v", err)
			}
			if err := checkSingBoxConfig(tun); err != nil {
				t.Errorf("tunToSocks checkSingBoxConfig: %v", err)
			}
		})
	}
}

func TestConfigMatrixWarpShapes(t *testing.T) {
	InitV2Env(assetsDir(t), "", t.TempDir())
	shapes := map[string]string{
		"singbox-endpoint": fmt.Sprintf(`{"type":"wireguard","private_key":%q,
			"address":["172.16.0.2/32","2606:4700:110::2/128"],
			"peers":[{"address":"162.159.192.1","port":2408,"public_key":%q,
				"pre_shared_key":%q,"reserved":[1,2,3]}]}`,
			testWGPriv, testWGPub, testWGPSK),
		"singbox-legacy-outbound": singBoxSamples()["wireguard-legacy-outbound"],
		"flat-warp-plus": fmt.Sprintf(`{"private_key":%q,"peer_public_key":%q,
			"endpoint":"162.159.192.1:2408","ipv4":"172.16.0.2/32",
			"ipv6":"2606:4700:110::2/128","reserved":[1,2,3]}`,
			testWGPriv, testWGPub),
		"xray-wireguard": xraySamples()["wireguard"],
	}
	for name, outbound := range shapes {
		t.Run(name, func(t *testing.T) {
			id, endpoint, ok := parseWarpOutbound(outbound)
			if !ok {
				t.Fatalf("parseWarpOutbound not ok for %s", name)
			}
			cfg, err := genWarpSocksConfig(id, endpoint, "127.0.0.1", 20800)
			if err != nil {
				t.Fatalf("genWarpSocksConfig: %v", err)
			}
			if err := checkSingBoxConfig(cfg); err != nil {
				t.Errorf("warp socks checkSingBoxConfig: %v", err)
			}
		})
	}
}

// TestSingBoxTemplateSemantics pins DNS-hijack / IR-direct / UDP-relay
// structure of the generated sing-box configs (direct + tun-to-socks):
// hijack-dns must catch port 53, IR rule-sets must precede it only when
// irDirect is on, remote DNS detours through the proxy, and the TUN /
// SOCKS upstream keep UDP relay enabled.
func TestSingBoxTemplateSemantics(t *testing.T) {
	InitV2Env(assetsDir(t), "", t.TempDir())
	entry := OutboundEntry{Core: "singbox", Outbound: json.RawMessage(singBoxSamples()["vless-ws"])}
	converted, err := convertOutbound(entry)
	if err != nil {
		t.Fatal(err)
	}
	type routeRule struct {
		Port    []int  `json:"port"`
		Action  string `json:"action"`
		RuleSet string `json:"rule_set"`
	}
	parse := func(cfg string) (rules []routeRule, raw map[string]any) {
		if err := json.Unmarshal([]byte(cfg), &raw); err != nil {
			t.Fatal(err)
		}
		route, _ := raw["route"].(map[string]any)
		b, _ := json.Marshal(route["rules"])
		_ = json.Unmarshal(b, &rules)
		if route["final"] != "proxy-singbox" {
			t.Errorf("route.final = %v", route["final"])
		}
		return rules, raw
	}
	for _, irDirect := range []bool{true, false} {
		for name, cfg := range map[string]string{
			"conn":       GenSingBoxConnJson(converted, "0.0.0.0", 20800, irDirect),
			"tunToSocks": GenSingBoxTunToSocks("127.0.0.1", 20800, irDirect),
		} {
			rules, raw := parse(cfg)
			hijack := -1
			for i, r := range rules {
				if r.Action == "hijack-dns" {
					hijack = i
					if len(r.Port) != 1 || r.Port[0] != 53 {
						t.Errorf("%s irDirect=%v hijack ports %v", name, irDirect, r.Port)
					}
				}
				if r.RuleSet != "" && !irDirect {
					t.Errorf("%s irDirect=false but rule_set rule present", name)
				}
			}
			if hijack < 0 {
				t.Errorf("%s irDirect=%v: no hijack-dns rule", name, irDirect)
			}
			// Hijack must precede IR-direct rules, else DNS to an
			// Iranian resolver matches geoip-ir and leaks direct.
			for i, r := range rules {
				if r.RuleSet != "" && i < hijack {
					t.Errorf("%s irDirect=%v: rule_set rule %d before hijack-dns %d", name, irDirect, i, hijack)
				}
			}
			dns, _ := raw["dns"].(map[string]any)
			servers, _ := dns["servers"].([]any)
			remote, _ := servers[0].(map[string]any)
			if remote["detour"] != "proxy-singbox" {
				t.Errorf("%s dns-remote detour = %v", name, remote["detour"])
			}
			inbounds, _ := raw["inbounds"].([]any)
			tun, _ := inbounds[0].(map[string]any)
			if tun["endpoint_independent_nat"] != true {
				t.Errorf("%s TUN endpoint_independent_nat = %v (UDP relay)", name, tun["endpoint_independent_nat"])
			}
			if err := checkSingBoxConfig(cfg); err != nil {
				t.Errorf("%s irDirect=%v check: %v", name, irDirect, err)
			}
		}
	}
	// SOCKS upstream (xray/Warp front-end) must relay UDP over TCP.
	var raw map[string]any
	_ = json.Unmarshal([]byte(GenSingBoxTunToSocks("127.0.0.1", 20800, true)), &raw)
	outbounds, _ := raw["outbounds"].([]any)
	socks, _ := outbounds[0].(map[string]any)
	if socks["udp_over_tcp"] != true {
		t.Errorf("socks upstream udp_over_tcp = %v", socks["udp_over_tcp"])
	}
}
