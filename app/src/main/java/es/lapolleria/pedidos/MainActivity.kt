package es.lapolleria.pedidos

import android.Manifest
import android.app.AlarmManager
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.ActivityNotFoundException
import android.content.ClipData
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.print.PrintAttributes
import android.print.PrintJob
import android.print.PrintManager
import android.provider.Settings
import android.util.Base64
import android.webkit.JavascriptInterface
import android.webkit.ValueCallback
import android.webkit.WebChromeClient
import android.webkit.WebView
import android.webkit.WebViewClient
import android.widget.Toast
import androidx.activity.result.contract.ActivityResultContracts
import androidx.appcompat.app.AppCompatActivity
import androidx.core.app.ActivityCompat
import androidx.core.content.FileProvider
import java.io.File
import java.time.LocalDate
import java.time.ZoneId

class MainActivity : AppCompatActivity() {
    private lateinit var webView: WebView
    private var printView: WebView? = null
    private var printJob: PrintJob? = null
    private var fileCallback: ValueCallback<Array<Uri>>? = null

    private val filePicker = registerForActivityResult(ActivityResultContracts.GetContent()) { uri ->
        fileCallback?.onReceiveValue(uri?.let { arrayOf(it) })
        fileCallback = null
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        createNotificationChannel()
        requestNotificationPermission()

        webView = WebView(this)
        setContentView(webView)
        webView.settings.apply {
            javaScriptEnabled = true
            domStorageEnabled = true
            allowFileAccess = true
            allowContentAccess = true
            builtInZoomControls = false
            displayZoomControls = false
        }
        webView.webViewClient = WebViewClient()
        webView.webChromeClient = object : WebChromeClient() {
            override fun onShowFileChooser(
                webView: WebView?,
                filePathCallback: ValueCallback<Array<Uri>>?,
                fileChooserParams: FileChooserParams?
            ): Boolean {
                fileCallback?.onReceiveValue(null)
                fileCallback = filePathCallback
                filePicker.launch("application/json")
                return true
            }
        }
        webView.addJavascriptInterface(AppBridge(), "Android")
        webView.loadUrl("file:///android_asset/index.html")
    }

    override fun onBackPressed() {
        if (webView.canGoBack()) webView.goBack() else super.onBackPressed()
    }

