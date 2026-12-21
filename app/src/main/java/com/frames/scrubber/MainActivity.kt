package com.frames.scrubber

import android.app.Activity
import android.content.ContentValues
import android.content.Context
import android.content.Intent
import android.graphics.*
import android.media.MediaMetadataRetriever
import android.net.Uri
import android.os.*
import android.provider.MediaStore
import android.view.*
import android.widget.*
import androidx.media3.common.MediaItem
import androidx.media3.common.Player
import androidx.media3.common.util.UnstableApi
import androidx.media3.exoplayer.ExoPlayer
import androidx.media3.exoplayer.SeekParameters
import androidx.media3.ui.PlayerView
import java.util.concurrent.Executors
import kotlin.math.ceil
import kotlin.math.roundToInt

@androidx.annotation.OptIn(UnstableApi::class)
class MainActivity : Activity() {
  private lateinit var p: ExoPlayer
  private lateinit var info: TextView
  private lateinit var scrub: Scrub
  private val io = Executors.newSingleThreadExecutor()
  private var uri: Uri? = null
  private var fps = 30f; private var total = 0; private var cur = 0; private var ready = false
  private var mode = 1
  private val prefs by lazy { getSharedPreferences("frames", MODE_PRIVATE) }
  private var resume = 0
  private val modes = floatArrayOf(1f, .25f, .06f, 0f)
  private val names = arrayOf("Normal", "Lent", "Très lent", "Précis")
  private fun dp(v: Int) = (v * resources.displayMetrics.density).toInt()

  override fun onCreate(s: Bundle?) {
    super.onCreate(s)
    window.decorView.systemUiVisibility = View.SYSTEM_UI_FLAG_FULLSCREEN or View.SYSTEM_UI_FLAG_HIDE_NAVIGATION or
      View.SYSTEM_UI_FLAG_IMMERSIVE_STICKY or View.SYSTEM_UI_FLAG_LAYOUT_FULLSCREEN or View.SYSTEM_UI_FLAG_LAYOUT_HIDE_NAVIGATION
    window.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
    val pv = PlayerView(this).apply { useController = false; setBackgroundColor(Color.BLACK) }
    p = ExoPlayer.Builder(this).build().also {
      it.setSeekParameters(SeekParameters.EXACT); it.playWhenReady = false; pv.player = it
      it.addListener(object : Player.Listener {
        override fun onPlaybackStateChanged(st: Int) {
          if (st == Player.STATE_READY && !ready) onReady()
          if (st == Player.STATE_READY || st == Player.STATE_ENDED) flush()
        }
        override fun onPlayerError(e: androidx.media3.common.PlaybackException) {
          Toast.makeText(this@MainActivity, "Impossible d’ouvrir cette vidéo", Toast.LENGTH_LONG).show(); pick()
        }
      })
    }
    info = TextView(this).apply { setTextColor(Color.WHITE); textSize = 12f }
    scrub = Scrub(this)
    val rowA = LinearLayout(this); val rowB = LinearLayout(this)
    fun btn(t: String, w: Float = 1f) = Button(this).apply { text = t; isAllCaps = false; layoutParams = LinearLayout.LayoutParams(0, dp(46), w) }
    fun hold(b: Button, d: Int) {
      val h = Handler(Looper.getMainLooper())
      val rep = object : Runnable { override fun run() { go(cur + d); h.postDelayed(this, 70) } }
      b.setOnTouchListener { _, e ->
        when (e.actionMasked) {
          MotionEvent.ACTION_DOWN -> { go(cur + d); h.postDelayed(rep, 350) }
          MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> h.removeCallbacks(rep)
        }
        true
      }
    }
    val b10m = btn("⏪"); val b1m = btn("◀"); val ex = btn("📸 Extraire", 2.4f); val b1p = btn("▶"); val b10p = btn("⏩")
    hold(b10m, -10); hold(b1m, -1); hold(b1p, 1); hold(b10p, 10)
    ex.setOnClickListener { extract() }
    listOf(b10m, b1m, ex, b1p, b10p).forEach { rowA.addView(it) }
    val chips = names.indices.map { i -> btn(names[i]).apply { setOnClickListener { mode = i; chipsUi(rowB) } } }
    chips.forEach { rowB.addView(it) }
    val open = btn("📂", .6f).apply { setOnClickListener { pick() } }
    rowB.addView(open)
    chipsUi(rowB)
    val panel = LinearLayout(this).apply {
      orientation = LinearLayout.VERTICAL; setBackgroundColor(0xB8101014.toInt()); setPadding(dp(10), dp(6), dp(10), dp(14))
      addView(info); addView(scrub, LinearLayout.LayoutParams(-1, dp(56)).apply { topMargin = dp(4); bottomMargin = dp(4) }); addView(rowA); addView(rowB)
    }
    pv.setOnClickListener { panel.visibility = if (panel.visibility == View.VISIBLE) View.GONE else View.VISIBLE }
    setContentView(FrameLayout(this).apply {
      addView(pv, FrameLayout.LayoutParams(-1, -1))
      addView(panel, FrameLayout.LayoutParams(-1, -2, Gravity.BOTTOM))
    })
    val v = intent?.data ?: prefs.getString("last", null)?.let { Uri.parse(it) }
    if (v != null) load(v) else pick()
  }

