package com.ubergeek42.WeechatAndroid.utils

import android.os.ParcelFileDescriptor
import androidx.annotation.RequiresApi
import java.net.Socket


@RequiresApi(37)
object NetworkBlockedReason {
    const val ANDROID_NETWORK_BLOCKED_REASON_LNP = 1

    init {
        System.loadLibrary("native-lib")
    }

    @JvmStatic
    private external fun getNetworkBlockedReason(fd: Int): Int

    /**
     * Returns whether the socket was blocked due to local network protection.
     * The call be performed after `SocketTimeoutException` and before closing the socket,
     * that is, while the file descriptor is still valid.
     * Similarly to reading `SO_ERROR`, reading this error code resets it.
     *
     * See https://developer.android.com/privacy-and-security/local-network-permission
     */
    fun connectionWasBlockedDueToLocalNetworkProtection(socket: Socket): Boolean {
        val fd = ParcelFileDescriptor.fromSocket(socket).fd
        return getNetworkBlockedReason(fd) == ANDROID_NETWORK_BLOCKED_REASON_LNP
    }
}
