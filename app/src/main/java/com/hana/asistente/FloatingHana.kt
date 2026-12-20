package com.hana.asistente

import android.annotation.SuppressLint
import android.content.Context
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.Path
import android.graphics.PixelFormat
import android.graphics.RectF
import android.os.Handler
import android.os.Looper
import android.provider.Settings
import android.view.Choreographer
import android.view.Gravity
import android.view.MotionEvent
import android.view.View
import android.view.WindowManager
import kotlin.math.abs
import kotlin.random.Random

/**
 * Hana en miniatura, flotando sobre las demás apps.
 * Tócala para hablarle, arrástrala para moverla y mantén presionado para abrir la app completa.
 */
class FloatingHana(
    private val ctx: Context,
    private val onTap: () -> Unit,
    private val onLongPress: () -> Unit
) {
    private val wm = ctx.getSystemService(WindowManager::class.java)
    private var view: BubbleView? = null
    private var params: WindowManager.LayoutParams? = null
    private var packId: String? = null

    val isShowing: Boolean get() = view != null

    /** Muestra, oculta o recarga la burbuja según los ajustes. */
    fun update() {
        val want = Store.bubble && Settings.canDrawOverlays(ctx)
        val currentPack = Characters.active(ctx)
        if (!want) { hide(); return }
        if (view != null && packId == currentPack.id && params?.width == sizePx()) return
        hide()
        show(currentPack)
    }

    private fun sizePx(): Int = (Store.bubbleSizeDp * ctx.resources.displayMetrics.density).toInt()

    @SuppressLint("ClickableViewAccessibility")
    private fun show(pack: CharacterPack) {
        val v = BubbleView(ctx, pack)
        val dm = ctx.resources.displayMetrics
        val w = sizePx()
        val h = (w / v.aspect).toInt()
        val lp = WindowManager.LayoutParams(
            w, h,
            WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY,
            WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or WindowManager.LayoutParams.FLAG_LAYOUT_NO_LIMITS,
            PixelFormat.TRANSLUCENT
        ).apply {
            gravity = Gravity.TOP or Gravity.START
            x = if (Store.bubbleX >= 0) Store.bubbleX.coerceAtMost(dm.widthPixels - w) else dm.widthPixels - w - (12 * dm.density).toInt()
            y = if (Store.bubbleY >= 0) Store.bubbleY.coerceAtMost(dm.heightPixels - h) else (dm.heightPixels * 0.55f).toInt()
        }

        val handler = Handler(Looper.getMainLooper())
        var downX = 0f; var downY = 0f; var startX = 0; var startY = 0
        var moved = false; var longFired = false
        val longPress = Runnable { longFired = true; v.performHapticFeedback(android.view.HapticFeedbackConstants.LONG_PRESS); onLongPress() }
        val slop = 10 * dm.density

        v.setOnTouchListener { _, e ->
            when (e.actionMasked) {
                MotionEvent.ACTION_DOWN -> {
                    downX = e.rawX; downY = e.rawY; startX = lp.x; startY = lp.y
                    moved = false; longFired = false
                    handler.postDelayed(longPress, 600)
                }
                MotionEvent.ACTION_MOVE -> {
                    val dx = e.rawX - downX; val dy = e.rawY - downY
                    if (!moved && (abs(dx) > slop || abs(dy) > slop)) { moved = true; handler.removeCallbacks(longPress) }
                    if (moved) {
                        lp.x = (startX + dx).toInt().coerceIn(-w / 3, dm.widthPixels - w * 2 / 3)
                        lp.y = (startY + dy).toInt().coerceIn(0, dm.heightPixels - h / 2)
                        try { wm.updateViewLayout(v, lp) } catch (x: Exception) { }
                    }
                }
                MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> {
                    handler.removeCallbacks(longPress)
                    if (moved) {
                        Store.bubbleX = lp.x; Store.bubbleY = lp.y
                    } else if (!longFired && e.actionMasked == MotionEvent.ACTION_UP) {
                        onTap()
                    }
                }
            }
            true
        }

        try {
            wm.addView(v, lp)
            view = v; params = lp; packId = pack.id
            v.start()
        } catch (e: Exception) {
            view = null
        }
    }

    fun hide() {
        view?.let {
            it.stop()
            try { wm.removeView(it) } catch (e: Exception) { }
        }
        view = null
        params = null
    }
}

/** Dibuja al personaje recortado (cara y torso) con la misma animación de cola y orejas. */
private class BubbleView(ctx: Context, pack: CharacterPack) : View(ctx) {
    private val images = HashMap<String, Bitmap>()
    private val layers = HashMap<String, Bitmap>()
    private var fillBmp: Bitmap? = null
    private var mesh: AvatarMesh? = null
    private var crop = RectF()
    private var bg = Color.rgb(250, 235, 230)
    val aspect: Float

