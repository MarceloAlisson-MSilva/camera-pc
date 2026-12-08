package com.example.camerapc

import java.io.BufferedOutputStream
import java.net.ServerSocket
import java.net.Socket
import java.util.concurrent.atomic.AtomicInteger
import java.util.concurrent.locks.ReentrantLock
import kotlin.concurrent.thread
import kotlin.concurrent.withLock


class MjpegServer(private val port: Int) {
    @Volatile private var running = false
    @Volatile private var latest: ByteArray? = null
    private var frameId = 0L
    private val lock = ReentrantLock()
    private val cond = lock.newCondition()
    private var serverSocket: ServerSocket? = null
    private val clients = AtomicInteger(0)

    fun clientCount() = clients.get()

    fun start() {
        running = true
        thread(name = "mjpeg-accept") {
            try {
                val ss = ServerSocket(port)
                serverSocket = ss
                while (running) {
                    val client = ss.accept()
                    thread(name = "mjpeg-client") { serve(client) }
                }
            } catch (_: Exception) {
            }
        }
    }

    fun stop() {
        running = false
        try { serverSocket?.close() } catch (_: Exception) {}
        lock.withLock { cond.signalAll() }
    }

    fun push(jpeg: ByteArray) {
        lock.withLock {
            latest = jpeg
            frameId++
            cond.signalAll()
        }
    }

    private fun serve(client: Socket) {
        clients.incrementAndGet()
        try {
            client.use { s ->
                s.tcpNoDelay = true
                val reader = s.getInputStream().bufferedReader()
                // lê (e ignora) o cabeçalho da requisição
                while (true) {
                    val line = reader.readLine() ?: return
                    if (line.isEmpty()) break
                }
                val out = BufferedOutputStream(s.getOutputStream())
                out.write(
                    ("HTTP/1.1 200 OK\r\n" +
                        "Content-Type: multipart/x-mixed-replace; boundary=frame\r\n" +
                        "Cache-Control: no-cache\r\n" +
                        "Connection: close\r\n\r\n").toByteArray()
                )
                out.flush()
                var last = -1L
                while (running) {
                    val frame = lock.withLock {
                        while (running && frameId == last) cond.await()
                        last = frameId
                        latest
                    } ?: continue
                    out.write(
                        ("--frame\r\nContent-Type: image/jpeg\r\nContent-Length: ${frame.size}\r\n\r\n")
                            .toByteArray()
                    )
                    out.write(frame)
                    out.write("\r\n".toByteArray())
                    out.flush()
                }
            }
        } catch (_: Exception) {
        } finally {
            clients.decrementAndGet()
        }
    }
}
