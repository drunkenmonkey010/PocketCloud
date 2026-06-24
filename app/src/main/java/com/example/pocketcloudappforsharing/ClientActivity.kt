package com.example.pocketcloudappforsharing

import android.Manifest
import android.content.Intent
import android.content.pm.PackageManager
import android.net.Uri
import android.net.wifi.p2p.WifiP2pDevice
import android.os.Build
import android.os.Bundle
import android.widget.Toast
import androidx.activity.result.contract.ActivityResultContracts
import androidx.appcompat.app.AppCompatActivity
import androidx.core.content.ContextCompat
import androidx.recyclerview.widget.LinearLayoutManager
import android.view.Menu
import android.view.MenuItem
import com.google.android.material.dialog.MaterialAlertDialogBuilder
import android.widget.EditText
import com.example.pocketcloudappforsharing.databinding.ActivityClientBinding
import com.example.pocketcloudappforsharing.network.ClientConnection
import com.example.pocketcloudappforsharing.ui.FileAdapter
import com.example.pocketcloudappforsharing.ui.SharedFileItem
import com.example.pocketcloudappforsharing.util.AESUtils
import com.example.pocketcloudappforsharing.wifip2p.WifiDirectHelper
import com.google.zxing.integration.android.IntentIntegrator
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.CoroutineExceptionHandler
import kotlinx.coroutines.cancel
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.File
import java.io.FileOutputStream
import javax.crypto.SecretKey

