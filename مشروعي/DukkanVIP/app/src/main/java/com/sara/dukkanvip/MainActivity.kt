package com.sara.dukkanvip

import android.Manifest
import android.content.ContentValues
import android.content.pm.PackageManager
import android.graphics.Color
import android.media.AudioManager
import android.media.ToneGenerator
import android.os.Bundle
import android.os.SystemClock
import android.view.Gravity
import android.view.View
import android.widget.*
import androidx.activity.result.contract.ActivityResultContracts
import androidx.appcompat.app.AlertDialog
import androidx.appcompat.app.AppCompatActivity
import androidx.camera.core.*
import androidx.camera.lifecycle.ProcessCameraProvider
import androidx.camera.view.PreviewView
import androidx.core.content.ContextCompat
import java.util.concurrent.ExecutorService
import java.util.concurrent.Executors

private data class Product(val barcode: String, val name: String, val price: Long)
private data class CartLine(val product: Product, var quantity: Int = 1)

class MainActivity : AppCompatActivity() {
    private lateinit var db: ProductDb
    private lateinit var previewView: PreviewView
    private lateinit var cameraExecutor: ExecutorService
    private var cameraProvider: ProcessCameraProvider? = null
    private var scanning = false
    private var lastBarcode = ""
    private var lastSeenAt = 0L
    private val cart = linkedMapOf<String, CartLine>()
    private lateinit var cartContainer: LinearLayout
    private lateinit var totalText: TextView
    private lateinit var scanButton: Button
    private val tone by lazy { ToneGenerator(AudioManager.STREAM_NOTIFICATION, 85) }

    private val cameraPermission = registerForActivityResult(ActivityResultContracts.RequestPermission()) { granted ->
        if (granted) startCamera() else showCameraPermissionHelp()
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        db = ProductDb(this)
        cameraExecutor = Executors.newSingleThreadExecutor()
        buildScreen()
        if (ContextCompat.checkSelfPermission(this, Manifest.permission.CAMERA) == PackageManager.PERMISSION_GRANTED) startCamera()
        else cameraPermission.launch(Manifest.permission.CAMERA)
    }

    private fun dp(v: Int) = (v * resources.displayMetrics.density).toInt()
    private fun text(value: String, size: Float, color: Int = Color.WHITE, bold: Boolean = false): TextView =
        TextView(this).apply { text = value; textSize = size; setTextColor(color); if (bold) setTypeface(typeface, android.graphics.Typeface.BOLD) }

