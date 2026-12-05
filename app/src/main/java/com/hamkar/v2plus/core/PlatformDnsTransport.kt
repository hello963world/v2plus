package com.hamkar.v2plus.core

import android.net.DnsResolver
import android.os.Build
import android.os.CancellationSignal
import io.nekohasekai.libbox.ExchangeContext
import io.nekohasekai.libbox.Func
import io.nekohasekai.libbox.LocalDNSTransport
import java.net.InetAddress
import java.util.concurrent.Executors

/**
 * Local DNS transport handed to libbox: raw DNS via DnsResolver on API 29+,
 * plain lookups through the default network otherwise (same split as the
 * original v4/v + v4/t + v4/u implementation). Both exchange() and lookup()
 * report through the same ExchangeContext in this libbox version.
 */
object PlatformDnsTransport : LocalDNSTransport {

    private val executor = Executors.newCachedThreadPool()

    override fun raw(): Boolean = Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q

    override fun exchange(ctx: ExchangeContext, message: ByteArray) {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.Q) {
            ctx.errorCode(-1)
            return
        }
        val network = try {
            DefaultNetworkMonitor.requireNetwork()
        } catch (e: Exception) {
            ctx.errorCode(-1)
            return
        }
        val signal = CancellationSignal()
        ctx.onCancel(Func { signal.cancel() })
        DnsResolver.getInstance().rawQuery(
            network, message, DnsResolver.FLAG_NO_RETRY, executor, signal,
            object : DnsResolver.Callback<ByteArray> {
                override fun onAnswer(answer: ByteArray, rcode: Int) {
                    ctx.rawSuccess(answer)
                }

                override fun onError(error: DnsResolver.DnsException) {
                    try {
                        ctx.errorCode(error.code)
                    } catch (e: Exception) {
                        ctx.errorCode(-1)
                    }
                }
            }
        )
    }

    override fun lookup(ctx: ExchangeContext, network: String, domain: String) {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            lookupModern(ctx, network, domain)
        } else {
            lookupLegacy(ctx, domain)
        }
    }

    private fun lookupModern(ctx: ExchangeContext, network: String, domain: String) {
        val net = try {
            DefaultNetworkMonitor.requireNetwork()
        } catch (e: Exception) {
            ctx.errorCode(-1)
            return
        }
        val signal = CancellationSignal()
        ctx.onCancel(Func { signal.cancel() })
        val resolver = DnsResolver.getInstance()
        val callback = object : DnsResolver.Callback<Collection<InetAddress>> {
            override fun onAnswer(answer: Collection<InetAddress>, rcode: Int) {
                ctx.success(answer.joinToString("\n") { it.hostAddress ?: "" })
            }

            override fun onError(error: DnsResolver.DnsException) {
                try {
                    ctx.errorCode(error.code)
                } catch (e: Exception) {
                    ctx.errorCode(-1)
                }
            }
        }
        when {
            network.contains("4") ->
                resolver.query(net, domain, DnsResolver.TYPE_A, 1, executor, signal, callback)
            network.endsWith("6") ->
                resolver.query(net, domain, DnsResolver.TYPE_AAAA, 1, executor, signal, callback)
            else ->
                resolver.query(net, domain, 1, executor, signal, callback)
        }
    }

    private fun lookupLegacy(ctx: ExchangeContext, domain: String) {
        executor.execute {
            try {
                val net = DefaultNetworkMonitor.requireNetwork()
                val addresses = net.getAllByName(domain)
                ctx.success(addresses.joinToString("\n") { it.hostAddress ?: "" })
            } catch (e: Exception) {
                ctx.errorCode(-1)
            }
        }
    }
}