    private val paint = Paint(Paint.FILTER_BITMAP_FLAG or Paint.ANTI_ALIAS_FLAG)
    private val ring = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.STROKE }
    private val clip = Path()
    private val box = RectF()

    private val startNs = System.nanoTime()
    private var running = false
    private var lastFrame = 0L
    private var nextBlink = 0f
    private var blinkUntil = 0f
    private var nextMouth = 0f
    private var mouthOpen = false

    init {
        for ((key, path) in pack.images) {
            Characters.loadBitmap(ctx, path, maxHeight = 500)?.let { images[key] = it }
        }
        for ((key, path) in pack.layers) Characters.loadBitmap(ctx, path, maxHeight = 500)?.let { layers[key] = it }
        fillBmp = pack.fill?.let { Characters.loadBitmap(ctx, it, maxHeight = 500) }
        val base = images[Expr.BASE] ?: images.values.firstOrNull()
        if (base != null) {
            bg = base.getPixel(4, 4)
            mesh = runCatching { AvatarMesh(pack.animation, base.width, base.height) }.getOrNull()
            val bw = base.width.toFloat(); val bh = base.height.toFloat()
            val c = pack.bubbleCrop
            crop = if (c != null && c.size == 4 && pack.sourceWidth > 0) {
                val s = bw / pack.sourceWidth
                RectF(c[0] * s, c[1] * s, (c[0] + c[2]) * s, (c[1] + c[3]) * s)
            } else {
                RectF(bw * 0.18f, 0f, bw * 0.82f, bh * 0.6f)
            }
        } else {
            crop = RectF(0f, 0f, 1f, 1f)
        }
        aspect = (crop.width() / crop.height()).coerceIn(0.5f, 1.5f)
    }

    private val frame = object : Choreographer.FrameCallback {
        override fun doFrame(frameTimeNanos: Long) {
            if (!running) return
            val hidden = HanaLive.appVisible
            val screenOn = context.getSystemService(android.os.PowerManager::class.java).isInteractive
            visibility = if (hidden) GONE else VISIBLE
            if (hidden || !screenOn) {
                // Nadie la está viendo: revisamos dos veces por segundo sin dibujar (ahorra batería).
                Choreographer.getInstance().postFrameCallbackDelayed(this, 500)
                return
            }
            lastFrame = frameTimeNanos
            // Cuando te escucha o habla, la burbuja "late" un poquito para que sepas que te oyó.
            val active = HanaLive.mode == Mode.LISTENING || HanaLive.mode == Mode.SPEAKING || HanaLive.mode == Mode.THINKING
            val target = if (active) 0.98f + 0.02f * kotlin.math.sin(frameTimeNanos / 160_000_000.0).toFloat() else 0.9f
            pivotX = width / 2f; pivotY = height / 2f
            scaleX += (target - scaleX) * 0.3f
            scaleY = scaleX
            invalidate()
            // ~20 fps: suficiente para la animación y gasta menos batería
            Choreographer.getInstance().postFrameCallbackDelayed(this, 40)
        }
    }

    fun start() {
        running = true
        Choreographer.getInstance().postFrameCallback(frame)
    }

    fun stop() {
        running = false
        Choreographer.getInstance().removeFrameCallback(frame)
    }

    override fun onDraw(canvas: Canvas) {
        val t = (System.nanoTime() - startNs) / 1_000_000_000f
        val w = width.toFloat(); val h = height.toFloat()
        val dens = resources.displayMetrics.density
        val stroke = 3f * dens
        box.set(stroke / 2, stroke / 2, w - stroke / 2, h - stroke / 2)
        val r = 22f * dens

        // Parpadeo y boca
        val talking = HanaLive.talking
        if (t > nextBlink) { blinkUntil = t + 0.14f; nextBlink = t + 2.5f + Random.nextFloat() * 3.5f }
        if (talking && t > nextMouth) { mouthOpen = !mouthOpen; nextMouth = t + 0.11f + Random.nextFloat() * 0.12f }
        if (!talking) mouthOpen = false
        val expr = HanaLive.expression
        val baseLike = expr == Expr.BASE || !images.containsKey(expr)
        val key = when {
            talking && mouthOpen && baseLike && images.containsKey(Expr.TALK) -> Expr.TALK
            !talking && t < blinkUntil && baseLike && images.containsKey(Expr.BLINK) -> Expr.BLINK
            images.containsKey(expr) -> expr
            else -> Expr.BASE
        }
        val bmp = images[key] ?: images[Expr.BASE] ?: return

        canvas.save()
        clip.reset()
        clip.addOval(box, Path.Direction.CW)
        canvas.clipPath(clip)
        canvas.drawColor(bg)
        val scale = w / crop.width()
        canvas.scale(scale, scale)
        canvas.translate(-crop.left, -crop.top)
        val m = mesh
        val layer = layers[key]
        val fill = fillBmp
        if (m != null && layer != null && fill != null) {
            canvas.drawBitmap(bmp, 0f, 0f, paint)
            canvas.drawBitmap(fill, null, RectF(0f, 0f, bmp.width.toFloat(), bmp.height.toFloat()), paint)
            canvas.drawBitmapMesh(layer, m.meshW, m.meshH, m.update(t), 0, null, 0, paint)
        } else if (m != null) canvas.drawBitmapMesh(bmp, m.meshW, m.meshH, m.update(t), 0, null, 0, paint)
        else canvas.drawBitmap(bmp, 0f, 0f, paint)
        canvas.restore()

        // Borde según lo que esté haciendo
        ring.strokeWidth = stroke
        ring.color = when (HanaLive.mode) {
            Mode.LISTENING -> Color.rgb(46, 158, 91)
            Mode.THINKING, Mode.LOADING -> Color.rgb(224, 163, 58)
            Mode.SPEAKING -> Color.rgb(217, 79, 138)
            Mode.OFF -> Color.rgb(160, 150, 155)
            else -> Color.argb(200, 255, 255, 255)
        }
        canvas.drawOval(box, ring)
    }
}
