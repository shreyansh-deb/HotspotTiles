package com.syp.hotspottiles

import android.os.Looper
import android.os.Process
import org.json.JSONObject
import java.io.BufferedReader
import java.io.BufferedWriter
import java.io.InputStreamReader
import java.io.OutputStreamWriter
import java.net.InetAddress
import java.net.ServerSocket
import java.net.Socket
import java.nio.charset.StandardCharsets
import java.util.concurrent.Executors
import kotlin.system.exitProcess

object HotspotDaemon {

    const val HOST = "127.0.0.1"
    const val PORT = 24567

    @Suppress("DEPRECATION")
    @JvmStatic
    fun main(args: Array<String>) {
        if (Looper.getMainLooper() == null) {
            Looper.prepareMainLooper()
        }

        val service = HotspotUserService()
        val serverSocket = try {
            ServerSocket(PORT, 16, InetAddress.getByName(HOST)).apply {
                reuseAddress = true
            }
        } catch (t: Throwable) {
            System.err.println("HotspotDaemon failed to bind $HOST:$PORT: ${t.stackTraceToString()}")
            System.err.flush()
            exitProcess(1)
        }

        println("HotspotDaemon listening on $HOST:$PORT (uid=${Process.myUid()}, pid=${Process.myPid()})")
        System.out.flush()

        service.startStateMonitor()

        val workerPool = Executors.newCachedThreadPool()
        val acceptThread = Thread({
            try {
                while (!serverSocket.isClosed) {
                    val client = serverSocket.accept()
                    workerPool.execute { handleClient(client, service) }
                }
            } catch (t: Throwable) {
                System.err.println("HotspotDaemon accept loop stopped: ${t.stackTraceToString()}")
                System.err.flush()
            } finally {
                runCatching { serverSocket.close() }
                workerPool.shutdown()
            }
        }, "HotspotDaemon-Accept")
        acceptThread.start()

        Looper.loop()
    }

    private fun handleClient(socket: Socket, service: HotspotUserService) {
        try {
            socket.use { s ->
                s.soTimeout = 10_000
                val reader = BufferedReader(InputStreamReader(s.getInputStream(), StandardCharsets.UTF_8))
                val writer = BufferedWriter(OutputStreamWriter(s.getOutputStream(), StandardCharsets.UTF_8))
                val line = reader.readLine()?.trim() ?: return
                val response = dispatchCommand(line, service)
                writer.write(response)
                writer.write("\n")
                writer.flush()
            }
        } catch (t: Throwable) {
            System.err.println("HotspotDaemon client error: ${t.message}")
            System.err.flush()
        }
    }

    private fun dispatchCommand(command: String, service: HotspotUserService): String {
        return when (command) {
            "PING" -> """{"ok":true,"daemon":true}"""
            "STATUS" -> toSingleLineJson(service.status)
            "CAPABILITIES" -> toSingleLineJson(service.capabilities)
            "PRESET 1" -> toSingleLineJson(service.togglePreset(1))
            "PRESET 2" -> toSingleLineJson(service.togglePreset(2))
            "PRESET 3" -> toSingleLineJson(service.togglePreset(3))
            "STOP" -> toSingleLineJson(service.stopHotspot())
            else -> JSONObject().apply {
                put("ok", false)
                put("error", "Unknown command: $command")
            }.toString()
        }
    }

    private fun toSingleLineJson(raw: String): String {
        return try {
            JSONObject(raw).toString()
        } catch (_: Throwable) {
            raw.replace('\r', ' ').replace('\n', ' ')
        }
    }
}