    private fun createNotificationChannel() {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            val manager = getSystemService(NotificationManager::class.java)
            manager.createNotificationChannel(
                NotificationChannel(
                    "pedidos",
                    getString(R.string.notification_channel),
                    NotificationManager.IMPORTANCE_HIGH
                ).apply { description = "Avisos de pedidos que se recogen al día siguiente" }
            )
        }
    }

    private fun requestNotificationPermission() {
        if (Build.VERSION.SDK_INT >= 33 &&
            ActivityCompat.checkSelfPermission(this, Manifest.permission.POST_NOTIFICATIONS) != PackageManager.PERMISSION_GRANTED
        ) ActivityCompat.requestPermissions(this, arrayOf(Manifest.permission.POST_NOTIFICATIONS), 20)
    }

    inner class AppBridge {
        @JavascriptInterface
        fun openWhatsApp(phone: String, message: String) {
            runOnUiThread {
                val uri = Uri.parse("https://wa.me/$phone?text=${Uri.encode(message)}")
                val intent = Intent(Intent.ACTION_VIEW, uri)
                for (target in listOf("com.whatsapp.w4b", "com.whatsapp", null)) {
                    try {
                        startActivity(Intent(intent).setPackage(target))
                        return@runOnUiThread
                    } catch (_: ActivityNotFoundException) {
                        // Try the next app or the browser.
                    } catch (_: SecurityException) {
                        // Android may block an app in another profile.
                    }
                }
                Toast.makeText(
                    this@MainActivity,
                    "No se pudo abrir WhatsApp. Comprueba que esté instalado y vuelve a intentarlo.",
                    Toast.LENGTH_LONG
                ).show()
            }
        }

        private fun shareFile(fileName: String, contents: String, mimeType: String, chooserTitle: String) {
            val directory = File(cacheDir, "exports").apply { mkdirs() }
            val safeName = fileName.replace(Regex("[^A-Za-z0-9._-]"), "_")
            val file = File(directory, safeName).apply { writeText(contents, Charsets.UTF_8) }
            val uri = FileProvider.getUriForFile(
                this@MainActivity,
                "${packageName}.fileprovider",
                file
            )
            startActivity(Intent.createChooser(Intent(Intent.ACTION_SEND).apply {
                type = mimeType
                putExtra(Intent.EXTRA_STREAM, uri)
                addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
            }, chooserTitle))
        }

        @JavascriptInterface
        fun reminderArtwork(): String = runCatching {
            assets.open("recordatorio-pollero.jpg").use { input ->
                Base64.encodeToString(input.readBytes(), Base64.NO_WRAP)
            }
        }.getOrDefault("")

        @JavascriptInterface
        fun shareReminderImage(orderNumber: String, phone: String, image: String) {
            val result = runCatching {
                val directory = File(cacheDir, "exports").apply { mkdirs() }
                val number = orderNumber.replace(Regex("[^A-Za-z0-9-]"), "_").take(32)
                val file = File.createTempFile("pedido-$number-", ".jpg", directory)
                file.writeBytes(Base64.decode(image, Base64.DEFAULT))
                FileProvider.getUriForFile(this@MainActivity, "${packageName}.fileprovider", file)
            }
            runOnUiThread {
                val uri = result.getOrNull()
                if (uri != null) {
                    val intent = Intent(Intent.ACTION_SEND).apply {
                        type = "image/jpeg"
                        putExtra(Intent.EXTRA_STREAM, uri)
                        clipData = ClipData.newRawUri("Recordatorio de recogida", uri)
                        addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
                    }
                    for (target in listOf("com.whatsapp.w4b", "com.whatsapp", null)) {
                        try {
                            val share = Intent(intent).setPackage(target)
                            if (target != null && phone.matches(Regex("[1-9][0-9]{7,14}"))) {
                                // WhatsApp may ignore this recipient hint and show its contact picker.
                                share.putExtra("jid", "$phone@s.whatsapp.net")
                            }
                            startActivity(if (target == null) Intent.createChooser(share, "Compartir recordatorio") else share)
                            return@runOnUiThread
                        } catch (_: ActivityNotFoundException) {
                            // Try the next sharing option.
                        } catch (_: SecurityException) {
                            // Android may block an app in another profile.
                        }
                    }
                }
                Toast.makeText(this@MainActivity, "No se pudo compartir el recordatorio.", Toast.LENGTH_LONG).show()
            }
        }

        @JavascriptInterface
        fun shareBackup(json: String) {
            runOnUiThread {
                shareFile(
                    "copia-pedidos-navidad.json",
                    json,
                    "application/json",
                    "Guardar o compartir copia"
                )
            }
        }

        @JavascriptInterface
        fun shareCsv(fileName: String, csv: String) {
            runOnUiThread {
                shareFile(fileName, csv, "text/csv", "Guardar o compartir archivo de Excel")
            }
        }

        @JavascriptInterface
        fun printDailyOrders(title: String, contents: String) {
            runOnUiThread {
                try {
                    val manager = getSystemService(Context.PRINT_SERVICE) as PrintManager
                    val attributes = PrintAttributes.Builder()
                        .setMediaSize(PrintAttributes.MediaSize.ISO_A4)
                        .setMinMargins(PrintAttributes.Margins(500, 500, 500, 500))
                        .build()
                    manager.print(title, DailyOrdersPrintAdapter(this@MainActivity, title, contents), attributes)
                } catch (_: RuntimeException) {
                    Toast.makeText(this@MainActivity, "No se pudo abrir la impresión.", Toast.LENGTH_LONG).show()
                }
            }
        }

        @JavascriptInterface
        fun printReport(title: String, html: String) {
            runOnUiThread {
                val previous = printJob
                if (printView != null && (previous == null || (!previous.isCompleted && !previous.isCancelled && !previous.isFailed))) {
                    Toast.makeText(this@MainActivity, "Ya hay un documento en impresión.", Toast.LENGTH_SHORT).show()
                    return@runOnUiThread
                }
                printView?.destroy()
                printJob = null
                val report = WebView(this@MainActivity)
                printView = report
                report.webViewClient = object : WebViewClient() {
                    override fun onPageFinished(view: WebView, url: String) {
                        if (printView !== view || printJob != null || isFinishing || isDestroyed) return
                        try {
                            val manager = getSystemService(Context.PRINT_SERVICE) as PrintManager
                            val attributes = PrintAttributes.Builder()
                                .setMediaSize(PrintAttributes.MediaSize.ISO_A4)
                                .build()
                            printJob = manager.print(title, view.createPrintDocumentAdapter(title), attributes)
                        } catch (_: RuntimeException) {
                            printView = null
                            view.destroy()
                            Toast.makeText(this@MainActivity, "No se pudo abrir la impresión.", Toast.LENGTH_LONG).show()
                        }
                    }
                }
                report.loadDataWithBaseURL(null, html, "text/html", "UTF-8", null)
            }
        }

        @JavascriptInterface
        fun scheduleReminder(orderNumber: String, customer: String, pickupDate: String) {
            val date = runCatching { LocalDate.parse(pickupDate).minusDays(1) }.getOrNull() ?: return
            val trigger = date.atTime(9, 0).atZone(ZoneId.systemDefault()).toInstant().toEpochMilli()
            if (trigger <= System.currentTimeMillis()) return
            val intent = Intent(this@MainActivity, ReminderReceiver::class.java).apply {
                putExtra("number", orderNumber)
                putExtra("customer", customer)
                putExtra("date", pickupDate)
            }
            val pending = PendingIntent.getBroadcast(
                this@MainActivity,
                orderNumber.hashCode(),
                intent,
                PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
            )
            (getSystemService(Context.ALARM_SERVICE) as AlarmManager)
                .setAndAllowWhileIdle(AlarmManager.RTC_WAKEUP, trigger, pending)
        }

        @JavascriptInterface
        fun cancelReminder(orderNumber: String) {
            val pending = PendingIntent.getBroadcast(
                this@MainActivity,
                orderNumber.hashCode(),
                Intent(this@MainActivity, ReminderReceiver::class.java),
                PendingIntent.FLAG_NO_CREATE or PendingIntent.FLAG_IMMUTABLE
            ) ?: return
            (getSystemService(Context.ALARM_SERVICE) as AlarmManager).cancel(pending)
        }
    }
}
