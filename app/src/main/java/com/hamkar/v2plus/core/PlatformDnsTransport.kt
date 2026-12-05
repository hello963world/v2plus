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

    // Bounded: a cached pool grows one thread per concurrent DNS
    // exchange burst and keeps them for 60 s; 8 is ample for
    // resolver callbacks and caps thread/stack memory.
    private val executor = Executors.newFixedThreadPool(8)

    override fun raw(): Boolean = Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q

    // ExchangeContext callbacks run on resolver/executor threads with
    // no error return into Go: an exception there crashes the process.
    private fun safeError(ctx: ExchangeContext) {
        try {
            ctx.errorCode(-1)
        } catch (ignored: Exception) {
            // Context already completed/cancelled.
        }
    }

    override fun exchange(ctx: ExchangeContext, message: ByteArray) {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.Q) {
            safeError(ctx)
            return
        }
        val network = try {
            DefaultNetworkMonitor.requireNetwork()
        } catch (e: Exception) {
            safeError(ctx)
            return
        }
        val signal = CancellationSignal()
        ctx.onCancel(Func { signal.cancel() })
        DnsResolver.getInstance().rawQuery(
            network, message, DnsResolver.FLAG_NO_RETRY, executor, signal,
            object : DnsResolver.Callback<ByteArray> {
                override fun onAnswer(answer: ByteArray, rcode: Int) {
                    try {
                        ctx.rawSuccess(answer)
                    } catch (ignored: Exception) {
                        // Context already completed/cancelled.
                    }
                }

                override fun onError(error: DnsResolver.DnsException) {
                    try {
                        ctx.errorCode(error.code)
                    } catch (e: Exception) {
                        safeError(ctx)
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
            safeError(ctx)
            return
        }
        val signal = CancellationSignal()
        ctx.onCancel(Func { signal.cancel() })
        val resolver = DnsResolver.getInstance()
        val callback = object : DnsResolver.Callback<Collection<InetAddress>> {
            override fun onAnswer(answer: Collection<InetAddress>, rcode: Int) {
                try {
                    ctx.success(
                        answer.mapNotNull { it.hostAddress?.substringBefore('%') }
                            .joinToString("\n")
                    )
                } catch (ignored: Exception) {
                    // Context already completed/cancelled.
                }
            }

            override fun onError(error: DnsResolver.DnsException) {
                try {
                    ctx.errorCode(error.code)
                } catch (e: Exception) {
                    safeError(ctx)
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
                ctx.success(
                    addresses.mapNotNull { it.hostAddress?.substringBefore('%') }
                        .joinToString("\n")
                )
            } catch (e: Exception) {
                safeError(ctx)
            }
        }
    }
}
