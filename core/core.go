package libv2ray

// Real core integration: in-process sing-box (box) and xray-core instances.
//
// sing-box owns TUN/VPN on the Kotlin side via Libbox CommandServer; the
// glue additionally runs short-lived sing-box instances in-process for:
//   - WarpToSPoint/WarpPoint: mixed (SOCKS) inbound -> WireGuard endpoint
//   - through-outbound latency probes for singbox/wireguard entries
// xray-core runs in-process for XrayPoint and xray-entry probes.
//
// Build tags (see README): with_gvisor,with_quic,with_wireguard,with_utls,
// badlinkname,tfogo_checklinkname0. Without with_wireguard/with_quic the
// corresponding endpoint/outbound types are stubs that error at config
// build time; host tests therefore run with the same tags.

import (
	"context"
	"fmt"
	"runtime"
	"strings"

	box "github.com/sagernet/sing-box"
	"github.com/sagernet/sing-box/include"
	"github.com/sagernet/sing-box/option"
	"github.com/sagernet/sing/common/json"
	"github.com/sagernet/sing/service/filemanager"

	xraycore "github.com/xtls/xray-core/core"
	"github.com/xtls/xray-core/infra/conf/serial"

	// xray handler registration, curated for mobile (RESEARCH section 2.2):
	// mandatory features
	_ "github.com/xtls/xray-core/app/dispatcher"
	_ "github.com/xtls/xray-core/app/proxyman/inbound"
	_ "github.com/xtls/xray-core/app/proxyman/outbound"
	// optional features used by the generated template
	_ "github.com/xtls/xray-core/app/dns"
	_ "github.com/xtls/xray-core/app/log"
	_ "github.com/xtls/xray-core/app/policy"
	_ "github.com/xtls/xray-core/app/router"
	_ "github.com/xtls/xray-core/app/stats"
	_ "github.com/xtls/xray-core/transport/internet/tagged/taggedimpl"
	// proxies (no commander/observatory/metrics/reverse/fakedns/commands)
	_ "github.com/xtls/xray-core/proxy/blackhole"
	_ "github.com/xtls/xray-core/proxy/dns"
	_ "github.com/xtls/xray-core/proxy/dokodemo"
	_ "github.com/xtls/xray-core/proxy/freedom"
	_ "github.com/xtls/xray-core/proxy/http"
	_ "github.com/xtls/xray-core/proxy/hysteria"
	_ "github.com/xtls/xray-core/proxy/loopback"
	_ "github.com/xtls/xray-core/proxy/masque"
	_ "github.com/xtls/xray-core/proxy/shadowsocks"
	_ "github.com/xtls/xray-core/proxy/socks"
	_ "github.com/xtls/xray-core/proxy/trojan"
	_ "github.com/xtls/xray-core/proxy/vless/inbound"
	_ "github.com/xtls/xray-core/proxy/vless/outbound"
	_ "github.com/xtls/xray-core/proxy/vmess/inbound"
	_ "github.com/xtls/xray-core/proxy/vmess/outbound"
	_ "github.com/xtls/xray-core/proxy/wireguard"
	// transports
	_ "github.com/xtls/xray-core/transport/internet/grpc"
	_ "github.com/xtls/xray-core/transport/internet/httpupgrade"
	_ "github.com/xtls/xray-core/transport/internet/hysteria"
	_ "github.com/xtls/xray-core/transport/internet/kcp"
	_ "github.com/xtls/xray-core/transport/internet/masque"
	_ "github.com/xtls/xray-core/transport/internet/reality"
	_ "github.com/xtls/xray-core/transport/internet/splithttp"
	_ "github.com/xtls/xray-core/transport/internet/tcp"
	_ "github.com/xtls/xray-core/transport/internet/tls"
	_ "github.com/xtls/xray-core/transport/internet/udp"
	_ "github.com/xtls/xray-core/transport/internet/websocket"
	_ "github.com/xtls/xray-core/transport/internet/xdrive"
	// transport headers
	_ "github.com/xtls/xray-core/transport/internet/headers/http"
	_ "github.com/xtls/xray-core/transport/internet/headers/noop"
)

// singBoxContext builds the registry context sing-box config parsing and
// box.New require, mirroring libbox.baseContext (minus platform DNS).
func singBoxContext() context.Context {
	ctx := context.Background()
	working := cachePath()
	if working == "" {
		working = "."
	}
	ctx = filemanager.WithDefault(ctx, working, working, 0, 0)
	return include.Context(ctx)
}

// parseSingBoxConfig decodes a generated sing-box config exactly as
// Libbox would (extended JSON with registry-aware option types).
func parseSingBoxConfig(configJSON string) (option.Options, error) {
	options, err := json.UnmarshalExtendedContext[option.Options](singBoxContext(), []byte(configJSON))
	if err != nil {
		return option.Options{}, fmt.Errorf("decode sing-box config: %w", err)
	}
	return options, nil
}

// checkSingBoxConfig validates a config by constructing (not starting) a
// box instance, mirroring libbox.CheckConfig semantics for glue-internal
// configs that have no TUN/platform requirements.
func checkSingBoxConfig(configJSON string) error {
	options, err := parseSingBoxConfig(configJSON)
	stripAndroidOnlyOptions(&options)
	if err != nil {
		return err
	}
	instance, err := box.New(box.Options{Context: singBoxContext(), Options: options})
	if err != nil {
		return err
	}
	return instance.Close()
}

// startSingBox parses and starts an in-process sing-box instance.
func startSingBox(configJSON string) (*box.Box, error) {
	options, err := parseSingBoxConfig(configJSON)
	stripAndroidOnlyOptions(&options)
	if err != nil {
		return nil, err
	}
	instance, err := box.New(box.Options{Context: singBoxContext(), Options: options})
	if err != nil {
		return nil, err
	}
	if err := instance.Start(); err != nil {
		_ = instance.Close()
		return nil, err
	}
	return instance, nil
}

// startXray builds and starts an in-process xray-core instance from the
// generated JSON config. Instances are single-use: Close discards them.
func startXray(configJSON string) (*xraycore.Instance, error) {
	conf, err := serial.DecodeJSONConfig(strings.NewReader(configJSON))
	if err != nil {
		return nil, fmt.Errorf("decode xray config: %w", err)
	}
	coreConf, err := conf.Build()
	if err != nil {
		return nil, fmt.Errorf("build xray config: %w", err)
	}
	instance, err := xraycore.New(coreConf)
	if err != nil {
		return nil, fmt.Errorf("create xray instance: %w", err)
	}
	if err := instance.Start(); err != nil {
		_ = instance.Close()
		return nil, fmt.Errorf("start xray instance: %w", err)
	}
	return instance, nil
}

// buildXrayConfig decodes+builds without starting (config test seam).
func buildXrayConfig(configJSON string) error {
	conf, err := serial.DecodeJSONConfig(strings.NewReader(configJSON))
	if err != nil {
		return fmt.Errorf("decode xray config: %w", err)
	}
	_, err = conf.Build()
	if err != nil {
		return fmt.Errorf("build xray config: %w", err)
	}
	return nil
}

// stripAndroidOnlyOptions removes options sing-box rejects off-Android
// (host tests); on Android the generated configs keep them verbatim.
func stripAndroidOnlyOptions(options *option.Options) {
	if runtime.GOOS != "android" && options.Route != nil {
		options.Route.OverrideAndroidVPN = false
	}
}
