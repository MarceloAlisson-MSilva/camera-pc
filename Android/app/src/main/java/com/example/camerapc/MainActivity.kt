package com.example.camerapc

import android.Manifest
import android.content.Intent
import android.content.pm.PackageManager
import android.graphics.Color
import android.os.Build
import android.os.Bundle
import android.provider.Settings
import android.view.Gravity
import android.view.Surface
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
    private val prefs by lazy { getSharedPreferences("camerapc", MODE_PRIVATE) }

    private val permissionLauncher =
        registerForActivityResult(ActivityResultContracts.RequestMultiplePermissions()) {
            refresh()
        }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        window.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)

        // lembra as últimas escolhas (câmera e orientação)
        CameraService.targetRotation = prefs.getInt("rotation", Surface.ROTATION_90)
        CameraService.useBackCamera = prefs.getBoolean("back", true)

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
        val orientBtn = Button(this).apply {
            text = "Horizontal/Vertical"
            // ROTATION_0..3 = 0..3: xor 1 alterna entre vertical (0) e horizontal (1), e entre 2 e 3
            setOnClickListener { applyRotation(CameraService.targetRotation xor 1) }
        }
        val flipBtn = Button(this).apply {
            text = "Inverter 180°"
            setOnClickListener { applyRotation((CameraService.targetRotation + 2) % 4) }
        }
        val batteryBtn = Button(this).apply {
            text = "Bateria: não otimizar"
            setOnClickListener {
                startActivity(Intent(Settings.ACTION_IGNORE_BATTERY_OPTIMIZATION_SETTINGS))
            }
        }

        val row = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            addView(switchBtn)
            addView(orientBtn)
            addView(flipBtn)
        }
        val panel = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setBackgroundColor(0x99000000.toInt())
            setPadding(24, 16, 24, 16)
            addView(info)
            addView(startStop)
            addView(row)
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
        prefs.edit().putBoolean("back", CameraService.useBackCamera).apply()
        if (CameraService.running) {
            startService(Intent(this, CameraService::class.java).setAction(CameraService.ACTION_SWITCH))
        } else if (hasCamera()) {
            bindPreview()
        }
    }

    private fun applyRotation(newRotation: Int) {
        CameraService.targetRotation = newRotation
        prefs.edit().putInt("rotation", newRotation).apply()
        if (CameraService.running) {
            startService(Intent(this, CameraService::class.java).setAction(CameraService.ACTION_ROTATE))
        }
        updateInfo()
    }

    private fun orientationLabel(): String = when (CameraService.targetRotation) {
        Surface.ROTATION_90 -> "Horizontal"
        Surface.ROTATION_270 -> "Horizontal (invertida)"
        Surface.ROTATION_0 -> "Vertical"
        else -> "Vertical (invertida)"
    }

    private fun updateInfo() {
        info.text = if (CameraService.running) {
            "Transmitindo.\nIP no PC: ${localIp()}\nImagem: ${orientationLabel()}"
        } else {
            "IP no PC: ${localIp()}\nImagem: ${orientationLabel()}\nToque em Iniciar para transmitir."
        }
    }

    private fun refresh() {
        val running = CameraService.running
        startStop.text = if (running) "Parar transmissão" else "Iniciar transmissão"
        updateInfo()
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
