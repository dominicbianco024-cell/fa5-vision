package com.fa5.vision

/**
 * Novatek dashcam HTTP commands (http://192.168.1.254/?custom=1&cmd=…). Most of these cams refuse
 * setting changes while recording, so a refused change is retried with recording paused, then
 * recording is always switched back on.
 */
object Novatek {
    const val LIVEVIEW_SIZE = 2010
    const val LIVEVIEW_START = 2015
    const val RECORD = 2001
    const val PIP_STYLE = 3028
    const val ALL_STATUS = 3014

    fun status(xml: String?): Int? = Regex("<Status>\\s*(-?\\d+)").find(xml ?: "")?.groupValues?.get(1)?.toIntOrNull()

    fun send(host: String, cmd: Int, par: Int? = null, timeout: Int = 2500): Int? {
        val url = "http://$host/?custom=1&cmd=$cmd" + (if (par != null) "&par=$par" else "")
        val r = StreamScanner.httpGet(url, timeout)
        val st = status(r)
        StreamDebug.add("NVT $cmd${if (par != null) " par=$par" else ""} → ${st ?: r?.replace(Regex("\\s+"), " ")?.take(80) ?: "no reply"}")
        return st
    }

    /** Current value of a setting, from the cam's all-settings dump (3014). */
    fun current(host: String, cmd: Int): Int? {
        val r = StreamScanner.httpGet("http://$host/?custom=1&cmd=$ALL_STATUS", 3000) ?: return null
        return Regex("<Cmd>\\s*$cmd\\s*</Cmd>\\s*<Status>\\s*(-?\\d+)").find(r)?.groupValues?.get(1)?.toIntOrNull()
    }

    /** Change a setting; returns the cam's status (0 = OK, negative = refused, null = no answer). */
    fun change(host: String, cmd: Int, par: Int): Int? {
        var st = send(host, cmd, par)
        if (st != null && st < 0) {
            send(host, RECORD, 0)
            try { Thread.sleep(800) } catch (_: InterruptedException) { }
            st = send(host, cmd, par)
            send(host, RECORD, 1)
            try { Thread.sleep(400) } catch (_: InterruptedException) { }
        }
        // restart the live view so the new setting shows up in the stream
        send(host, LIVEVIEW_START, 0, 1500)
        try { Thread.sleep(300) } catch (_: InterruptedException) { }
        send(host, LIVEVIEW_START, 1, 1500)
        return st
    }

    /** "http://h/?custom=1&cmd=3028&par=2" -> (h, 3028, 2) */
    fun parse(url: String): Triple<String, Int, Int>? {
        val m = Regex("https?://([^/?]+).*[?&]cmd=(\\d+).*[?&]par=(-?\\d+)").find(url) ?: return null
        return Triple(m.groupValues[1], m.groupValues[2].toInt(), m.groupValues[3].toInt())
    }
}
