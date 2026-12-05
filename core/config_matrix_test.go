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
