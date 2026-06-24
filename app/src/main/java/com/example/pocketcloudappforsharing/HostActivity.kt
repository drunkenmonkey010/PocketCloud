package com.example.pocketcloudappforsharing

import android.Manifest
import android.content.pm.PackageManager
import android.graphics.Bitmap
import android.os.Build
import android.os.Bundle
import android.widget.Toast
import androidx.activity.result.contract.ActivityResultContracts
import androidx.appcompat.app.AppCompatActivity
import androidx.core.content.ContextCompat
import androidx.recyclerview.widget.LinearLayoutManager
import android.view.Menu
import android.view.MenuItem
import androidx.core.content.FileProvider
import android.content.Intent
import android.net.Uri
import com.example.pocketcloudappforsharing.databinding.ActivityHostBinding
import com.example.pocketcloudappforsharing.network.HostServer
import com.example.pocketcloudappforsharing.ui.FileAdapter
import com.example.pocketcloudappforsharing.ui.SharedFileItem
import com.example.pocketcloudappforsharing.util.AESUtils
import com.example.pocketcloudappforsharing.util.NetworkUtils
import com.example.pocketcloudappforsharing.wifip2p.WifiDirectHelper
import com.google.zxing.BarcodeFormat
import com.journeyapps.barcodescanner.BarcodeEncoder
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.BufferedInputStream
import java.io.BufferedOutputStream
import java.io.File
import javax.crypto.SecretKey

class HostActivity : AppCompatActivity() {
    private lateinit var binding: ActivityHostBinding
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val port = 8988
    private lateinit var server: HostServer
    private lateinit var sessionKey: SecretKey
    private var pairingPin: String = ""
    private lateinit var adapter: FileAdapter
    private lateinit var wifi: WifiDirectHelper

    private val permissionLauncher = registerForActivityResult(
        ActivityResultContracts.RequestMultiplePermissions()
    ) { result ->
        val allGranted = result.values.all { it }
        if (allGranted) {
            initWifiAndServer()
        } else {
            Toast.makeText(this, "Permissions required for Wi‑Fi Direct", Toast.LENGTH_LONG).show()
        }
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        binding = ActivityHostBinding.inflate(layoutInflater)
        setContentView(binding.root)

        setSupportActionBar(binding.toolbar)

        adapter = FileAdapter(
            onDownload = null,
            onItemClick = { item -> openFile(item.name) },
            showDownloadButton = false
        )
        binding.recyclerFiles.layoutManager = LinearLayoutManager(this)
        binding.recyclerFiles.adapter = adapter

        ensurePermissionsThen { initWifiAndServer() }
    }

    override fun onCreateOptionsMenu(menu: Menu): Boolean {
        menuInflater.inflate(R.menu.menu_host, menu)
        return true
    }

    override fun onOptionsItemSelected(item: MenuItem): Boolean {
        return when (item.itemId) {
            R.id.action_show_wifi_code -> { showWifiCode(); true }
            else -> super.onOptionsItemSelected(item)
        }
    }

    override fun onDestroy() {
        super.onDestroy()
        if (this::server.isInitialized) server.stop()
        if (this::wifi.isInitialized) wifi.unregister()
        scope. cancel()
    }

    private fun ensurePermissionsThen(block: () -> Unit) {
        val permissions = if (Build.VERSION.SDK_INT >= 33) {
            arrayOf(Manifest.permission.NEARBY_WIFI_DEVICES)
        } else {
            arrayOf(Manifest.permission.ACCESS_FINE_LOCATION)
        }
        val missing = permissions.filter {
            ContextCompat.checkSelfPermission(this, it) != PackageManager.PERMISSION_GRANTED
        }
        if (missing.isEmpty()) {
            block()
        } else {
            permissionLauncher.launch(missing.toTypedArray())
        }
    }

    private fun initWifiAndServer() {
        getSharedDir().mkdirs()

        Toast.makeText(this, "Starting Wi-Fi Direct...", Toast.LENGTH_SHORT).show()
        wifi = WifiDirectHelper(this)
        wifi.register()
        wifi.createGroup { }

        pairingPin = (100000..999999).random().toString()
        sessionKey = AESUtils.deriveKeyFromPin(pairingPin)
        server = HostServer(
            port = port,
            onListRequest = { listSharedFilesWithSizes() },
            onGetRequest = { name, out -> sendFileEncrypted(name, out) },
            onUploadRequest = { name, input -> receiveFileEncrypted(name, input) }
        )
        server.start()
        Toast.makeText(this, "Host server started on port $port", Toast.LENGTH_SHORT).show()

        binding.fabShowQr.setOnClickListener {
            waitForGroupOwnerIpThenShowQr()
        }

        refreshListUi()
    }

    private fun listSharedFiles(): List<String> {
        val dir = getSharedDir()
        return dir.listFiles()?.filter { it.isFile }?.map { it.name } ?: emptyList()
    }