class ClientActivity : AppCompatActivity() {
    private lateinit var binding: ActivityClientBinding
    private val errorHandler = CoroutineExceptionHandler { _, e ->
        runOnUiThread {
            Toast.makeText(this, "Error: ${e::class.java.simpleName} ${e.message}", Toast.LENGTH_LONG).show()
        }
    }
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO + errorHandler)
    private var connection: ClientConnection? = null
    private var sessionKey: SecretKey? = null
    private var serverHost: String? = null
    private var serverPort: Int? = null
    private var p2pConnectStarted: Boolean = false
    private var lastCode: String? = null
    private lateinit var adapter: FileAdapter
    private lateinit var wifi: WifiDirectHelper

    private val permissionLauncher = registerForActivityResult(
        ActivityResultContracts.RequestMultiplePermissions()
    ) { result ->
        val allGranted = result.values.all { it }
        if (allGranted) {
            initWifiAndUi()
        } else {
            Toast.makeText(this, "Permissions required for Wi‑Fi and Camera", Toast.LENGTH_LONG).show()
        }
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        binding = ActivityClientBinding.inflate(layoutInflater)
        setContentView(binding.root)

        setSupportActionBar(binding.toolbar)

        lastCode = getSharedPreferences("pc", MODE_PRIVATE).getString("last_code", null)

        ensurePermissionsThen { initWifiAndUi() }
    }

    override fun onCreateOptionsMenu(menu: Menu): Boolean {
        menuInflater.inflate(R.menu.menu_client, menu)
        return true
    }

    override fun onOptionsItemSelected(item: MenuItem): Boolean {
        return when (item.itemId) {
            R.id.action_enter_code -> {
                showEnterCodeDialog(); true
            }
            R.id.action_forget_code -> {
                getSharedPreferences("pc", MODE_PRIVATE).edit().remove("last_code").apply()
                lastCode = null
                Toast.makeText(this, "Saved code cleared", Toast.LENGTH_SHORT).show()
                true
            }
            else -> super.onOptionsItemSelected(item)
        }
    }

    override fun onDestroy() {
        super.onDestroy()
        if (this::wifi.isInitialized) wifi.unregister()
        scope.cancel()
    }

    private fun ensurePermissionsThen(block: () -> Unit) {
        val wifiPerms = if (Build.VERSION.SDK_INT >= 33) {
            arrayOf(Manifest.permission.NEARBY_WIFI_DEVICES)
        } else {
            arrayOf(Manifest.permission.ACCESS_FINE_LOCATION)
        }
        val camera = arrayOf(Manifest.permission.CAMERA)
        val needed = (wifiPerms + camera).filter {
            ContextCompat.checkSelfPermission(this, it) != PackageManager.PERMISSION_GRANTED
        }
        if (needed.isEmpty()) block() else permissionLauncher.launch(needed.toTypedArray())
    }

    private fun initWifiAndUi() {
        adapter = FileAdapter(onDownload = { item -> downloadFile(item.name) })
        binding.recyclerFiles.layoutManager = LinearLayoutManager(this)
        binding.recyclerFiles.adapter = adapter

        wifi = WifiDirectHelper(this)
        wifi.register()
        wifi.discoverPeers { _: List<WifiP2pDevice> -> }

        // Do not auto-restore; let user choose
        startQrScan()

        binding.fabUpload.setOnClickListener { pickFile() }
    }

    private fun startQrScan() {
        val integrator = IntentIntegrator(this)
        integrator.setDesiredBarcodeFormats(IntentIntegrator.QR_CODE)
        integrator.setPrompt("Scan PocketCloud QR")
        integrator.setBeepEnabled(true)
        integrator.captureActivity = com.journeyapps.barcodescanner.CaptureActivity::class.java
        integrator.initiateScan()
    }

    private fun showEnterCodeDialog() {
        val input = EditText(this).apply { hint = "ip:port:base64key" }
        MaterialAlertDialogBuilder(this)
            .setTitle("Enter connection code")
            .setView(input)
            .setPositiveButton("Connect") { _, _ ->
                val code = input.text?.toString()?.trim().orEmpty()
                if (code.isEmpty()) {
                    Toast.makeText(this, "Code required", Toast.LENGTH_SHORT).show(); return@setPositiveButton
                }
                handleQr(code)
            }
            .setNegativeButton("Cancel", null)
            .show()
    }

    override fun onActivityResult(requestCode: Int, resultCode: Int, data: Intent?) {
        val result = IntentIntegrator.parseActivityResult(requestCode, resultCode, data)
        if (result != null) {
            if (result.contents == null) {
                Toast.makeText(this, "Scan cancelled", Toast.LENGTH_SHORT).show()
            } else {
                handleQr(result.contents)
            }
            return
        }

        if (requestCode == 2001 && resultCode == RESULT_OK) {
            val uri = data?.data ?: return
            uploadFromUri(uri)
            return
        }

        super.onActivityResult(requestCode, resultCode, data)
    }

    private fun handleQr(contents: String) {
        // Formats:
        // - ip:port:base64key
        // - ip:port:PIN:123456
        val parts = contents.split(":")
        if (parts.size < 3) {
            Toast.makeText(this, "Invalid code", Toast.LENGTH_SHORT).show()
            return
        }
        val host = parts[0]
        val port = parts[1].toIntOrNull() ?: run {
            Toast.makeText(this, "Invalid port", Toast.LENGTH_SHORT).show(); return
        }
        val key: SecretKey = if (parts.size >= 4 && parts[2].equals("PIN", ignoreCase = true)) {
            val pin = parts[3]
            if (pin.length != 6 || pin.any { !it.isDigit() }) {
                Toast.makeText(this, "Invalid PIN", Toast.LENGTH_SHORT).show(); return
            }
            AESUtils.deriveKeyFromPin(pin)
        } else {
            AESUtils.base64ToKey(parts[2])
        }
        sessionKey = key
        serverHost = host
        serverPort = port
        lastCode = contents
        getSharedPreferences("pc", MODE_PRIVATE).edit().putString("last_code", contents).apply()

        Toast.makeText(this, "Connecting via Wi‑Fi Direct...", Toast.LENGTH_SHORT).show()
        ensureP2pConnectedThenConnectSocket()
    }

    private fun refreshList() {
        val cc = connection ?: return
        scope.launch {
            val list = cc.list()
            val items = list.map { line ->
                val parts = line.split("|")
                val name = parts.getOrNull(0) ?: line
                val size = parts.getOrNull(1)?.toLongOrNull() ?: 0
                SharedFileItem(name, size, null, 0, null)
            }
            withContext(Dispatchers.Main) {
                adapter.submitList(items)
            }
        }
    }

    private fun ensureP2pConnectedThenConnectSocket() {
        if (p2pConnectStarted) return
        p2pConnectStarted = true

        // Try to connect to any available peer (the host is the group owner)
        // If host looks like regular Wi‑Fi IP, skip P2P and connect directly
        val looksWifiLan = (serverHost ?: "").startsWith("192.") || (serverHost ?: "").startsWith("10.") || (serverHost ?: "").startsWith("172.")
        if (looksWifiLan) {
            runOnUiThread { Toast.makeText(this, "Connecting over Wi‑Fi LAN...", Toast.LENGTH_SHORT).show() }
            openSocketToServer(); return
        }

        wifi.discoverPeers { peers ->
            if (peers.isEmpty()) {
                runOnUiThread {
                    Toast.makeText(this, "No peers found. Make sure host is visible.", Toast.LENGTH_LONG).show()
                }
                p2pConnectStarted = false
                return@discoverPeers
            }
            val target = peers.first()
            runOnUiThread { Toast.makeText(this, "Connecting to ${target.deviceName}...", Toast.LENGTH_SHORT).show() }
            wifi.connectTo(target) { ok ->
                if (!ok) {
                    runOnUiThread { Toast.makeText(this, "P2P connect failed", Toast.LENGTH_LONG).show() }
                    p2pConnectStarted = false
                } else {
                    // Wait for group to form, then open socket
                    wifi.requestConnectionInfo { info ->
                        if (info.groupFormed) {
                            runOnUiThread { Toast.makeText(this, "P2P connected. Opening socket...", Toast.LENGTH_SHORT).show() }
                            openSocketToServer()
                        } else {
                            runOnUiThread { Toast.makeText(this, "P2P not formed yet. Retrying...", Toast.LENGTH_SHORT).show() }
                            p2pConnectStarted = false
                            ensureP2pConnectedThenConnectSocket()
                        }
                    }
                }
            }
        }
    }

    private fun openSocketToServer() {
        val fallbackHost = serverHost
        val port = serverPort ?: return
        wifi.requestConnectionInfo { info ->
            val dynHost = info.groupOwnerAddress?.hostAddress
            val candidates = mutableListOf<String>()
            if (!dynHost.isNullOrBlank()) candidates += dynHost
            if (!fallbackHost.isNullOrBlank() && fallbackHost !in candidates) candidates += fallbackHost!!
            if (candidates.isEmpty()) {
                runOnUiThread {
                    Toast.makeText(this, "No host IP available. Ensure P2P connected.", Toast.LENGTH_LONG).show()
                }
                p2pConnectStarted = false
                return@requestConnectionInfo
            }
            scope.launch {
                var lastError: Exception? = null
                var connected = false
                for (host in candidates) {
                    for (attempt in 1..3) {
                        val timeout = 4000 * attempt
                        try {
                            val cc = ClientConnection(host, port)
                            cc.connect(timeoutMs = timeout)
                            connection = cc
                            withContext(Dispatchers.Main) {
                                Toast.makeText(this@ClientActivity, "Connected to host!", Toast.LENGTH_SHORT).show()
                            }
                            launch { cc.readRefreshSignal { refreshList() } }
                            refreshList()
                            connected = true
                            break
                        } catch (e: Exception) {
                            lastError = e
                        }
                    }
                    if (connected) break
                }
                if (!connected) {
                    withContext(Dispatchers.Main) {
                        Toast.makeText(this@ClientActivity, "Connection failed: ${lastError?.javaClass?.simpleName} ${lastError?.message}", Toast.LENGTH_LONG).show()
                        // Keep current code; user can retry from menu without forced rescan
                    }
                    p2pConnectStarted = false
                }
            }
        }
    }

    private fun downloadFile(name: String) {
        val cc = connection ?: return
        val key = sessionKey ?: return
        scope.launch {
            val dst = File(getExternalFilesDir(null), "downloads/$name")
            dst.parentFile?.mkdirs()
            FileOutputStream(dst).use { fos ->
                val out = object : java.io.BufferedOutputStream(fos) {}
                cc.get(name, out)
            }
            withContext(Dispatchers.Main) {
                Toast.makeText(this@ClientActivity, "Downloaded $name", Toast.LENGTH_SHORT).show()
            }
        }
    }

    private fun pickFile() {
        if (serverHost == null || serverPort == null || sessionKey == null) {
            Toast.makeText(this, "Not connected. Scan QR first.", Toast.LENGTH_LONG).show()
            return
        }
        val intent = Intent(Intent.ACTION_GET_CONTENT)
        intent.type = "*/*"
        intent.addCategory(Intent.CATEGORY_OPENABLE)
        startActivityForResult(Intent.createChooser(intent, "Select file"), 2001)
    }

    private fun uploadFromUri(uri: Uri) {
        val host = serverHost
        val port = serverPort
        val key = sessionKey
        if (host == null || port == null || key == null || connection == null) {
            Toast.makeText(this, "Not connected. Scan QR first.", Toast.LENGTH_LONG).show()
            return
        }

        val name = resolveDisplayName(uri) ?: uri.lastPathSegment?.substringAfterLast('/') ?: "upload.bin"

        scope.launch {
            runCatching {
                withContext(Dispatchers.Main) {
                    Toast.makeText(this@ClientActivity, "Uploading $name...", Toast.LENGTH_SHORT).show()
                }
                val input = contentResolver.openInputStream(uri) ?: error("Unable to open selected file")
                input.use { ins ->
                    withContext(Dispatchers.Main) {
                        Toast.makeText(this@ClientActivity, "Sending to host...", Toast.LENGTH_SHORT).show()
                    }
                    // Reuse existing connection if possible; otherwise reconnect
                    val cc = ClientConnection(host, port)
                    cc.connect()
                    cc.uploadEncrypted(name, ins, key)
                }
            }.onSuccess {
                withContext(Dispatchers.Main) {
                    Toast.makeText(this@ClientActivity, "Uploaded $name successfully!", Toast.LENGTH_SHORT).show()
                }
            }.onFailure { e ->
                withContext(Dispatchers.Main) {
                    // If connection got closed, remove saved code to force re-scan next time
                    if (e.message?.contains("Not connected", ignoreCase = true) == true) {
                        getSharedPreferences("pc", MODE_PRIVATE).edit().remove("last_code").apply()
                        lastCode = null
                    }
                    Toast.makeText(this@ClientActivity, "Upload failed: ${e::class.java.simpleName} ${e.message}", Toast.LENGTH_LONG).show()
                }
            }
        }
    }

    private fun resolveDisplayName(uri: Uri): String? {
        return try {
            val cursor = contentResolver.query(uri, arrayOf(android.provider.OpenableColumns.DISPLAY_NAME), null, null, null)
            cursor?.use {
                if (it.moveToFirst()) {
                    val idx = it.getColumnIndex(android.provider.OpenableColumns.DISPLAY_NAME)
                    if (idx >= 0) it.getString(idx) else null
                } else null
            }
        } catch (_: Throwable) { null }
    }
}