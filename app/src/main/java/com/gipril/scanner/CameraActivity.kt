package com.gipril.scanner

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
    // نسخة 37: تنبيه الصورة المهزوزة
    private lateinit var warn: LinearLayout
    private lateinit var warnText: TextView
    private lateinit var warnRedo: Button
    private var blurId: Long? = null      // آخر صفحة طلعت مهزوزة
    private var redoId: Long? = null      // الصورة الجاية هتاخد مكان الصفحة دي

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        PageStore.init(this)
        val d = { v: Int -> Ui.dp(this, v) }
        val root = FrameLayout(this).apply { setBackgroundColor(Color.BLACK) }
        val preview = PreviewView(this).apply { scaleType = PreviewView.ScaleType.FIT_CENTER }
        root.addView(preview, FrameLayout.LayoutParams(-1, -1))
        flashOverlay = View(this).apply { setBackgroundColor(Color.WHITE); alpha = 0f }
        root.addView(flashOverlay, FrameLayout.LayoutParams(-1, -1))

        // أعلى: فلاش + ألوان + تم
        val top = LinearLayout(this).apply { layoutDirection = Lang.dir; orientation = LinearLayout.HORIZONTAL; setPadding(d(12), d(12), d(12), d(12)) }
        val flash = Ui.bigButton(this, tr("⚡ فلاش: لأ", "⚡ Flash: Off"), 0x88000000.toInt(), 15f)
        flash.setOnClickListener {
            flashOn = !flashOn
            camera?.cameraControl?.enableTorch(flashOn)
            flash.text = if (flashOn) tr("⚡ فلاش: أيوه", "⚡ Flash: On") else tr("⚡ فلاش: لأ", "⚡ Flash: Off")
        }
        top.addView(flash, Ui.lp(-2, d(48)))
        top.addView(View(this), Ui.lp(0, 1, 1f))
        val colorBtn = Ui.bigButton(this, "", 0x88000000.toInt(), 15f)
        fun colorText() { colorBtn.text = if (Prefs.color(this)) tr("ألوان", "Color") else tr("أبيض وأسود", "B&W") }
        colorText()
        colorBtn.setOnClickListener { Prefs.setColor(this, !Prefs.color(this)); colorText() }
        top.addView(colorBtn, Ui.lp(-2, d(48)))
        top.addView(View(this), Ui.lp(0, 1, 1f))
        done = Ui.bigButton(this, tr("تم", "Done"), Ui.GREEN, 17f)
        done.setOnClickListener { finish() }
        top.addView(done, Ui.lp(-2, d(48)))
        root.addView(top, FrameLayout.LayoutParams(-1, -2, Gravity.TOP))

        // أسفل: آخر صورة + زر التصوير
        val bottom = FrameLayout(this).apply { layoutDirection = Lang.dir; setPadding(d(20), d(16), d(20), d(28)) }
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

        val hint = TextView(this).apply {
            text = tr("خلي الورقة كلها جوه الكادر", "Keep the whole page inside the frame"); setTextColor(Color.WHITE); textSize = 14f
            setShadowLayer(4f, 0f, 0f, Color.BLACK); gravity = Gravity.CENTER
        }
        root.addView(hint, FrameLayout.LayoutParams(-1, -2, Gravity.BOTTOM).apply { bottomMargin = d(140) })

        // شريط «الصورة مهزوزة»: مابيوقفش التصوير، ولو كمّلت تصوير بيختفي لوحده
        warn = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL; layoutDirection = Lang.dir; visibility = View.GONE
            background = Ui.round(this@CameraActivity, 0xF2B45309.toInt(), 18)
            setPadding(d(16), d(12), d(16), d(10)); isClickable = true
        }
        warnText = TextView(this).apply { setTextColor(Color.WHITE); textSize = 16f; typeface = Typeface.DEFAULT_BOLD; gravity = Gravity.CENTER }
        warn.addView(warnText, Ui.lp(-1, -2, 0f, d(4)))
        val row = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL }
        warnRedo = Ui.bigButton(this, tr("صوّرها تاني", "Retake"), Ui.GREEN, 15f).apply {
            setOnClickListener {
                redoId = blurId
                warnText.text = tr("ثبّت إيدك وصوّر نفس الورقة", "Hold steady and take the same page again")
                visibility = View.GONE
            }
        }
        row.addView(warnRedo, Ui.lp(0, d(48), 1f, d(4)))
        row.addView(Ui.bigButton(this, tr("سيبها", "Keep it"), 0x55000000, 15f).apply { setOnClickListener { hideWarn() } }, Ui.lp(0, d(48), 1f, d(4)))
        warn.addView(row, Ui.lp(-1, -2))
        root.addView(warn, FrameLayout.LayoutParams(-1, -2, Gravity.TOP).apply { setMargins(d(14), d(84), d(14), 0) })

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
            camera = provider.bindToLifecycle(this, CameraSelector.DEFAULT_BACK_CAMERA, pv, capture)
        }, ContextCompat.getMainExecutor(this))
    }

    private fun take() {
        val cap = capture ?: return
        if (busy) return
        busy = true
        flashOverlay.animate().cancel(); flashOverlay.alpha = 0.7f
        flashOverlay.animate().alpha(0f).setDuration(250).start()
        val (id, file) = PageStore.newOrigFile()
        cap.takePicture(ImageCapture.OutputFileOptions.Builder(file).build(), ContextCompat.getMainExecutor(this),
            object : ImageCapture.OnImageSavedCallback {
                override fun onImageSaved(r: ImageCapture.OutputFileResults) {
                    busy = false
                    val old = redoId; val at = if (old != null) PageStore.pages.indexOf(old) else -1
                    hideWarn()
                    if (old != null && at >= 0) {          // إعادة تصوير: القديمة تتشال والجديدة تاخد مكانها
                        PageStore.delete(old); PageStore.added(id); PageStore.move(PageStore.pages.size - 1, at)
                    } else { count++; PageStore.added(id) }
                    updateDone()
                    checkBlur(id, file)
                    try { thumb.setImageBitmap(Processor.loadOriented(file, 200)) } catch (_: Exception) {}
                }
                override fun onError(e: ImageCaptureException) {
                    busy = false; file.delete()
                    Toast.makeText(this@CameraActivity, tr("حصلت مشكلة في التصوير، جرّب تاني", "Couldn't take the photo, try again"), Toast.LENGTH_SHORT).show()
                }
            })
    }

    private fun hideWarn() { warn.visibility = View.GONE; blurId = null; redoId = null }

    /** بيتفحص في الخلفية بعد ما الصورة تتحفظ، فمابيأخرش التصوير */
    private fun checkBlur(id: Long, file: java.io.File) {
        Thread {
            val s = try { val b = Processor.loadOriented(file, 1600); val v = Blur.score(b); b.recycle(); v } catch (_: Throwable) { null }
            if (s == null || s >= Blur.LIMIT) return@Thread
            runOnUiThread {
                val n = PageStore.pages.indexOf(id) + 1
                if (n == 0) return@runOnUiThread
                val msg = Ui.ar(tr("الصفحة $n مهزوزة والكلام مش واضح", "Page $n is blurry and hard to read"))
                if (isFinishing || isDestroyed) { Toast.makeText(applicationContext, msg, Toast.LENGTH_LONG).show(); return@runOnUiThread }
                if (redoId != null) return@runOnUiThread    // بيعيد صفحة تانية دلوقتي
                blurId = id; warnText.text = "⚠ $msg"; warnRedo.visibility = View.VISIBLE; warn.visibility = View.VISIBLE
                warn.performHapticFeedback(android.view.HapticFeedbackConstants.LONG_PRESS)
            }
        }.start()
    }

    private fun updateDone() {
        done.text = if (count == 0) tr("رجوع", "Back") else Ui.ar(tr("تم ($count)", "Done ($count)"))
        done.typeface = Typeface.DEFAULT_BOLD
    }
}