    private fun listSharedFilesWithSizes(): List<Pair<String, Long>> {
        val dir = getSharedDir()
        return dir.listFiles()?.filter { it.isFile }?.map { it.name to it.length() } ?: emptyList()
    }

    private fun sendFileEncrypted(name: String, out: BufferedOutputStream): Boolean {
        val src = File(getSharedDir(), name)
        if (!src.exists()) return false
        src.inputStream().use { fis ->
            AESUtils.encryptStream(fis, out, sessionKey)
            out.flush()
        }
        return true
    }

    private fun receiveFileEncrypted(name: String, input: BufferedInputStream): Boolean {
        try {
            runOnUiThread { Toast.makeText(this, "Receiving $name...", Toast.LENGTH_SHORT).show() }
        val dst = File(getSharedDir(), name)
        dst.outputStream().use { fos ->
            AESUtils.decryptStream(input, fos, sessionKey)
            fos.flush()
        }
        // Refresh the visible list after receiving a file
        refreshListUi()
            runOnUiThread { Toast.makeText(this, "Received $name", Toast.LENGTH_SHORT).show() }
            return true
        } catch (e: Throwable) {
            runOnUiThread { Toast.makeText(this, "Receive failed: ${e.message}", Toast.LENGTH_LONG).show() }
            return false
        }
    }

    private fun getSharedDir(): File = File(getExternalFilesDir(null), "shared_folder")

    private fun generateQr(text: String): Bitmap {
        val encoder = BarcodeEncoder()
        val bitmap = encoder.encodeBitmap(text, BarcodeFormat.QR_CODE, 512, 512)
        return bitmap
    }

    private fun refreshListUi() {
        scope.launch {
            val items = listSharedFilesWithSizes().map { (name, size) -> SharedFileItem(name, size, null, 0, null) }
            withContext(Dispatchers.Main) { adapter.submitList(items) }
        }
    }

    private fun waitForGroupOwnerIpThenShowQr() {
        scope.launch {
            var ip: String? = null
            var attempts = 0
            while (attempts < 40 && ip == null) { // up to ~20 seconds
                attempts++
                val deferred = kotlinx.coroutines.CompletableDeferred<String?>()
                runOnUiThread {
                    wifi.requestConnectionInfo { info ->
                        deferred.complete(info.groupOwnerAddress?.hostAddress)
                    }
                }
                ip = deferred.await()
                if (ip == null) {
                    // Try interface scan fallback
                    ip = NetworkUtils.findP2pIpv4Address(this@HostActivity)
                }
                if (ip == null) kotlinx.coroutines.delay(500)
            }
            if (ip == null) {
                withContext(Dispatchers.Main) {
                    Toast.makeText(this@HostActivity, "Could not get group owner IP. Ensure Wi‑Fi Direct is ON and group is formed.", Toast.LENGTH_LONG).show()
                }
                return@launch
            }
            val payload = "$ip:$port:PIN:$pairingPin"
            val bmp = generateQr(payload)
            withContext(Dispatchers.Main) {
                Toast.makeText(this@HostActivity, "QR Code generated for $ip:$port", Toast.LENGTH_SHORT).show()
                QrDialog.show(this@HostActivity, bmp, payload)
            }
        }
    }

    private fun showWifiCode() {
        val ip = NetworkUtils.getWifiIpv4Address(this)
        if (ip == null) {
            Toast.makeText(this, "No Wi‑Fi IP found. Connect to Wi‑Fi.", Toast.LENGTH_LONG).show()
            return
        }
        val payload = "$ip:$port:PIN:$pairingPin"
        val bmp = generateQr(payload)
        Toast.makeText(this, "Wi‑Fi code for $ip:$port", Toast.LENGTH_SHORT).show()
        QrDialog.show(this, bmp, payload)
    }

    private fun openFile(name: String) {
        val file = File(getSharedDir(), name)
        if (!file.exists()) {
            Toast.makeText(this, "File not found", Toast.LENGTH_SHORT).show()
            return
        }
        val uri: Uri = FileProvider.getUriForFile(this, "$packageName.fileprovider", file)
        val intent = Intent(Intent.ACTION_VIEW).apply {
            setDataAndType(uri, contentResolver.getType(uri) ?: guessMime(name))
            addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
        }
        kotlin.runCatching { startActivity(intent) }.onFailure {
            Toast.makeText(this, "No app to open this file", Toast.LENGTH_SHORT).show()
        }
    }

    private fun guessMime(name: String): String {
        val lower = name.lowercase()
        return when {
            lower.endsWith(".jpg") || lower.endsWith(".jpeg") -> "image/jpeg"
            lower.endsWith(".png") -> "image/png"
            lower.endsWith(".mp4") -> "video/mp4"
            lower.endsWith(".pdf") -> "application/pdf"
            else -> "application/octet-stream"
        }
    }
}

