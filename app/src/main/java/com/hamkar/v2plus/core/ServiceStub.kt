package com.hamkar.v2plus.core

import android.os.Binder
import android.os.IBinder
import android.os.IInterface
import android.os.Parcel
import android.os.RemoteCallbackList

/**
 * Minimal re-implementation of the original's hand-written AIDL stub for
 * "com.hamkar.v2plus.IService" (status query + log/status callbacks).
 *
 * Wire contract recovered from the original:
 *  - IService transaction 1: returns the service status ordinal
 *    (0 Stopped, 1 Starting, 2 Started, 3 Stopping)
 *  - IService transaction 2: register an IServiceCallback binder
 *  - IService transaction 3: unregister an IServiceCallback binder
 *  - IServiceCallback transaction 1: onStatusChanged(status ordinal)
 *  - IServiceCallback transaction 3: onLog(message)
 */
class ServiceStub(private val statusProvider: () -> Int) : Binder() {

    interface ServiceCallback : IInterface

    private class CallbackProxy(val binder: IBinder) : ServiceCallback {
        override fun asBinder(): IBinder = binder

        fun onStatusChanged(statusOrdinal: Int) {
            val data = Parcel.obtain()
            val reply = Parcel.obtain()
            try {
                data.writeInterfaceToken(DESCRIPTOR_CALLBACK)
                data.writeInt(statusOrdinal)
                binder.transact(TRANSACTION_CALLBACK_STATUS, data, reply, 0)
                reply.readException()
            } catch (e: Exception) {
                // Dead or non-conforming callback; RemoteCallbackList prunes it.
            } finally {
                data.recycle()
                reply.recycle()
            }
        }

        fun onLog(message: String) {
            val data = Parcel.obtain()
            val reply = Parcel.obtain()
            try {
                data.writeInterfaceToken(DESCRIPTOR_CALLBACK)
                data.writeString(message)
                binder.transact(TRANSACTION_CALLBACK_LOG, data, reply, 0)
                reply.readException()
            } catch (e: Exception) {
                // See onStatusChanged.
            } finally {
                data.recycle()
                reply.recycle()
            }
        }
    }

    val callbacks = RemoteCallbackList<ServiceCallback>()

    init {
        attachInterface(null, DESCRIPTOR)
    }

    fun broadcastStatus(statusOrdinal: Int) {
        val count = callbacks.beginBroadcast()
        try {
            for (i in 0 until count) {
                (callbacks.getBroadcastItem(i) as? CallbackProxy)?.onStatusChanged(statusOrdinal)
            }
        } finally {
            callbacks.finishBroadcast()
        }
    }

    fun broadcastLog(message: String) {
        val count = callbacks.beginBroadcast()
        try {
            for (i in 0 until count) {
                (callbacks.getBroadcastItem(i) as? CallbackProxy)?.onLog(message)
            }
        } finally {
            callbacks.finishBroadcast()
        }
    }

    fun kill() {
        callbacks.kill()
    }

    override fun onTransact(code: Int, data: Parcel, reply: Parcel?, flags: Int): Boolean {
        if (code == IBinder.INTERFACE_TRANSACTION) {
            reply?.writeString(DESCRIPTOR)
            return true
        }
        if (code in 1..16777215) {
            data.enforceInterface(DESCRIPTOR)
        }
        when (code) {
            TRANSACTION_GET_STATUS -> {
                reply?.writeNoException()
                reply?.writeInt(statusProvider())
                return true
            }
            TRANSACTION_REGISTER_CALLBACK -> {
                val callback = wrapCallback(data.readStrongBinder())
                if (callback != null) callbacks.register(callback)
                reply?.writeNoException()
                return true
            }
            TRANSACTION_UNREGISTER_CALLBACK -> {
                val callback = wrapCallback(data.readStrongBinder())
                if (callback != null) callbacks.unregister(callback)
                return true
            }
        }
        return super.onTransact(code, data, reply, flags)
    }

    private fun wrapCallback(binder: IBinder?): ServiceCallback? {
        if (binder == null) return null
        val local = binder.queryLocalInterface(DESCRIPTOR_CALLBACK)
        return if (local is ServiceCallback) local else CallbackProxy(binder)
    }

    companion object {
        const val DESCRIPTOR = "com.hamkar.v2plus.IService"
        const val DESCRIPTOR_CALLBACK = "com.hamkar.v2plus.IServiceCallback"

        private const val TRANSACTION_GET_STATUS = 1
        private const val TRANSACTION_REGISTER_CALLBACK = 2
        private const val TRANSACTION_UNREGISTER_CALLBACK = 3

        private const val TRANSACTION_CALLBACK_STATUS = 1
        private const val TRANSACTION_CALLBACK_LOG = 3
    }
}
