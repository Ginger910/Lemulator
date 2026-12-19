package com.ncorti.kotlin.template.app

import android.content.Intent
import android.net.Uri
import android.os.Bundle
import android.provider.OpenableColumns
import android.widget.ArrayAdapter
import android.widget.Button
import android.widget.LinearLayout
import android.widget.Spinner
import android.widget.TextView
import android.widget.Toast
import androidx.activity.result.contract.ActivityResultContracts
import androidx.appcompat.app.AppCompatActivity
import androidx.lifecycle.lifecycleScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.File
import java.io.FileOutputStream
import java.util.zip.ZipInputStream

class MainActivity : AppCompatActivity() {

    private lateinit var statusText: TextView
    private lateinit var versionSpinner: Spinner
    private lateinit var startButton: Button
    private lateinit var openScreenButton: Button

    private var readySystemImg: File? = null
    private var readyKernelImg: File? = null
    private var qemuProcess: Process? = null

    private val filePicker = registerForActivityResult(ActivityResultContracts.OpenDocument()) { uri: Uri? ->
        if (uri != null) {
            importSelectedFile(uri)
        }
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)

        val layout = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(48, 64, 48, 48)
        }

        val title = TextView(this).apply {
            text = "Lemulator ARM64 — Эмулятор Android"
            textSize = 21f
            setPadding(0, 0, 0, 32)
        }

        val versions = arrayOf(
            "Android 1.0 – 4.4 (ARMv7 Cortex-A15, 512 МБ ОЗУ)",
            "Android 5.0 – 6.0 (ARM64 Cortex-A57, 2048 МБ ОЗУ)",
            "Android 7.0+ [Задел] (ARM64 Max, 3072 МБ ОЗУ)"
        )
        versionSpinner = Spinner(this).apply {
            adapter = ArrayAdapter(this@MainActivity, android.R.layout.simple_spinner_dropdown_item, versions)
        }

        val importButton = Button(this).apply {
            text = "1. Выбрать прошивку (.img или .zip)"
            setOnClickListener {
                filePicker.launch(arrayOf("*/*"))
            }
        }

        statusText = TextView(this).apply {
            text = "Ожидание образа (.img / .zip)..."
            textSize = 15f
            setPadding(0, 24, 0, 24)
        }

        startButton = Button(this).apply {
            text = "2. Запустить ядро QEMU ARM64"
            isEnabled = false
            setOnClickListener {
                launchQemuArm()
            }
        }

        openScreenButton = Button(this).apply {
            text = "3. Открыть экран (VNC 127.0.0.1:5901)"
            isEnabled = false
            setOnClickListener {
                try {
                    startActivity(Intent(Intent.ACTION_VIEW, Uri.parse("vnc://127.0.0.1:5901")))
                } catch (e: Exception) {
                    Toast.makeText(this@MainActivity, "Установите любой VNC Viewer и подключитесь к 127.0.0.1:5901", Toast.LENGTH_LONG).show()
                }
            }
        }

        layout.addView(title)
        layout.addView(versionSpinner)
        layout.addView(importButton)
        layout.addView(statusText)
        layout.addView(startButton)
        layout.addView(openScreenButton)

        setContentView(layout)
    }

    private fun importSelectedFile(uri: Uri) {
        val fileName = getFileName(uri) ?: "image.img"
        if (!fileName.endsWith(".img", true) && !fileName.endsWith(".zip", true)) {
            Toast.makeText(this, "Нужен файл .img или .zip!", Toast.LENGTH_LONG).show()
            return
        }

        statusText.text = "Распаковка и анализ $fileName..."
        startButton.isEnabled = false

        lifecycleScope.launch(Dispatchers.IO) {
            val vmDir = File(filesDir, "vm_storage").apply {
                if (exists()) deleteRecursively()
                mkdirs()
            }

            readySystemImg = null
            readyKernelImg = null

            if (fileName.endsWith(".zip", true)) {
                unzipAndScan(uri, vmDir)
            } else {
                readySystemImg = copyFile(uri, File(vmDir, fileName))
            }

            withContext(Dispatchers.Main) {
                val sys = readySystemImg
                if (sys != null && sys.exists()) {
                    val kernelInfo = if (readyKernelImg != null) "\nЯдро/Boot: ${readyKernelImg!!.name}" else "\nЯдро: встроенное/не найдено"
                    statusText.text = "Готово: ${sys.name} (${sys.length() / (1024 * 1024)} МБ)$kernelInfo"
                    startButton.isEnabled = true
                } else {
                    statusText.text = "Ошибка: не найден .img файл внутри архива"
                }
            }
        }
    }

    private fun copyFile(uri: Uri, dest: File): File? {
        return try {
            contentResolver.openInputStream(uri)?.use { input ->
                FileOutputStream(dest).use { output -> input.copyTo(output) }
            }
            dest
        } catch (e: Exception) {
            null
        }
    }

    private fun unzipAndScan(uri: Uri, destDir: File) {
        try {
            contentResolver.openInputStream(uri)?.use { input ->
                ZipInputStream(input).use { zis ->
                    var entry = zis.nextEntry
                    while (entry != null) {
                        if (!entry.isDirectory) {
                            val name = File(entry.name).name
                            val outFile = File(destDir, name)
                            FileOutputStream(outFile).use { fos -> zis.copyTo(fos) }

                            if (name.equals("boot.img", true) || name.contains("zImage", true) || name.equals("Image", true)) {
                                readyKernelImg = outFile
                            } else if (name.endsWith(".img", true)) {
                                if (readySystemImg == null || outFile.length() > readySystemImg!!.length()) {
                                    readySystemImg = outFile
                                }
                            }
                        }
                        zis.closeEntry()
                        entry = zis.nextEntry
                    }
                }
            }
        } catch (_: Exception) {
        }
    }

    private fun getFileName(uri: Uri): String? {
        contentResolver.query(uri, null, null, null, null)?.use { cursor ->
            val nameIndex = cursor.getColumnIndex(OpenableColumns.DISPLAY_NAME)
            if (cursor.moveToFirst() && nameIndex >= 0) {
                return cursor.getString(nameIndex)
            }
        }
        return uri.lastPathSegment
    }

        private fun launchQemuArm() {
        val sysImg = readySystemImg ?: return
        val binDir = File(filesDir, "qemu_bin").apply { mkdirs() }
        val qemuBin = File(binDir, "libqemu-system-aarch64.so")

        if (!qemuBin.exists()) {
            statusText.text = "Извлечение ядра QEMU из APK..."
            try {
                java.util.zip.ZipFile(applicationInfo.sourceDir).use { zip ->
                    val entries = zip.entries()
                    while (entries.hasMoreElements()) {
                        val entry = entries.nextElement()
                        if (entry.name.startsWith("lib/arm64-v8a/") && entry.name.endsWith(".so")) {
                            val outFile = File(binDir, File(entry.name).name)
                            zip.getInputStream(entry).use { input ->
                                FileOutputStream(outFile).use { output -> input.copyTo(output) }
                            }
                            outFile.setExecutable(true, false)
                        }
                    }
                }
            } catch (e: Exception) {
                statusText.text = "Ошибка извлечения: ${e.message}"
                return
            }
        }

        qemuProcess?.destroy()

        val profile = versionSpinner.selectedItemPosition
        val cpu = when (profile) {
            0 -> "cortex-a15"
            1 -> "cortex-a57"
            else -> "max"
        }
        val ram = when (profile) {
            0 -> "512"
            1 -> "2048"
            else -> "3072"
        }

        val cmd = mutableListOf(
            qemuBin.absolutePath,
            "-M", "virt",
            "-cpu", cpu,
            "-m", ram,
            "-smp", "2",
            "-drive", "file=${sysImg.absolutePath},format=raw,if=virtio",
            "-device", "virtio-gpu-pci",
            "-vnc", "127.0.0.1:1"
        )

        readyKernelImg?.let { kernel ->
            cmd.addAll(listOf("-kernel", kernel.absolutePath))
        }

        try {
            val pb = ProcessBuilder(cmd)
            pb.environment()["LD_LIBRARY_PATH"] = binDir.absolutePath
            pb.redirectErrorStream(true)
            qemuProcess = pb.start()

            statusText.text = "Ядро QEMU ARM64 запущено ($cpu, $ram МБ ОЗУ)!\nНажмите кнопку 3 для просмотра экрана."
            openScreenButton.isEnabled = true
        } catch (e: Exception) {
            statusText.text = "Сбой запуска QEMU: ${e.message}"
        }
    }

    override fun onDestroy() {
        super.onDestroy()
        qemuProcess?.destroy()
    }
}
