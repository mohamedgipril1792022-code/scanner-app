package com.gipril.scanner

import android.graphics.Bitmap
import android.graphics.Color
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.os.Bundle
import android.view.Gravity
import android.view.View
import android.widget.*
import androidx.appcompat.app.AppCompatActivity
import androidx.camera.core.*
import androidx.camera.core.resolutionselector.AspectRatioStrategy
import androidx.camera.core.resolutionselector.ResolutionSelector
import androidx.camera.core.resolutionselector.ResolutionStrategy
import androidx.camera.lifecycle.ProcessCameraProvider
import androidx.camera.view.PreviewView
import androidx.core.content.ContextCompat
import android.graphics.Matrix
import android.os.SystemClock
import android.util.Log
import java.util.concurrent.Executors

/** تصوير متتالي: كل صورة بتدخل طابور التحسين في الخلفية فورًا وأنت تكمّل تصوير */
class CameraActivity : AppCompatActivity() {
    private var capture: ImageCapture? = null
    private var camera: Camera? = null
    private var count = 0
    private var flashOn = false
    private var busy = false
    private lateinit var done: Button
    private lateinit var thumb: ImageView
    private lateinit var flashOverlay: View
    private lateinit var hint: TextView
    private lateinit var frameView: QuadView
    // نسخة 29: التصوير التلقائي
    private var auto = true
    private var liveOk = true
    private val shot = AutoShot()
    private val live = Executors.newSingleThreadExecutor()

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        PageStore.init(this)
        val d = { v: Int -> Ui.dp(this, v) }
        val root = FrameLayout(this).apply { setBackgroundColor(Color.BLACK) }
        val preview = PreviewView(this).apply { scaleType = PreviewView.ScaleType.FIT_CENTER }
        root.addView(preview, FrameLayout.LayoutParams(-1, -1))
        frameView = QuadView(this)
        root.addView(frameView, FrameLayout.LayoutParams(-1, -1))
        flashOverlay = View(this).apply { setBackgroundColor(Color.WHITE); alpha = 0f }
        root.addView(flashOverlay, FrameLayout.LayoutParams(-1, -1))

