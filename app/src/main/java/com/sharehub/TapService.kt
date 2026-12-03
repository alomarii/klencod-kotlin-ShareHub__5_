package com.sharehub

import android.nfc.cardemulation.HostApduService
import android.os.Bundle

object Tap {
    @Volatile var token: String? = null
    /** F0 + "ShareH" — must match res/xml/apduservice.xml */
    val AID = byteArrayOf(0xF0.toByte(), 0x53, 0x68, 0x61, 0x72, 0x65, 0x48)
}

/** The sending phone answers the receiver's NFC SELECT with a one-time token. */
class TapService : HostApduService() {
    override fun processCommandApdu(c: ByteArray, extras: Bundle?): ByteArray {
        val t = Tap.token
        val isSelect = c.size >= 5 && c[1] == 0xA4.toByte()
        return if (isSelect && t != null) t.toByteArray() + byteArrayOf(0x90.toByte(), 0x00)
        else byteArrayOf(0x6A, 0x82.toByte())
    }
    override fun onDeactivated(reason: Int) {}
}
