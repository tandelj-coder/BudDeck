package dev.jigar.buddeck

import android.annotation.SuppressLint
import android.bluetooth.BluetoothDevice
import android.bluetooth.BluetoothSocket
import android.os.SystemClock
import java.io.IOException
import java.util.UUID
import java.util.concurrent.Executors
import java.util.concurrent.LinkedBlockingQueue
import java.util.concurrent.RejectedExecutionException

/** Owns the Bluetooth control connection and keeps trying while the buds are around. */
@SuppressLint("MissingPermission")
class BudsLink(private val device: BluetoothDevice, private val model: Model) {
    @Volatile private var closed = false
    @Volatile private var socket: BluetoothSocket? = null
    @Volatile private var session: Remote? = null
    private val work = Executors.newSingleThreadExecutor()
    private val thread = Thread(::loop, "buds-link").apply { start() }

    /** Sends a command off the main thread. Returns false when the buds are not ready. */
    fun run(block: Remote.() -> Unit): Boolean {
        val s = session?.takeIf { it.state.phase == Phase.READY } ?: return false
        if (closed) return false
        return try {
            work.execute { try { s.block() } catch (e: Exception) { Hub.log("send: $e"); drop() } }
            true
        } catch (_: RejectedExecutionException) { false } // closed a moment ago
    }

    fun close() { closed = true; drop(); thread.interrupt(); work.shutdown() }
    private fun drop() { try { socket?.close() } catch (_: IOException) {} }

    private fun loop() {
        var wait = 2_000L
        while (!closed) {
            Hub.set(BudsState(Phase.CONNECTING, device.name, model = model))
            val reason = try { talk { wait = 2_000L } } catch (e: Exception) {
                if (e is Session.Failed) e.message else {
                    Hub.log("link failed: ${e.message}")
                    "Could not open the control channel. Something else may be holding it: quit BudDeck on your Mac or PC, and force stop the ${when (model) { Model.JBL -> "JBL Headphones"; Model.NOTHING -> "Nothing X"; else -> "Xiaomi Earbuds" }} app."
                }
            } finally { drop(); session = null }
            if (closed) break
            Hub.log("link: $reason")
            Hub.set(BudsState(Phase.OFF, device.name, message = reason, model = model))
            try { Thread.sleep(wait) } catch (_: InterruptedException) { break }
            wait = (wait * 2).coerceAtMost(60_000)
        }
    }

    private fun talk(onReady: () -> Unit): String {
        val sock = open()
        val input = sock.inputStream
        val output = sock.outputStream
        val write = { b: ByteArray -> synchronized(output) { output.write(b); output.flush() } }
        val show = { st: BudsState ->
            if (st.phase == Phase.READY) onReady()
            if (!closed) Hub.set(st.copy(name = device.name))
        }
        val s: Remote = when (model) {
            Model.JBL -> JblSession(write, SystemClock::elapsedRealtime, show, Hub::log)
            Model.NOTHING -> NothingSession(write, SystemClock::elapsedRealtime, show, Hub::log, device.name)
            else -> Session(write, SystemClock::elapsedRealtime, show, Hub::log)
        }
        session = s
        // The socket read blocks, so a helper thread fills a queue and this one also gets to run timeouts.
        val chunks = LinkedBlockingQueue<ByteArray>()
        Thread({
            val buf = ByteArray(1024)
            try { while (true) { val n = input.read(buf); if (n < 0) break; chunks.put(buf.copyOf(n)) } } catch (_: Exception) {}
            chunks.put(ByteArray(0))
        }, "buds-read").start()
        s.start()
        while (!closed) {
            val c = chunks.poll(400, java.util.concurrent.TimeUnit.MILLISECONDS)
            if (c == null) { s.tick(); continue }
            if (c.isEmpty()) return "The headphones closed the connection."
            s.feed(c); s.tick()
        }
        return "Closed"
    }

    /** Three ways in, as a JBL app that works on Samsung phones does: some phones are slow to look up the service. */
    private fun open(): BluetoothSocket {
        try { Access.adapter0()?.let { if (it.isDiscovering) it.cancelDiscovery() } } catch (_: SecurityException) {}
        val service = when (model) { Model.JBL -> JBL; Model.NOTHING -> NOTHING; else -> BUDS }
        val channel = when (model) { Model.JBL -> 21; Model.BUDS -> 6; else -> null } // seen on real ones
        val ways = listOfNotNull<Pair<String, () -> BluetoothSocket>>(
            "insecure" to { device.createInsecureRfcommSocketToServiceRecord(service) },
            "secure" to { device.createRfcommSocketToServiceRecord(service) },
            channel?.let { c -> "channel $c" to { BluetoothDevice::class.java.getMethod("createInsecureRfcommSocket", Int::class.javaPrimitiveType).invoke(device, c) as BluetoothSocket } },
        )
        val why = ArrayList<String>()
        for ((name, make) in ways) {
            if (closed) break
            var s: BluetoothSocket? = null
            try {
                s = make(); socket = s
                s.connect()
                Hub.log("link: connected ($name)")
                return s
            } catch (e: Exception) {
                val cause = (e as? java.lang.reflect.InvocationTargetException)?.targetException ?: e
                if (cause is SecurityException) throw cause
                why += "$name: ${cause.message ?: cause.javaClass.simpleName}"
                try { s?.close() } catch (_: IOException) {}
                try { Thread.sleep(150) } catch (_: InterruptedException) { break }
            }
        }
        throw IOException(why.joinToString("; "))
    }


    private companion object {
        val BUDS: UUID = UUID.fromString("0000fd2d-0000-1000-8000-00805f9b34fb")
        val JBL: UUID = UUID.fromString("00000000-0000-0000-0099-aabbccddeeff")
        val NOTHING: UUID = UUID.fromString("aeac4a03-dff5-498f-843a-34487cf133eb")
    }
}