        // أعلى: فلاش + تم
        val top = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL; setPadding(d(12), d(12), d(12), d(12)) }
        val flash = Ui.bigButton(this, "⚡ فلاش: لأ", 0x88000000.toInt(), 15f)
        flash.setOnClickListener {
            flashOn = !flashOn
            camera?.cameraControl?.enableTorch(flashOn)
            flash.text = if (flashOn) "⚡ فلاش: أيوه" else "⚡ فلاش: لأ"
        }
        top.addView(flash, Ui.lp(-2, d(48)))
        top.addView(View(this), Ui.lp(0, 1, 1f))
        done = Ui.bigButton(this, "تم", Ui.GREEN, 17f)
        done.setOnClickListener { finish() }
        top.addView(done, Ui.lp(-2, d(48)))
        // نسخة 29: تصوير تلقائي + ألوان
        val opts = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL; setPadding(d(12), 0, d(12), d(8)) }
        auto = Prefs.auto(this)
        val autoBtn = Ui.bigButton(this, "", 0x88000000.toInt(), 15f)
        fun autoText() { autoBtn.text = if (auto) "تصوير تلقائي: أيوه" else "تصوير تلقائي: لأ" }
        autoText()
        autoBtn.setOnClickListener {
            if (!liveOk) { Toast.makeText(this, "التصوير التلقائي مش شغال على الموبايل ده", Toast.LENGTH_SHORT).show(); return@setOnClickListener }
            auto = !auto; Prefs.setAuto(this, auto); autoText()
        }
        opts.addView(autoBtn, Ui.lp(-2, d(48)))
        opts.addView(View(this), Ui.lp(0, 1, 1f))
        val colorBtn = Ui.bigButton(this, "", 0x88000000.toInt(), 15f)
        fun colorText() { colorBtn.text = if (Prefs.color(this)) "ألوان" else "أبيض وأسود" }
        colorText()
        colorBtn.setOnClickListener { Prefs.setColor(this, !Prefs.color(this)); colorText() }
        opts.addView(colorBtn, Ui.lp(-2, d(48)))
        val head = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL; addView(top, Ui.lp(-1, -2)); addView(opts, Ui.lp(-1, -2)) }
        root.addView(head, FrameLayout.LayoutParams(-1, -2, Gravity.TOP))

        // أسفل: آخر صورة + زر التصوير
        val bottom = FrameLayout(this).apply { setPadding(d(20), d(16), d(20), d(28)) }
        thumb = ImageView(this).apply {
            scaleType = ImageView.ScaleType.CENTER_CROP
            background = GradientDrawable().apply { setStroke(d(2), Color.WHITE); cornerRadius = d(6).toFloat() }
            setPadding(d(2), d(2), d(2), d(2))
            setOnClickListener { finish() }
        }
        bottom.addView(thumb, FrameLayout.LayoutParams(d(60), d(80), Gravity.CENTER_VERTICAL or Gravity.START))
        val shutter = View(this).apply {
            background = GradientDrawable().apply {
                shape = GradientDrawable.OVAL; setColor(Color.WHITE); setStroke(d(6), 0xFF9CA3AF.toInt())
            }
            setOnClickListener { take() }
        }
        bottom.addView(shutter, FrameLayout.LayoutParams(d(84), d(84), Gravity.CENTER))
        root.addView(bottom, FrameLayout.LayoutParams(-1, -2, Gravity.BOTTOM))

        hint = TextView(this).apply {
            text = "خلي الورقة كلها جوه الكادر"; setTextColor(Color.WHITE); textSize = 14f
            setShadowLayer(4f, 0f, 0f, Color.BLACK); gravity = Gravity.CENTER
        }
        root.addView(hint, FrameLayout.LayoutParams(-1, -2, Gravity.BOTTOM).apply { bottomMargin = d(140) })

        setContentView(root)
        updateDone()

        val future = ProcessCameraProvider.getInstance(this)
        future.addListener({
            val provider = future.get()
            val r43 = ResolutionSelector.Builder().setAspectRatioStrategy(AspectRatioStrategy.RATIO_4_3_FALLBACK_AUTO_STRATEGY)
            val pv = Preview.Builder().setResolutionSelector(r43.build()).build().also { it.setSurfaceProvider(preview.surfaceProvider) }
            capture = ImageCapture.Builder()
                .setCaptureMode(ImageCapture.CAPTURE_MODE_MAXIMIZE_QUALITY)
                .setTargetRotation(windowManager.defaultDisplay.rotation)
                // نسخة 25: صورة ١٢ ميجا بالكتير. الموبايلات اللي كاميرتها ٥٠ ميجا كانت بتطلع صورة ضخمة
                // بتاخد وقت طويل في الحفظ والفك، والتحسين أصلًا بيشتغل على ٣٠٠٠ بكسل بس
                .setResolutionSelector(ResolutionSelector.Builder()
                    .setAspectRatioStrategy(AspectRatioStrategy.RATIO_4_3_FALLBACK_AUTO_STRATEGY)
                    .setResolutionStrategy(ResolutionStrategy(android.util.Size(4000, 3000),
                        ResolutionStrategy.FALLBACK_RULE_CLOSEST_LOWER_THEN_HIGHER))
                    .build())
                .build()
            provider.unbindAll()
            val an = ImageAnalysis.Builder()
                .setBackpressureStrategy(ImageAnalysis.STRATEGY_KEEP_ONLY_LATEST)
                .setOutputImageFormat(ImageAnalysis.OUTPUT_IMAGE_FORMAT_RGBA_8888)
                .setTargetRotation(windowManager.defaultDisplay.rotation)
                .setResolutionSelector(ResolutionSelector.Builder()
                    .setAspectRatioStrategy(AspectRatioStrategy.RATIO_4_3_FALLBACK_AUTO_STRATEGY)
                    .setResolutionStrategy(ResolutionStrategy(android.util.Size(640, 480),
                        ResolutionStrategy.FALLBACK_RULE_CLOSEST_HIGHER_THEN_LOWER))
                    .build())
                .build()
            an.setAnalyzer(live) { im -> analyze(im) }
            camera = try {
                provider.bindToLifecycle(this, CameraSelector.DEFAULT_BACK_CAMERA, pv, capture, an)
            } catch (e: Exception) {
                // موبايل كاميرته ماتقدرش على التلاتة مع بعض: نرجع للتصوير بالزرار زي الأول
                Log.e("scanner", "live", e)
                liveOk = false; auto = false; autoText()
                provider.unbindAll()
                provider.bindToLifecycle(this, CameraSelector.DEFAULT_BACK_CAMERA, pv, capture)
            }
        }, ContextCompat.getMainExecutor(this))
    }

    /** كل صورة من الكاميرا المباشرة: مكان الورقة، ولو ثابتة وواضحة نصوّر */
    private fun analyze(im: ImageProxy) {
        try {
            if (!PageStore.modelsReady() || isFinishing) return
            val raw = im.toBitmap(); val deg = im.imageInfo.rotationDegrees
            val bmp = if (deg == 0) raw else Bitmap.createBitmap(raw, 0, 0, raw.width, raw.height, Matrix().apply { postRotate(deg.toFloat()) }, true)
            val (q, sharp, look) = Processor.live(bmp)
            val asp = bmp.width.toFloat() / bmp.height
            if (bmp !== raw) bmp.recycle(); raw.recycle()
            val st = shot.feed(q, sharp, look, SystemClock.elapsedRealtime())
            runOnUiThread {
                if (isFinishing || isDestroyed) return@runOnUiThread
                frameView.set(q, asp, st == AutoShot.State.HOLD || st == AutoShot.State.SHOOT || st == AutoShot.State.TAKEN)
                hint.text = if (!auto) "خلي الورقة كلها جوه الكادر" else when (st) {
                    AutoShot.State.NO_PAGE, AutoShot.State.OUTSIDE -> "خلي الورقة كلها جوه الكادر"
                    AutoShot.State.FAR -> "قرّب شوية"
                    AutoShot.State.TAKEN -> "اتصورت ✔ حط الورقة اللي بعدها"
                    else -> "ثبّت إيدك"
                }
                if (st == AutoShot.State.SHOOT && auto) take()
            }
        } catch (e: Throwable) {
            Log.e("scanner", "analyze", e)
        } finally { im.close() }
    }

    override fun onDestroy() { live.shutdown(); super.onDestroy() }

    private fun take() {
        val cap = capture ?: return
        if (busy) return
        busy = true
        shot.taken(SystemClock.elapsedRealtime())
        flashOverlay.animate().cancel(); flashOverlay.alpha = 0.7f
        flashOverlay.animate().alpha(0f).setDuration(250).start()
        val (id, file) = PageStore.newOrigFile()
        cap.takePicture(ImageCapture.OutputFileOptions.Builder(file).build(), ContextCompat.getMainExecutor(this),
            object : ImageCapture.OnImageSavedCallback {
                override fun onImageSaved(r: ImageCapture.OutputFileResults) {
                    busy = false; count++
                    PageStore.added(id)
                    updateDone()
                    try { thumb.setImageBitmap(Processor.loadOriented(file, 200)) } catch (_: Exception) {}
                }
                override fun onError(e: ImageCaptureException) {
                    busy = false; file.delete()
                    Toast.makeText(this@CameraActivity, "حصلت مشكلة في التصوير، جرّب تاني", Toast.LENGTH_SHORT).show()
                }
            })
    }

    private fun updateDone() {
        done.text = if (count == 0) "رجوع" else Ui.ar("تم ($count)")
        done.typeface = Typeface.DEFAULT_BOLD
    }
}