  private fun chipsUi(row: LinearLayout) { for (i in names.indices) (row.getChildAt(i) as Button).alpha = if (i == mode) 1f else .55f }
  private fun pick() = startActivityForResult(Intent(Intent.ACTION_OPEN_DOCUMENT).addCategory(Intent.CATEGORY_OPENABLE).setType("video/*").addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION or Intent.FLAG_GRANT_PERSISTABLE_URI_PERMISSION), 1)
  @Deprecated("ok") override fun onActivityResult(r: Int, c: Int, d: Intent?) { d?.data?.let { try { contentResolver.takePersistableUriPermission(it, Intent.FLAG_GRANT_READ_URI_PERMISSION) } catch (e: Exception) {}; load(it) } }

  private fun load(u: Uri) {
    save()
    resume = prefs.getInt("pos:$u", 0)
    uri = u; ready = false; total = 0; cur = 0; scrub.thumbs = emptyArray(); scrub.invalidate()
    p.setMediaItem(MediaItem.fromUri(u)); p.prepare()
  }

  private fun onReady() {
    if (p.duration <= 0) return
    ready = true
    val f = p.videoFormat
    fps = f?.frameRate?.takeIf { it > 1f } ?: 30f
    total = (p.duration / 1000f * fps).toInt().coerceAtLeast(1)
    var ar = if (f != null && f.height > 0) f.width.toFloat() / f.height else 16f / 9
    if (f != null && f.rotationDegrees % 180 != 0) ar = 1f / ar
    go(resume)
    if (resume > 0) Toast.makeText(this, "Reprise à l’image ${resume + 1}", Toast.LENGTH_SHORT).show()
    buildFilm(ar)
  }

  // Une seule recherche à la fois : on n'envoie la suivante que quand l'image précédente est affichée
  private var pending = -1L
  private fun flush() {
    val st = p.playbackState
    if (pending >= 0 && (st == Player.STATE_READY || st == Player.STATE_ENDED)) { val t = pending; pending = -1; p.seekTo(t) }
  }
  private fun go(i: Int, exact: Boolean = true) {
    if (!ready) return
    cur = i.coerceIn(0, total - 1)
    pending = ((cur + .5f) * 1000f / fps).toLong()
    flush()
    val t = (cur + .5f) / fps
    info.text = "v5 · Image ${cur + 1} / $total  ·  ${(t / 60).toInt()}:${"%06.3f".format(t % 60)}  ·  $fps i/s"
    scrub.invalidate()
  }

  private fun buildFilm(ar: Float) {
    val u = uri ?: return; val h = scrub.height.coerceAtLeast(dp(56)); val w = scrub.width.coerceAtLeast(dp(300))
    val tw = (h * ar).toInt().coerceAtLeast(1); val n = ceil(w / tw.toFloat()).toInt().coerceAtLeast(1)
    val arr = arrayOfNulls<Bitmap>(n); scrub.thumbs = arr
    val dur = p.duration * 1000 // lu ici, sur le thread principal (ExoPlayer l'exige)
    io.execute {
      val r = MediaMetadataRetriever()
      try {
        r.setDataSource(this, u)
        for (i in 0 until n) {
          if (uri != u) break
          try { arr[i] = r.getScaledFrameAtTime(((i + .5) / n * dur).toLong(), MediaMetadataRetriever.OPTION_CLOSEST_SYNC, tw, h) } catch (e: Exception) {}
          scrub.postInvalidate()
        }
      } catch (e: Exception) {} finally { r.release() }
    }
  }

  private fun extract() {
    val u = uri ?: return; if (!ready) return
    val i = cur; val us = ((i + .5) * 1e6 / fps).toLong()
    io.execute {
      try {
        val r = MediaMetadataRetriever(); r.setDataSource(this, u)
        val bmp = r.getFrameAtTime(us, MediaMetadataRetriever.OPTION_CLOSEST) ?: throw Exception("vide")
        r.release()
        val name = "frame_%05d.png".format(i + 1)
        val cv = ContentValues().apply {
          put(MediaStore.Images.Media.DISPLAY_NAME, name); put(MediaStore.Images.Media.MIME_TYPE, "image/png")
          put(MediaStore.Images.Media.RELATIVE_PATH, "Pictures/FrameScrubber")
        }
        val out = contentResolver.insert(MediaStore.Images.Media.EXTERNAL_CONTENT_URI, cv)!!
        contentResolver.openOutputStream(out)!!.use { bmp.compress(Bitmap.CompressFormat.PNG, 100, it) }
        runOnUiThread { Toast.makeText(this, "✓ $name (${bmp.width}×${bmp.height})", Toast.LENGTH_SHORT).show() }
      } catch (e: Exception) { runOnUiThread { Toast.makeText(this, "Échec de l’extraction", Toast.LENGTH_SHORT).show() } }
    }
  }

  private fun save() {
    val u = uri ?: return; if (!ready) return
    prefs.edit().putString("last", u.toString()).putInt("pos:$u", cur).apply()
  }
  override fun onPause() { super.onPause(); save() }
  override fun onStop() { super.onStop(); p.pause() }
  override fun onDestroy() { super.onDestroy(); p.release(); io.shutdown() }

  inner class Scrub(c: Context) : View(c) {
    var thumbs: Array<Bitmap?> = emptyArray()
    private val pt = Paint(); private val ph = Paint().apply { color = 0xFFFFD60A.toInt() }
    private var x0 = 0f; private var f0 = 0f
    private val settle = Runnable { go(cur) }
    override fun onDraw(c: Canvas) {
      c.drawColor(0xFF222222.toInt())
      val n = thumbs.size; val sw = width / n.coerceAtLeast(1).toFloat()
      thumbs.forEachIndexed { i, b -> b?.let { c.drawBitmap(it, null, RectF(i * sw, 0f, (i + 1) * sw, height.toFloat()), pt) } }
      if (total > 1) { val x = cur / (total - 1f) * (width - dp(4)); c.drawRect(x, 0f, x + dp(4), height.toFloat(), ph) }
    }
    override fun onTouchEvent(e: MotionEvent): Boolean {
      when (e.actionMasked) {
        MotionEvent.ACTION_DOWN -> { x0 = e.x; f0 = cur.toFloat(); parent.requestDisallowInterceptTouchEvent(true) }
        MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> { removeCallbacks(settle); go(cur) }
        MotionEvent.ACTION_MOVE -> {
          val k = if (modes[mode] == 0f) .1f else total / width.toFloat() * modes[mode]
          go((f0 + (e.x - x0) * k).roundToInt(), false); removeCallbacks(settle); postDelayed(settle, 150)
        }
      }
      return true
    }
  }
}
