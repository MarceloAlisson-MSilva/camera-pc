package com.example.camerapc

import android.Manifest
import android.content.Intent
import android.content.pm.PackageManager
import android.graphics.Color
import android.os.Build
import android.os.Bundle
import android.provider.Settings
import android.view.Gravity
import android.view.ViewGroup
import android.view.WindowManager
import android.widget.Button
import android.widget.FrameLayout
import android.widget.LinearLayout
import android.widget.TextView
import androidx.activity.result.contract.ActivityResultContracts
import androidx.appcompat.app.AppCompatActivity
import androidx.camera.core.CameraSelector
import androidx.camera.core.Preview
import androidx.camera.lifecycle.ProcessCameraProvider
import androidx.camera.view.PreviewView
import androidx.core.content.ContextCompat
import java.net.Inet4Address
import java.net.NetworkInterface

class MainActivity : AppCompatActivity() {

    private lateinit var previewView: PreviewView
    private lateinit var info: TextView
    private lateinit var startStop: Button
    private var preview: Preview? = null

    private val permissionLauncher =
        registerForActivityResult(ActivityResultContracts.RequestMultiplePermissions()) {
            refresh()
        }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        window.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)

        previewView = PreviewView(this)
        info = TextView(this).apply {
            setTextColor(Color.WHITE)
            textSize = 16f
        }
        startStop = Button(this).apply { setOnClickListener { onStartStop() } }
        val switchBtn = Button(this).apply {
            text = "Trocar câmera"
            setOnClickListener { onSwitchCamera() }
        }
        val batteryBtn = Button(this).apply {
            text = "Bateria: não otimizar"
            setOnClickListener {
                startActivity(Intent(Settings.ACTION_IGNORE_BATTERY_OPTIMIZATION_SETTINGS))
            }
        }

        val panel = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setBackgroundColor(0x99000000.toInt())
            setPadding(24, 16, 24, 16)
            addView(info)
            addView(startStop)
            addView(switchBtn)
            addView(batteryBtn)
        }

        val root = FrameLayout(this)
        root.addView(
            previewView,
            FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT)
        )
        root.addView(
            panel,
            FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT,
                ViewGroup.LayoutParams.WRAP_CONTENT,
                Gravity.TOP or Gravity.START
            )
        )
        setContentView(root)

        val needed = mutableListOf<String>()
        if (!hasCamera()) needed += Manifest.permission.CAMERA
        if (Build.VERSION.SDK_INT >= 33 &&
            ContextCompat.checkSelfPermission(this, Manifest.permission.POST_NOTIFICATIONS)
            != PackageManager.PERMISSION_GRANTED
        ) needed += Manifest.permission.POST_NOTIFICATIONS
        if (needed.isNotEmpty()) permissionLauncher.launch(needed.toTypedArray())
    }

    override fun onStart() {
        super.onStart()
        CameraService.onStateChanged = { refresh() }
        refresh()
    }

    override fun onStop() {
        CameraService.onStateChanged = null
        unbindPreview()
        super.onStop()
    }

    private fun hasCamera() =
        ContextCompat.checkSelfPermission(this, Manifest.permission.CAMERA) ==
            PackageManager.PERMISSION_GRANTED

    private fun onStartStop() {
        if (CameraService.running) {
            startService(Intent(this, CameraService::class.java).setAction(CameraService.ACTION_STOP))
        } else if (hasCamera()) {
            unbindPreview() // a câmera passa a ser do serviço
            ContextCompat.startForegroundService(
                this,
                Intent(this, CameraService::class.java).setAction(CameraService.ACTION_START)
            )
        } else {
            permissionLauncher.launch(arrayOf(Manifest.permission.CAMERA))
        }
    }

    private fun onSwitchCamera() {
        CameraService.useBackCamera = !CameraService.useBackCamera
        if (CameraService.running) {
            startService(Intent(this, CameraService::class.java).setAction(CameraService.ACTION_SWITCH))
        } else if (hasCamera()) {
            bindPreview()
        }
    }

    private fun refresh() {
        val running = CameraService.running
        startStop.text = if (running) "Parar transmissão" else "Iniciar transmissão"
        info.text = if (running) {
            "Transmitindo.\nIP no PC: ${localIp()}\n"
        } else {
            "IP no PC: ${localIp()}\nToque em Iniciar para transmitir."
        }
        if (running) unbindPreview() else if (hasCamera()) bindPreview()
    }

    /** Prévia só aparece quando NÃO está transmitindo (a câmera é de um dono por vez). */
    private fun bindPreview() {
        val future = ProcessCameraProvider.getInstance(this)
        future.addListener({
            if (CameraService.running || !hasCamera()) return@addListener
            val provider = future.get()
            preview?.let { provider.unbind(it) }
            val p = Preview.Builder().build().also { it.setSurfaceProvider(previewView.surfaceProvider) }
            val selector = if (CameraService.useBackCamera) CameraSelector.DEFAULT_BACK_CAMERA
            else CameraSelector.DEFAULT_FRONT_CAMERA
            try {
                provider.bindToLifecycle(this, selector, p)
                preview = p
            } catch (_: Exception) {
            }
        }, ContextCompat.getMainExecutor(this))
    }

    private fun unbindPreview() {
        val p = preview ?: return
        preview = null
        val future = ProcessCameraProvider.getInstance(this)
        future.addListener({ runCatching { future.get().unbind(p) } }, ContextCompat.getMainExecutor(this))
    }

    private fun localIp(): String {
        try {
            for (ni in NetworkInterface.getNetworkInterfaces()) {
                if (!ni.isUp || ni.isLoopback) continue
                val n = ni.name
                if (!n.startsWith("wlan") && !n.startsWith("ap") && !n.startsWith("swlan")) continue
                for (addr in ni.inetAddresses) {
                    if (addr is Inet4Address && addr.isSiteLocalAddress) {
                        return addr.hostAddress ?: continue
                    }
                }
            }
        } catch (_: Exception) {
        }
        return "<IP-do-celular>"
    }
}
