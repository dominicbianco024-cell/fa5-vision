package com.fa5.home

import android.app.Activity
import android.app.PendingIntent
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.hardware.usb.UsbConstants
import android.hardware.usb.UsbDevice
import android.hardware.usb.UsbDeviceConnection
import android.hardware.usb.UsbManager
import android.os.Build
import android.os.Bundle

/** Finds the USB speaker and gets permission to drive it directly, without the head unit's own USB audio. */
class UsbSpeaker(private val ctx: Context, private val changed: () -> Unit) {
    private val um = ctx.getSystemService(Context.USB_SERVICE) as UsbManager
    private var answer: ((Boolean) -> Unit)? = null

    private val rx = object : BroadcastReceiver() {
        override fun onReceive(c: Context, i: Intent) {
            if (i.action == ASK) { val ok = find()?.let { allowed(it) } == true; changed(); answer?.invoke(ok); answer = null } else changed()
        }
    }
    init {
        val f = IntentFilter(ASK).apply { addAction(UsbManager.ACTION_USB_DEVICE_ATTACHED); addAction(UsbManager.ACTION_USB_DEVICE_DETACHED) }
        if (Build.VERSION.SDK_INT >= 33) ctx.registerReceiver(rx, f, Context.RECEIVER_NOT_EXPORTED) else ctx.registerReceiver(rx, f)
    }

    /** A USB device that takes sound. If there are several, the JBL wins. */
    fun find(): UsbDevice? = try { um.deviceList.values.filter { plays(it) }.maxByOrNull { if (name(it).contains("JBL", true)) 1 else 0 } } catch (_: Exception) { null }

    private fun plays(d: UsbDevice): Boolean {
        for (i in 0 until d.interfaceCount) {
            val f = d.getInterface(i)
            if (f.interfaceClass != UsbConstants.USB_CLASS_AUDIO || f.interfaceSubclass != 2) continue
            for (k in 0 until f.endpointCount) { val e = f.getEndpoint(k); if (e.type == UsbConstants.USB_ENDPOINT_XFER_ISOC && e.direction == UsbConstants.USB_DIR_OUT) return true }
        }
        return false
    }
    fun name(d: UsbDevice): String = try { d.productName ?: "USB speaker" } catch (_: Exception) { "USB speaker" }
    fun allowed(d: UsbDevice): Boolean = try { um.hasPermission(d) } catch (_: Exception) { false }

    /** Android's own "allow access" box. [then] gets the answer. */
    fun ask(d: UsbDevice, then: (Boolean) -> Unit = {}) {
        answer = then
        val pi = PendingIntent.getBroadcast(ctx, 7, Intent(ASK).setPackage(ctx.packageName), if (Build.VERSION.SDK_INT >= 31) PendingIntent.FLAG_MUTABLE else 0)
        try { um.requestPermission(d, pi) } catch (_: Exception) { answer = null; then(false) }
    }
    fun open(d: UsbDevice): UsbDeviceConnection? = try { um.openDevice(d) } catch (_: Exception) { null }

    private companion object { const val ASK = "com.fa5.home.USB_OK" }
}

/** Exists so Android can offer "always allow FA5 Home to use the speaker" when it is plugged in. Shows nothing. */
class UsbGrantActivity : Activity() {
    override fun onCreate(b: Bundle?) { super.onCreate(b); finish() }
}