    private fun buildScreen() {
        val root = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL; setBackgroundColor(Color.rgb(244,247,246)); layoutDirection = View.LAYOUT_DIRECTION_RTL }
        val header = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL; setPadding(dp(18), dp(18), dp(18), dp(16)); setBackgroundColor(Color.rgb(16,32,29)) }
        header.addView(text("دكّان VIP", 25f, Color.WHITE, true))
        header.addView(text("إدارة متجرك ببساطة وذكاء", 13f, Color.rgb(183,214,202)))
        root.addView(header)

        val titleRow = LinearLayout(this).apply { gravity = Gravity.CENTER_VERTICAL; setPadding(dp(16), dp(12), dp(16), dp(8)) }
        titleRow.addView(text("الكاشير", 20f, Color.rgb(24,42,37), true), LinearLayout.LayoutParams(0, -2, 1f))
        titleRow.addView(text("● يعمل محلياً", 12f, Color.rgb(22,145,102), true))
        root.addView(titleRow)

        previewView = PreviewView(this).apply {
            implementationMode = PreviewView.ImplementationMode.COMPATIBLE
            scaleType = PreviewView.ScaleType.FILL_CENTER
        }
        val cameraFrame = FrameLayout(this).apply {
            setBackgroundColor(Color.rgb(8,24,21)); addView(previewView, FrameLayout.LayoutParams(-1, dp(205)))
            val overlay = TextView(this@MainActivity).apply {
                text = "━━━  وجّه الباركود داخل إطار الكاميرا  ━━━"
                textSize = 12f; gravity = Gravity.CENTER; setTextColor(Color.WHITE)
                setBackgroundColor(0x55000000)
            }
            addView(overlay, FrameLayout.LayoutParams(-1, dp(42), Gravity.BOTTOM))
        }
        root.addView(cameraFrame, LinearLayout.LayoutParams(-1, dp(205)).apply { setMargins(dp(14), 0, dp(14), dp(8)) })

        scanButton = Button(this).apply {
            text = "إيقاف المسح التلقائي"
            setTextColor(Color.WHITE); setBackgroundTintList(android.content.res.ColorStateList.valueOf(Color.rgb(19,132,94)))
            setOnClickListener { if (scanning) stopScanning() else startScanning() }
        }
        root.addView(scanButton, LinearLayout.LayoutParams(-1, dp(52)).apply { setMargins(dp(14), 0, dp(14), dp(10)) })

        val tools = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL; setPadding(dp(14), 0, dp(14), dp(8)) }
        val manual = Button(this).apply { text = "إدخال باركود"; setOnClickListener { manualBarcodeDialog() } }
        val add = Button(this).apply { text = "إضافة صنف"; setOnClickListener { addProductDialog("") } }
        tools.addView(manual, LinearLayout.LayoutParams(0, dp(46), 1f).apply { setMargins(0,0,dp(5),0) })
        tools.addView(add, LinearLayout.LayoutParams(0, dp(46), 1f).apply { setMargins(dp(5),0,0,0) })
        root.addView(tools)

        root.addView(text("أصناف الفاتورة", 16f, Color.rgb(28,47,42), true).apply { setPadding(dp(16), dp(8), dp(16), dp(5)) })
        val scroll = ScrollView(this)
        cartContainer = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL; setPadding(dp(14), 0, dp(14), dp(8)) }
        scroll.addView(cartContainer)
        root.addView(scroll, LinearLayout.LayoutParams(-1, 0, 1f))

        val footer = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL; setPadding(dp(16), dp(10), dp(16), dp(12)); setBackgroundColor(Color.WHITE) }
        totalText = text("الإجمالي: 0 ريال", 21f, Color.rgb(16,132,91), true)
        footer.addView(totalText)
        val checkout = Button(this).apply {
            text = "إتمام البيع  •  تصفير الفاتورة"
            setTextColor(Color.WHITE); setBackgroundTintList(android.content.res.ColorStateList.valueOf(Color.rgb(16,32,29)))
            setOnClickListener { if (cart.isEmpty()) toast("الفاتورة فارغة") else AlertDialog.Builder(this@MainActivity).setTitle("تأكيد البيع").setMessage("إجمالي الفاتورة ${total()} ريال. سيتم حفظ حركة البيع في مرحلة إدارة المبيعات.").setPositiveButton("حسناً") { _, _ -> cart.clear(); refreshCart() }.setNegativeButton("رجوع", null).show() }
        }
        footer.addView(checkout)
        root.addView(footer)
        setContentView(root)
        refreshCart()
    }

    private fun startCamera() {
        val future = ProcessCameraProvider.getInstance(this)
        future.addListener({
            cameraProvider = future.get()
            bindCamera()
        }, ContextCompat.getMainExecutor(this))
    }

    private fun bindCamera() {
        val provider = cameraProvider ?: return
        val preview = Preview.Builder().build().also { it.setSurfaceProvider(previewView.surfaceProvider) }
        val analysis = ImageAnalysis.Builder()
            .setBackpressureStrategy(ImageAnalysis.STRATEGY_KEEP_ONLY_LATEST)
            .build()
        val scanner = com.google.mlkit.vision.barcode.BarcodeScanning.getClient(
            com.google.mlkit.vision.barcode.BarcodeScannerOptions.Builder()
                .setBarcodeFormats(
                    com.google.mlkit.vision.barcode.common.Barcode.FORMAT_EAN_13,
                    com.google.mlkit.vision.barcode.common.Barcode.FORMAT_EAN_8,
                    com.google.mlkit.vision.barcode.common.Barcode.FORMAT_UPC_A,
                    com.google.mlkit.vision.barcode.common.Barcode.FORMAT_UPC_E,
                    com.google.mlkit.vision.barcode.common.Barcode.FORMAT_CODE_128,
                    com.google.mlkit.vision.barcode.common.Barcode.FORMAT_ITF,
                    com.google.mlkit.vision.barcode.common.Barcode.FORMAT_CODABAR
                ).build()
        )
        analysis.setAnalyzer(cameraExecutor) { imageProxy ->
            val mediaImage = imageProxy.image
            if (mediaImage == null) { imageProxy.close(); return@setAnalyzer }
            val image = com.google.mlkit.vision.common.InputImage.fromMediaImage(mediaImage, imageProxy.imageInfo.rotationDegrees)
            scanner.process(image)
                .addOnSuccessListener { barcodes ->
                    if (scanning) {
                        val code = barcodes.firstNotNullOfOrNull { it.rawValue?.trim()?.takeIf(String::isNotEmpty) }
                        val now = SystemClock.elapsedRealtime()
                        if (code != null) {
                            lastSeenAt = now
                            if (code != lastBarcode) handleBarcode(code)
                        } else if (now - lastSeenAt > 900L) {
                            lastBarcode = ""
                        }
                    }
                }
                .addOnCompleteListener { imageProxy.close() }
        }
        try {
            provider.unbindAll()
            provider.bindToLifecycle(this, CameraSelector.DEFAULT_BACK_CAMERA, preview, analysis)
            startScanning()
        } catch (e: Exception) { toast("تعذر تشغيل الكاميرا: ${e.localizedMessage ?: "خطأ غير معروف"}") }
    }

    private fun startScanning() {
        scanning = true
        scanButton.text = "إيقاف المسح التلقائي"
    }
    private fun stopScanning() {
        scanning = false
        scanButton.text = "بدء المسح التلقائي"
    }

    @androidx.camera.core.ExperimentalGetImage
    private fun handleBarcode(code: String) {
        val now = SystemClock.elapsedRealtime()
        if (code == lastBarcode) return
        lastBarcode = code; lastSeenAt = now
        runOnUiThread {
            tone.startTone(ToneGenerator.TONE_PROP_BEEP, 100)
            val product = db.find(code)
            if (product == null) addProductDialog(code) else {
                val line = cart[code]
                if (line == null) cart[code] = CartLine(product) else line.quantity++
                refreshCart()
                toast("تمت إضافة ${product.name}")
            }
        }
    }

    private fun addProductDialog(barcode: String) {
        val box = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL; setPadding(dp(20), dp(8), dp(20), 0) }
        val name = EditText(this).apply { hint = "اسم المنتج" }
        val price = EditText(this).apply { hint = "سعر البيع بالريال"; inputType = 2 }
        val code = EditText(this).apply { hint = "الباركود"; setText(barcode); isSingleLine = true }
        box.addView(name); box.addView(price); box.addView(code)
        AlertDialog.Builder(this).setTitle("إضافة منتج جديد").setView(box)
            .setPositiveButton("حفظ وإضافة للفاتورة") { _, _ ->
                val n = name.text.toString().trim(); val p = price.text.toString().toLongOrNull() ?: 0L; val c = code.text.toString().trim()
                if (n.isBlank() || c.isBlank() || p <= 0L) { toast("أدخلي الاسم والباركود والسعر بشكل صحيح") }
                else { val item = Product(c,n,p); db.save(item); cart[c] = CartLine(item); refreshCart(); toast("تم حفظ المنتج وإضافته") }
            }.setNegativeButton("إلغاء", null).show()
    }

    private fun manualBarcodeDialog() {
        val input = EditText(this).apply { hint = "امسحي أو اكتبي رقم الباركود"; isSingleLine = true }
        AlertDialog.Builder(this).setTitle("إدخال باركود يدوي").setView(input)
            .setPositiveButton("بحث") { _, _ -> val c = input.text.toString().trim(); if (c.isNotEmpty()) handleManual(c) }
            .setNegativeButton("إلغاء", null).show()
    }
    private fun handleManual(code: String) {
        val p = db.find(code)
        if (p == null) addProductDialog(code) else { val line = cart[code]; if (line == null) cart[code] = CartLine(p) else line.quantity++; refreshCart() }
    }

    private fun refreshCart() {
        if (!::cartContainer.isInitialized) return
        cartContainer.removeAllViews()
        if (cart.isEmpty()) cartContainer.addView(text("امسحي باركود المنتج لإضافته إلى الفاتورة", 13f, Color.GRAY).apply { setPadding(0,dp(18),0,dp(18)) })
        cart.values.forEach { line ->
            val row = LinearLayout(this).apply { gravity = Gravity.CENTER_VERTICAL; setPadding(dp(10), dp(8), dp(10), dp(8)); setBackgroundColor(Color.WHITE) }
            val details = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
            details.addView(text(line.product.name, 15f, Color.rgb(30,45,40), true))
            details.addView(text("${line.quantity} × ${line.product.price} ريال", 12f, Color.GRAY))
            row.addView(details, LinearLayout.LayoutParams(0,-2,1f))
            row.addView(Button(this).apply { text = "−"; minWidth = dp(42); setOnClickListener { line.quantity--; if(line.quantity<=0) cart.remove(line.product.barcode); refreshCart() } })
            row.addView(Button(this).apply { text = "+"; minWidth = dp(42); setOnClickListener { line.quantity++; refreshCart() } })
            cartContainer.addView(row, LinearLayout.LayoutParams(-1,-2).apply { bottomMargin = dp(5) })
        }
        totalText.text = "الإجمالي: ${total()} ريال"
    }
    private fun total(): Long = cart.values.sumOf { it.product.price * it.quantity }
    private fun showCameraPermissionHelp() { AlertDialog.Builder(this).setTitle("إذن الكاميرا مطلوب").setMessage("اسمحي لتطبيق دكّان VIP باستخدام الكاميرا حتى يتمكن من قراءة الباركود. يمكنك تفعيل الإذن من إعدادات التطبيق.").setPositiveButton("حاول مرة أخرى") { _, _ -> cameraPermission.launch(Manifest.permission.CAMERA) }.setNegativeButton("إغلاق", null).show() }
    private fun toast(s: String) = Toast.makeText(this, s, Toast.LENGTH_SHORT).show()

    override fun onDestroy() {
        super.onDestroy()
        cameraProvider?.unbindAll()
        cameraExecutor.shutdown()
        tone.release()
    }
}

private class ProductDb(context: android.content.Context) : android.database.sqlite.SQLiteOpenHelper(context, "dukkan_local.db", null, 1) {
    override fun onCreate(db: android.database.sqlite.SQLiteDatabase) {
        db.execSQL("CREATE TABLE products (barcode TEXT PRIMARY KEY, name TEXT NOT NULL, price INTEGER NOT NULL)")
    }
    override fun onUpgrade(db: android.database.sqlite.SQLiteDatabase, oldVersion: Int, newVersion: Int) {}
    fun save(p: Product) {
        val values = ContentValues().apply { put("barcode", p.barcode); put("name", p.name); put("price", p.price) }
        writableDatabase.insertWithOnConflict("products", null, values, android.database.sqlite.SQLiteDatabase.CONFLICT_REPLACE)
    }
    fun find(code: String): Product? {
        readableDatabase.rawQuery("SELECT barcode,name,price FROM products WHERE barcode=?", arrayOf(code)).use { c ->
            return if (c.moveToFirst()) Product(c.getString(0), c.getString(1), c.getLong(2)) else null
        }
    }
}
