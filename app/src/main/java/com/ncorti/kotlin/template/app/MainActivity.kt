package com.ncorti.kotlin.template.app

import android.net.Uri
import android.os.Bundle
import android.provider.OpenableColumns
import android.widget.Button
import android.widget.LinearLayout
import android.widget.Spinner
import android.widget.ArrayAdapter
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
    private var readyImageFile: File? = null

    private val filePicker = registerForActivityResult(ActivityResultContracts.OpenDocument()) { uri: Uri? ->
        if (uri != null) {
            importSelectedFile(uri)
        }
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)

        // Строим интерфейс прямо в коде без лишних XML-файлов
        val layout = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(48, 64, 48, 48)
        }

        val title = TextView(this).apply {
            text = "Lemulator — Менеджер систем"
            textSize = 22f
            setPadding(0, 0, 0, 32)
        }

        val versions = arrayOf(
            "Android 1.0 – 4.4 (512 МБ ОЗУ, Std VGA)",
            "Android 5.0 – 6.0 (2048 МБ ОЗУ, Virtio)",
            "Android 7.0+ [Задел] (3072 МБ ОЗУ, Virtio-GPU)"
        )
        versionSpinner = Spinner(this).apply {
            adapter = ArrayAdapter(this@MainActivity, android.R.layout.simple_spinner_dropdown_item, versions)
        }

        val importButton = Button(this).apply {
            text = "1. Выбрать образ (.img или .zip)"
            setOnClickListener {
                filePicker.launch(arrayOf("*/*"))
            }
        }

        statusText = TextView(this).apply {
            text = "Образ не выбран"
            textSize = 15f
            setPadding(0, 24, 0, 24)
        }

        startButton = Button(this).apply {
            text = "2. Запустить систему"
            isEnabled = false
            setOnClickListener {
                launchQemuEngine()
            }
        }

        layout.addView(title)
        layout.addView(versionSpinner)
        layout.addView(importButton)
        layout.addView(statusText)
        layout.addView(startButton)

        setContentView(layout)
    }

    private fun importSelectedFile(uri: Uri) {
        val fileName = getFileName(uri) ?: "image.img"
        if (!fileName.endsWith(".img", true) && !fileName.endsWith(".zip", true)) {
            Toast.makeText(this, "Выберите файл .img или .zip!", Toast.LENGTH_LONG).show()
            return
        }

        statusText.text = "Импорт и распаковка $fileName..."
        startButton.isEnabled = false

        lifecycleScope.launch(Dispatchers.IO) {
            val vmDir = File(filesDir, "vm_storage").apply {
                if (exists()) deleteRecursively()
                mkdirs()
            }

            val resultFile: File? = if (fileName.endsWith(".zip", true)) {
                unzipAndFindImg(uri, vmDir)
            } else {
                copyFile(uri, File(vmDir, fileName))
            }

            withContext(Dispatchers.Main) {
                if (resultFile != null && resultFile.exists()) {
                    readyImageFile = resultFile
                    statusText.text = "Готово к запуску: ${resultFile.name} (${resultFile.length() / (1024 * 1024)} МБ)"
                    startButton.isEnabled = true
                } else {
                    statusText.text = "Ошибка: внутри .zip не найден .img файл"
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

    private fun unzipAndFindImg(uri: Uri, destDir: File): File? {
        var foundImg: File? = null
        return try {
            contentResolver.openInputStream(uri)?.use { input ->
                ZipInputStream(input).use { zis ->
                    var entry = zis.nextEntry
                    while (entry != null) {
                        if (!entry.isDirectory) {
                            val outFile = File(destDir, File(entry.name).name)
                            FileOutputStream(outFile).use { fos -> zis.copyTo(fos) }
                            if (outFile.name.endsWith(".img", true)) {
                                foundImg = outFile
                            }
                        }
                        zis.closeEntry()
                        entry = zis.nextEntry
                    }
                }
            }
            foundImg
        } catch (e: Exception) {
            null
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

    private fun launchQemuEngine() {
        val img = readyImageFile ?: return
        val nativeDir = applicationInfo.nativeLibraryDir
        val qemuBin = File(nativeDir, "libqemu-system-x86_64.so")

        if (!qemuBin.exists()) {
            statusText.text = "Ядро QEMU не найдено!\nДобавьте libqemu-system-x86_64.so в jniLibs/arm64-v8a"
            return
        }

        val isAndroid6Plus = versionSpinner.selectedItemPosition >= 1
        val ram = if (isAndroid6Plus) "2048" else "512"
        val vga = if (isAndroid6Plus) "virtio" else "std"

        val cmd = listOf(
            qemuBin.absolutePath,
            "-m", ram,
            "-drive", "file=${img.absolutePath},format=raw",
            "-vga", vga,
            "-vnc", "127.0.0.1:1"
        )

        try {
            val pb = ProcessBuilder(cmd)
            pb.environment()["LD_LIBRARY_PATH"] = nativeDir
            pb.start()
            statusText.text = "QEMU запущен! VNC сервер: 127.0.0.1:5901"
        } catch (e: Exception) {
            statusText.text = "Ошибка запуска ядра: ${e.message}"
        }
    }
}
