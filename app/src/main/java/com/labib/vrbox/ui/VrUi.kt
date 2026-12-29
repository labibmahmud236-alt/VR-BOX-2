package com.labib.vrbox.ui

import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.RectF
import android.graphics.Typeface
import com.labib.vrbox.browser.Bookmark
import com.labib.vrbox.browser.ExtensionInfo
import com.labib.vrbox.browser.HistoryEntry
import com.labib.vrbox.media.FolderItem
import com.labib.vrbox.media.VideoItem
import com.labib.vrbox.settings.SettingsStore

enum class Screen {
    HOME, VIDEOS, SCENES, SETTINGS, CALIBRATION, KEYBOARD,
    CONFIRM_DELETE, EXTENSIONS, LISTS, SUBTITLES
}

enum class KeyboardTarget { ADDRESS, VIDEO_SEARCH, EXTENSION_URL, BROWSER_TEXT }

data class SceneInfo(val file: String, val nameBn: String, val nameEn: String)

data class Region(val id: String, val rect: RectF)

/**
 * All in-VR 2D UI, drawn to Canvas bitmaps that the renderer textures onto
 * the floating screen (main, 1600x900) and control bar (1600x380).
 * Hit regions are rebuilt on every draw; the activity maps the hand/gaze
 * cursor into canvas UV and dispatches region ids as actions.
 */
class VrUi(private val settings: SettingsStore) {
    val mainBitmap: Bitmap = Bitmap.createBitmap(MAIN_W, MAIN_H, Bitmap.Config.ARGB_8888)
    val barBitmap: Bitmap = Bitmap.createBitmap(BAR_W, BAR_H, Bitmap.Config.ARGB_8888)
    private val mainCanvas = Canvas(mainBitmap)
    private val barCanvas = Canvas(barBitmap)

    var screen: Screen = Screen.HOME
    var onAction: ((String) -> Unit)? = null

    // ---- data supplied by the activity ----
    var handDetected: Boolean = false
    var mouseConnected: Boolean = false
    var fps: Int = 0
    var statusMessage: String = ""
    var videos: List<VideoItem> = emptyList()
    var folders: List<FolderItem> = emptyList()
    var currentFolder: String? = null
    var sortLabel: String = "Date"
    var videoSearch: String = ""
    var thumbnails: Map<Long, Bitmap> = emptyMap()
    var scenes: List<SceneInfo> = emptyList()
    var sceneThumbs: Map<String, Bitmap> = emptyMap()
    var pendingDelete: VideoItem? = null
    var extensions: List<ExtensionInfo> = emptyList()
    var bookmarks: List<Bookmark> = emptyList()
    var history: List<HistoryEntry> = emptyList()
    var tabTitles: List<String> = emptyList()
    var activeTabIndex: Int = 0
    var subtitleTracks: List<String> = emptyList()
    var rawTipX: Float = 0.5f
    var rawTipY: Float = 0.5f

    // player status (bar)
    var playerTitle: String = ""
    var playerPlaying: Boolean = false
    var playerPosMs: Long = 0
    var playerDurMs: Long = 0
    var playerModeLabel: String = "2D"
    var subtitleText: String = ""
    var volume: Float = 1f
    var speed: Float = 1f

    // browser status (bar)
    var browserUrl: String = ""
    var browserTitle: String = ""
    var browserLoading: Boolean = false
    var browserProgress: Int = 0
    var browserCanBack: Boolean = false
    var browserCanForward: Boolean = false
    var browserBookmarked: Boolean = false

    // keyboard
    var keyboardTarget: KeyboardTarget = KeyboardTarget.ADDRESS
    var keyboardText: String = ""
    var keyboardBangla: Boolean = false
    var keyboardReturnScreen: Screen = Screen.HOME
    var voiceListening: Boolean = false

    private val mainRegions = ArrayList<Region>()
    private val barRegions = ArrayList<Region>()
    var hoverId: String? = null
        private set

    private var videoScroll = 0f
    private var folderScroll = 0f
    private var listScroll = 0f
    private var extScroll = 0f

    private val bg = Paint().apply { color = Color.rgb(11, 14, 20) }
    private val panel = Paint().apply { color = Color.argb(235, 22, 28, 40); isAntiAlias = true }
    private val btn = Paint().apply { color = Color.rgb(32, 42, 62); isAntiAlias = true }
    private val btnHover = Paint().apply { color = Color.rgb(245, 197, 24); isAntiAlias = true }
    private val btnDanger = Paint().apply { color = Color.rgb(150, 35, 35); isAntiAlias = true }
    private val textPaint = Paint().apply {
        color = Color.WHITE; isAntiAlias = true; typeface = Typeface.DEFAULT_BOLD
    }
    private val smallPaint = Paint().apply {
        color = Color.rgb(190, 200, 215); isAntiAlias = true
    }
    private val goldPaint = Paint().apply {
        color = Color.rgb(245, 197, 24); isAntiAlias = true; typeface = Typeface.DEFAULT_BOLD
    }

    // ------------------------------------------------------------------ API
    fun drawMain(): Bitmap {
        mainRegions.clear()
        val c = mainCanvas
        c.drawRect(0f, 0f, MAIN_W.toFloat(), MAIN_H.toFloat(), bg)
        when (screen) {
            Screen.HOME -> drawHome(c)
            Screen.VIDEOS -> drawVideos(c)
            Screen.SCENES -> drawScenes(c)
            Screen.SETTINGS -> drawSettings(c)
            Screen.CALIBRATION -> drawCalibration(c)
            Screen.KEYBOARD -> drawKeyboard(c)
            Screen.CONFIRM_DELETE -> drawConfirmDelete(c)
            Screen.EXTENSIONS -> drawExtensions(c)
            Screen.LISTS -> drawLists(c)
            Screen.SUBTITLES -> drawSubtitles(c)
        }
        if (!handDetected && !mouseConnected && screen != Screen.CALIBRATION) {
            banner(c, "✋ হাত দেখা যাচ্ছে না — বক্সের সামনে হাত রাখুন / Bluetooth mouse চালু করুন")
        }
        if (statusMessage.isNotBlank()) {
            smallPaint.textSize = 30f
            c.drawText(statusMessage, 40f, MAIN_H - 28f, smallPaint)
        }
        return mainBitmap
    }

    fun drawBar(mode: BarMode): Bitmap {
        barRegions.clear()
        val c = barCanvas
        c.drawRect(0f, 0f, BAR_W.toFloat(), BAR_H.toFloat(), bg)
        when (mode) {
            BarMode.VIDEO -> drawVideoBar(c)
            BarMode.BROWSER -> drawBrowserBar(c)
            BarMode.NONE -> Unit
        }
        return barBitmap
    }

    enum class BarMode { VIDEO, BROWSER, NONE }

    /** Returns region id under canvas UV (0..1), or null. */
    fun hitMain(u: Float, v: Float): String? =
        hit(mainRegions, u * MAIN_W, v * MAIN_H)

    fun hitBar(u: Float, v: Float): String? =
        hit(barRegions, u * BAR_W, v * BAR_H)

    private fun hit(regions: List<Region>, x: Float, y: Float): String? =
        regions.lastOrNull { it.rect.contains(x, y) }?.id

    fun setHover(id: String?) { hoverId = id }

    /** Pinch-drag scrolling for the current list screen. dy in canvas px. */
    fun dragScroll(dyPx: Float) {
        when (screen) {
            Screen.VIDEOS -> videoScroll = (videoScroll - dyPx).coerceAtLeast(0f)
            Screen.LISTS -> listScroll = (listScroll - dyPx).coerceAtLeast(0f)
            Screen.EXTENSIONS -> extScroll = (extScroll - dyPx).coerceAtLeast(0f)
            else -> Unit
        }
    }

    fun resetScrolls() { videoScroll = 0f; folderScroll = 0f; listScroll = 0f; extScroll = 0f }

    // -------------------------------------------------------------- helpers
    private fun banner(c: Canvas, msg: String) {
        val p = Paint().apply { color = Color.argb(230, 120, 70, 10); isAntiAlias = true }
        c.drawRoundRect(RectF(300f, 18f, MAIN_W - 300f, 86f), 24f, 24f, p)
        textPaint.textSize = 34f
        drawCentered(c, msg, MAIN_W / 2f, 64f, textPaint)
    }

    private fun drawCentered(c: Canvas, text: String, cx: Float, y: Float, paint: Paint) {
        val w = paint.measureText(text)
        c.drawText(text, cx - w / 2f, y, paint)
    }

    private fun fitText(text: String, paint: Paint, maxWidth: Float): String {
        if (paint.measureText(text) <= maxWidth) return text
        var t = text
        while (t.isNotEmpty() && paint.measureText("$t…") > maxWidth) t = t.dropLast(1)
        return "$t…"
    }

    private fun button(
        c: Canvas, regions: MutableList<Region>, id: String,
        x: Float, y: Float, w: Float, h: Float, label: String,
        textSize: Float = 38f, danger: Boolean = false
    ) {
        val rect = RectF(x, y, x + w, y + h)
        val paint = when {
            hoverId == id -> btnHover
            danger -> btnDanger
            else -> btn
        }
        c.drawRoundRect(rect, 22f, 22f, paint)
        textPaint.textSize = textSize
        textPaint.color = if (hoverId == id) Color.BLACK else Color.WHITE
        val lines = label.split("\n")
        val lineH = textSize * 1.15f
        var ty = y + h / 2f - (lines.size - 1) * lineH / 2f + textSize * 0.35f
        for (line in lines) {
            drawCentered(c, fitText(line, textPaint, w - 24f), x + w / 2f, ty, textPaint)
            ty += lineH
        }
        textPaint.color = Color.WHITE
        regions += Region(id, rect)
    }

    private fun header(c: Canvas, title: String, backId: String = "nav:home") {
        goldPaint.textSize = 54f
        c.drawText(title, 48f, 92f, goldPaint)
        button(c, mainRegions, backId, MAIN_W - 300f, 28f, 252f, 84f, "⬅ ফিরুন", 36f)
    }

    // -------------------------------------------------------------- screens
    private fun drawHome(c: Canvas) {
        goldPaint.textSize = 76f
        drawCentered(c, "VR Box Player", MAIN_W / 2f, 130f, goldPaint)
        smallPaint.textSize = 34f
        drawCentered(c, "হাতের ইশারায় চালান • Pinch = Click • খোলা হাত ১ সেকেন্ড = Menu • V = Recenter",
            MAIN_W / 2f, 190f, smallPaint)
        val bw = 460f; val bh = 170f; val gap = 36f
        val x0 = (MAIN_W - bw * 3 - gap * 2) / 2f
        val items = listOf(
            "nav:videos" to "🎬\nলোকাল ভিডিও",
            "nav:youtube" to "▶\nYouTube",
            "nav:browser" to "🌐\nব্রাউজার",
            "nav:scenes" to "🏝\n360° Scene",
            "nav:settings" to "⚙\nসেটিংস",
            "nav:calibration" to "✋\nহাত Calibration"
        )
        items.forEachIndexed { i, (id, label) ->
            val col = i % 3; val row = i / 3
            button(c, mainRegions, id, x0 + col * (bw + gap), 250f + row * (bh + gap),
                bw, bh, label, 44f)
        }
        // Quick customize row: scene / screen size / dual screen
        val quick = listOf(
            "scene:prev" to "⏮ Scene",
            "scene:next" to "Scene ⏭",
            "screen:-" to "🖥 − ছোট",
            "screen:+" to "🖥 + বড়",
            "dual:toggle" to if (settings.dualScreen) "🖥🖥 Dual: চালু" else "🖥🖥 Dual: বন্ধ",
            "nav:recenter" to "◎ Recenter"
        )
        val qw = (MAIN_W - 96f) / quick.size
        quick.forEachIndexed { i, (id, label) ->
            button(c, mainRegions, id, 48f + i * qw + 4f, 648f, qw - 8f, 92f, label, 34f)
        }
        smallPaint.textSize = 32f
        val sceneName = scenes.getOrNull(settings.sceneIndex)?.nameBn ?: ""
        val inputStatus = when {
            handDetected && mouseConnected -> "হাত ✓ • Mouse ✓"
            handDetected -> "হাত পাওয়া গেছে ✓"
            mouseConnected -> "Mouse পাওয়া গেছে ✓"
            else -> "হাত/Mouse পাওয়া যায়নি"
        }
        drawCentered(c, "Scene: $sceneName   •   ${fps} fps   •   $inputStatus",
            MAIN_W / 2f, 800f, smallPaint)
        drawCentered(c, "Screen সরাতে: উপরের ধার pinch ধরে টানুন • আকার: নিচের-ডান কোণ টানুন",
            MAIN_W / 2f, 852f, smallPaint)
    }

    private fun drawVideos(c: Canvas) {
        header(c, "🎬 লোকাল ভিডিও")
        button(c, mainRegions, "videos:search", 620f, 28f, 300f, 84f,
            if (videoSearch.isBlank()) "🔍 খুঁজুন" else "🔍 $videoSearch", 34f)
        button(c, mainRegions, "videos:sort", 940f, 28f, 300f, 84f, "↕ $sortLabel", 34f)
        // Folder column
        c.drawRoundRect(RectF(36f, 140f, 420f, MAIN_H - 90f), 20f, 20f, panel)
        var fy = 156f - folderScroll
        button(c, mainRegions, "folder:all", 52f, fy, 352f, 84f,
            "📁 সব ভিডিও (${videos.size})", 34f); fy += 98f
        for (f in folders) {
            if (fy > MAIN_H - 120f) break
            if (fy > 120f) {
                val label = (if (currentFolder == f.name) "▶ " else "📁 ") +
                    "${f.name} (${f.count})"
                button(c, mainRegions, "folder:${f.name}", 52f, fy, 352f, 84f, label, 32f)
            }
            fy += 98f
        }
        // Video rows
        val listX = 452f; val listW = MAIN_W - listX - 36f
        val rowH = 118f
        var y = 140f - videoScroll
        val visible = filteredVideos()
        for (v in visible) {
            if (y > MAIN_H - 90f) break
            if (y + rowH > 130f) {
                val rect = RectF(listX, y, listX + listW, y + rowH - 12f)
                c.drawRoundRect(rect, 18f, 18f,
                    if (hoverId == "video:${v.id}") btnHover else panel)
                thumbnails[v.id]?.let { thumb ->
                    c.drawBitmap(thumb, null,
                        RectF(listX + 10f, y + 8f, listX + 180f, y + rowH - 20f), null)
                }
                textPaint.textSize = 36f
                textPaint.color = if (hoverId == "video:${v.id}") Color.BLACK else Color.WHITE
                c.drawText(fitText(v.name, textPaint, listW - 420f), listX + 200f, y + 52f, textPaint)
                textPaint.color = Color.WHITE
                smallPaint.textSize = 30f
                c.drawText("${v.folder} • ${v.durationText}", listX + 200f, y + 94f, smallPaint)
                mainRegions += Region("video:${v.id}",
                    RectF(listX, y, listX + listW - 120f, y + rowH - 12f))
                button(c, mainRegions, "delete:${v.id}",
                    listX + listW - 110f, y + 14f, 96f, 80f, "🗑", 40f, danger = true)
            }
            y += rowH
        }
        if (visible.isEmpty()) {
            textPaint.textSize = 40f
            drawCentered(c, "কোনো ভিডিও পাওয়া যায়নি। 2D setup-এ permission দিয়েছেন তো?",
                listX + listW / 2f, 420f, textPaint)
        }
        smallPaint.textSize = 28f
        c.drawText("Pinch ধরে উপরে-নিচে টানলে scroll হবে", listX, MAIN_H - 36f, smallPaint)
    }

    fun filteredVideos(): List<VideoItem> {
        var list = videos
        currentFolder?.let { f -> list = list.filter { it.folder == f } }
        if (videoSearch.isNotBlank()) {
            list = list.filter { it.name.contains(videoSearch, ignoreCase = true) }
        }
        return list
    }

    private fun drawScenes(c: Canvas) {
        header(c, "🏝 360° Scene বেছে নিন")
        val cols = 4; val bw = 368f; val bh = 236f; val gap = 24f
        val x0 = (MAIN_W - cols * bw - (cols - 1) * gap) / 2f
        scenes.forEachIndexed { i, scene ->
            val col = i % cols; val row = i / cols
            val x = x0 + col * (bw + gap); val y = 140f + row * (bh + gap)
            val rect = RectF(x, y, x + bw, y + bh)
            sceneThumbs[scene.file]?.let { c.drawBitmap(it, null, rect, null) }
                ?: c.drawRoundRect(rect, 16f, 16f, panel)
            if (i == settings.sceneIndex || hoverId == "scene:$i") {
                val stroke = Paint().apply {
                    style = Paint.Style.STROKE; strokeWidth = 8f
                    color = Color.rgb(245, 197, 24); isAntiAlias = true
                }
                c.drawRoundRect(rect, 16f, 16f, stroke)
            }
            val labelBg = Paint().apply { color = Color.argb(190, 0, 0, 0) }
            c.drawRect(x, y + bh - 64f, x + bw, y + bh, labelBg)
            textPaint.textSize = 32f
            drawCentered(c, "${scene.nameBn} • ${scene.nameEn}", x + bw / 2f, y + bh - 20f, textPaint)
            mainRegions += Region("scene:$i", rect)
        }
        // Dim control
        val y = MAIN_H - 96f
        textPaint.textSize = 36f
        c.drawText("Scene অন্ধকার: ${(settings.sceneDim * 100).toInt()}%", 60f, y + 52f, textPaint)
        button(c, mainRegions, "set:dim:-", 560f, y, 130f, 76f, "−", 44f)
        button(c, mainRegions, "set:dim:+", 710f, y, 130f, 76f, "+", 44f)
        button(c, mainRegions, "nav:recenter", 920f, y, 360f, 76f, "◎ Recenter", 36f)
    }

    private fun settingRow(
        c: Canvas, y: Float, label: String, value: String, id: String
    ) {
        textPaint.textSize = 34f
        c.drawText(label, 70f, y + 50f, textPaint)
        button(c, mainRegions, "set:$id:-", 880f, y, 120f, 72f, "−", 44f)
        textPaint.textSize = 34f
        drawCentered(c, value, 1140f, y + 50f, textPaint)
        button(c, mainRegions, "set:$id:+", 1280f, y, 120f, 72f, "+", 44f)
    }

    private fun drawSettings(c: Canvas) {
        header(c, "⚙ সেটিংস / Customize")
        var y = 132f
        val step = 80f
        settingRow(c, y, "Screen আকার", "%.1f m".format(settings.screenWidthM), "screenw"); y += step
        settingRow(c, y, "Screen দূরত্ব", "%.1f m".format(settings.screenDistanceM), "screend"); y += step
        settingRow(c, y, "দ্বিতীয় Screen আকার", "%.1f m".format(settings.secondPanelWidthM), "secondw"); y += step
        settingRow(c, y, "Screen বাঁক (curve)", "${(settings.screenCurve * 100).toInt()}%", "curve"); y += step
        settingRow(c, y, "Lens distortion (k1)", "%.2f".format(settings.distortionK1), "dist"); y += step
        settingRow(c, y, "চোখের দূরত্ব IPD", "${(settings.eyeHalfDistance * 2000).toInt()} mm", "ipd"); y += step
        settingRow(c, y, "Brightness", "${(settings.brightness * 100).toInt()}%", "bright"); y += step
        settingRow(c, y, "হাতের sensitivity", "%.2f".format(settings.handSensitivity), "sens"); y += step
        settingRow(c, y, "Mouse sensitivity", "%.2f".format(settings.mouseSensitivity), "mousesens"); y += step
        // Toggle buttons, two rows of three
        val handLabel = when (settings.handMode) {
            1 -> "হাত: ডান (Right)"; 2 -> "হাত: বাম (Left)"; else -> "হাত: যেকোনো ✓"
        }
        val toggles = listOf(
            "set:dual:toggle" to if (settings.dualScreen) "🖥🖥 Dual Screen: চালু" else "🖥🖥 Dual Screen: বন্ধ",
            "set:secondside:toggle" to
                if (settings.secondPanelSide > 0) "দ্বিতীয় Screen: ডানে ➡" else "⬅ দ্বিতীয় Screen: বামে",
            "set:hand:toggle" to handLabel,
            "set:gaze:toggle" to "Gaze cursor: ${if (settings.gazeFallback) "চালু" else "বন্ধ"}",
            "set:headflip:toggle" to
                if (settings.headFlip) "ফোন উল্টা করে ঢোকানো: হ্যাঁ" else "ফোন উল্টা করে ঢোকানো: না",
            "panels:reset" to "↺ Screen অবস্থান Reset"
        )
        val tw = (MAIN_W - 96f) / 3f
        toggles.forEachIndexed { i, (id, label) ->
            val col = i % 3; val row = i / 3
            button(c, mainRegions, id, 48f + col * tw + 4f, y + row * 92f,
                tw - 8f, 84f, label, 32f)
        }
    }

    private fun drawCalibration(c: Canvas) {
        header(c, "✋ হাত Calibration")
        smallPaint.textSize = 34f
        c.drawText("আঙুলের ডগা বাক্সের চার ধারে নিয়ে গিয়ে প্রতিটি ধার সেট করুন।",
            60f, 160f, smallPaint)
        // Calibration box showing live fingertip
        val box = RectF(160f, 200f, 900f, 700f)
        c.drawRoundRect(box, 20f, 20f, panel)
        val range = RectF(
            box.left + settings.calibMinX * box.width(),
            box.top + settings.calibMinY * box.height(),
            box.left + settings.calibMaxX * box.width(),
            box.top + settings.calibMaxY * box.height()
        )
        val stroke = Paint().apply {
            style = Paint.Style.STROKE; strokeWidth = 5f
            color = Color.rgb(245, 197, 24)
        }
        c.drawRect(range, stroke)
        val dot = Paint().apply { color = Color.rgb(90, 230, 120); isAntiAlias = true }
        c.drawCircle(box.left + rawTipX * box.width(),
            box.top + rawTipY * box.height(), 22f, dot)
        textPaint.textSize = 34f
        drawCentered(c, if (handDetected) "হাত দেখা যাচ্ছে ✓" else "হাত দেখা যাচ্ছে না ✋",
            box.centerX(), 760f, textPaint)
        val bx = 980f; var by = 200f
        val items = listOf(
            "cal:minx" to "⬅ বাম ধার সেট",
            "cal:maxx" to "ডান ধার সেট ➡",
            "cal:miny" to "⬆ উপরের ধার সেট",
            "cal:maxy" to "নিচের ধার সেট ⬇",
            "cal:reset" to "↺ Reset"
        )
        for ((id, label) in items) {
            button(c, mainRegions, id, bx, by, 520f, 92f, label, 36f)
            by += 110f
        }
    }

    private fun drawConfirmDelete(c: Canvas) {
        val v = pendingDelete
        c.drawRoundRect(RectF(250f, 200f, MAIN_W - 250f, 700f), 28f, 28f, panel)
        goldPaint.textSize = 56f
        drawCentered(c, "🗑 ভিডিওটি মুছে ফেলবেন?", MAIN_W / 2f, 320f, goldPaint)
        textPaint.textSize = 38f
        drawCentered(c, fitText(v?.name ?: "", textPaint, 1000f), MAIN_W / 2f, 400f, textPaint)
        smallPaint.textSize = 32f
        drawCentered(c, "মুছে ফেললে আর ফেরত পাওয়া যাবে না।", MAIN_W / 2f, 460f, smallPaint)
        button(c, mainRegions, "delete:confirm", 380f, 520f, 380f, 120f, "হ্যাঁ, মুছুন", 42f, danger = true)
        button(c, mainRegions, "delete:cancel", 840f, 520f, 380f, 120f, "না, থাক", 42f)
    }

    private fun drawSubtitles(c: Canvas) {
        header(c, "💬 Subtitle বেছে নিন", "nav:back-to-video")
        var y = 150f
        button(c, mainRegions, "sub:off", 200f, y, 1200f, 92f, "Subtitle বন্ধ (Off)", 40f); y += 112f
        subtitleTracks.forEachIndexed { i, label ->
            if (y < MAIN_H - 120f) {
                button(c, mainRegions, "sub:$i", 200f, y, 1200f, 92f, label, 40f)
            }
            y += 112f
        }
        if (subtitleTracks.isEmpty()) {
            textPaint.textSize = 38f
            drawCentered(c, "এই ভিডিওতে কোনো subtitle track নেই।",
                MAIN_W / 2f, 420f, textPaint)
            smallPaint.textSize = 32f
            drawCentered(c, "ভিডিওর পাশে একই নামের .srt ফাইল থাকলে সেটা auto-load হয়।",
                MAIN_W / 2f, 480f, smallPaint)
        }
    }

    private fun drawExtensions(c: Canvas) {
        header(c, "🧩 Extensions (Firefox)", "nav:back-to-browser")
        button(c, mainRegions, "ext:install-url", 60f, 138f, 700f, 88f,
            "➕ .xpi URL দিয়ে Install", 36f)
        smallPaint.textSize = 30f
        c.drawText("শুধু Mozilla-signed, Android-compatible extension চলবে।",
            790f, 192f, smallPaint)
        var y = 250f - extScroll
        // Suggested
        textPaint.textSize = 36f
        if (y > 220f) c.drawText("সাজেস্ট করা:", 60f, y + 40f, textPaint)
        y += 60f
        for ((slug, name) in SUGGESTED_EXTENSIONS) {
            if (y in 230f..(MAIN_H - 110f)) {
                c.drawRoundRect(RectF(60f, y, MAIN_W - 60f, y + 88f), 16f, 16f, panel)
                textPaint.textSize = 36f
                c.drawText(name, 90f, y + 56f, textPaint)
                button(c, mainRegions, "ext:suggest:$slug",
                    MAIN_W - 360f, y + 8f, 270f, 72f, "Install", 34f)
            }
            y += 102f
        }
        if (y in 230f..(MAIN_H - 60f)) {
            textPaint.textSize = 36f
            c.drawText("Install করা আছে (${extensions.size}):", 60f, y + 40f, textPaint)
        }
        y += 60f
        for (ext in extensions) {
            if (y in 230f..(MAIN_H - 110f)) {
                c.drawRoundRect(RectF(60f, y, MAIN_W - 60f, y + 88f), 16f, 16f, panel)
                textPaint.textSize = 34f
                c.drawText(fitText("${ext.name} ${ext.version}", textPaint, 640f),
                    90f, y + 56f, textPaint)
                button(c, mainRegions, "ext:toggle:${ext.id}",
                    760f, y + 8f, 300f, 72f,
                    if (ext.enabled) "Disable" else "Enable", 34f)
                button(c, mainRegions, "ext:remove:${ext.id}",
                    1090f, y + 8f, 300f, 72f, "Remove", 34f, danger = true)
            }
            y += 102f
        }
    }

    private fun drawLists(c: Canvas) {
        header(c, "🗂 Tabs • Bookmarks • History", "nav:back-to-browser")
        var y = 150f - listScroll
        textPaint.textSize = 38f
        if (y > 130f) c.drawText("Tabs:", 60f, y + 44f, textPaint)
        y += 64f
        tabTitles.forEachIndexed { i, title ->
            if (y in 140f..(MAIN_H - 110f)) {
                val label = (if (i == activeTabIndex) "▶ " else "") + title
                button(c, mainRegions, "tab:$i", 60f, y, 1150f, 84f, label, 34f)
                button(c, mainRegions, "tab:close:$i", 1240f, y, 300f, 84f, "✕ বন্ধ", 34f)
            }
            y += 98f
        }
        if (y in 140f..(MAIN_H - 110f)) {
            button(c, mainRegions, "tab:new", 60f, y, 500f, 84f, "➕ নতুন Tab", 36f)
        }
        y += 110f
        if (y in 140f..(MAIN_H - 60f)) {
            textPaint.textSize = 38f
            c.drawText("★ Bookmarks:", 60f, y + 44f, textPaint)
        }
        y += 64f
        for (b in bookmarks) {
            if (y in 140f..(MAIN_H - 110f)) {
                button(c, mainRegions, "open:${b.url}", 60f, y, MAIN_W - 120f, 84f,
                    "★ ${b.title}", 34f)
            }
            y += 98f
        }
        if (y in 140f..(MAIN_H - 60f)) {
            textPaint.textSize = 38f
            c.drawText("🕘 History:", 60f, y + 44f, textPaint)
            button(c, mainRegions, "history:clear", 1100f, y - 16f, 440f, 76f,
                "History মুছুন", 34f, danger = true)
        }
        y += 64f
        for (h in history.take(30)) {
            if (y in 140f..(MAIN_H - 110f)) {
                button(c, mainRegions, "open:${h.url}", 60f, y, MAIN_W - 120f, 84f,
                    h.title, 34f)
            }
            y += 98f
        }
    }

    // -------------------------------------------------------------- keyboard
    private fun drawKeyboard(c: Canvas) {
        val title = when (keyboardTarget) {
            KeyboardTarget.ADDRESS -> "🌐 ঠিকানা / Search লিখুন"
            KeyboardTarget.VIDEO_SEARCH -> "🔍 ভিডিও খুঁজুন"
            KeyboardTarget.EXTENSION_URL -> "🧩 Extension .xpi URL"
            KeyboardTarget.BROWSER_TEXT -> "⌨ ওয়েবপেজে লিখুন"
        }
        goldPaint.textSize = 48f
        c.drawText(title, 48f, 80f, goldPaint)
        // Text field
        c.drawRoundRect(RectF(48f, 104f, MAIN_W - 48f, 196f), 18f, 18f, panel)
        textPaint.textSize = 44f
        val shown = if (keyboardText.isEmpty()) "এখানে লেখা উঠবে…" else keyboardText + "▌"
        c.drawText(fitText(shown, textPaint, MAIN_W - 160f), 76f, 166f, textPaint)

        val rows = if (keyboardBangla) BANGLA_ROWS else ENGLISH_ROWS
        var y = 220f
        val rowH = 104f
        for (row in rows) {
            val keys = row.split(" ")
            val kw = (MAIN_W - 96f) / keys.size
            keys.forEachIndexed { i, key ->
                button(c, mainRegions, "key:$key", 48f + i * kw + 4f, y, kw - 8f, rowH - 12f,
                    key, 40f)
            }
            y += rowH
        }
        // Bottom row
        val by = y + 4f
        button(c, mainRegions, "key:lang", 48f, by, 230f, 96f,
            if (keyboardBangla) "EN" else "বাংলা", 38f)
        button(c, mainRegions, "key:space", 292f, by, 520f, 96f, "Space ␣", 38f)
        button(c, mainRegions, "key:backspace", 826f, by, 230f, 96f, "⌫", 44f)
        button(c, mainRegions, "key:voice", 1070f, by, 230f, 96f,
            if (voiceListening) "🎙 শুনছি…" else "🎙 Voice", 36f)
        button(c, mainRegions, "key:done", 1314f, by, 238f, 96f, "✔ Done", 38f)
    }

    // -------------------------------------------------------------- bars
    private fun fmtTime(ms: Long): String {
        val s = (ms / 1000).coerceAtLeast(0)
        return if (s >= 3600) "%d:%02d:%02d".format(s / 3600, (s % 3600) / 60, s % 60)
        else "%d:%02d".format(s / 60, s % 60)
    }

    private fun drawVideoBar(c: Canvas) {
        // Subtitle line
        if (subtitleText.isNotBlank()) {
            val p = Paint().apply { color = Color.argb(210, 0, 0, 0); isAntiAlias = true }
            val lines = subtitleText.split("\n").take(2)
            val boxH = if (lines.size > 1) 104f else 68f
            c.drawRoundRect(RectF(200f, 4f, BAR_W - 200f, 4f + boxH), 16f, 16f, p)
            textPaint.textSize = 38f
            lines.forEachIndexed { i, line ->
                drawCentered(c, fitText(line, textPaint, BAR_W - 460f),
                    BAR_W / 2f, 48f + i * 44f, textPaint)
            }
        }
        textPaint.textSize = 34f
        c.drawText(fitText(playerTitle, textPaint, 900f), 36f, 116f, textPaint)
        smallPaint.textSize = 32f
        val time = "${fmtTime(playerPosMs)} / ${fmtTime(playerDurMs)}"
        c.drawText(time, BAR_W - 36f - smallPaint.measureText(time), 116f, smallPaint)
        // Seek bar
        val seekRect = RectF(36f, 132f, BAR_W - 36f, 176f)
        c.drawRoundRect(seekRect, 16f, 16f, panel)
        if (playerDurMs > 0) {
            val frac = (playerPosMs.toFloat() / playerDurMs).coerceIn(0f, 1f)
            val fill = Paint().apply { color = Color.rgb(245, 197, 24); isAntiAlias = true }
            c.drawRoundRect(RectF(seekRect.left, seekRect.top,
                seekRect.left + seekRect.width() * frac, seekRect.bottom), 16f, 16f, fill)
        }
        barRegions += Region("player:seek", seekRect)
        // Buttons
        val labels = listOf(
            "player:prev" to "⏮",
            "player:back10" to "⏪10",
            "player:playpause" to if (playerPlaying) "⏸ Pause" else "▶ Play",
            "player:fwd10" to "10⏩",
            "player:next" to "⏭",
            "player:vol-" to "🔉",
            "player:vol+" to "🔊",
            "player:mode" to playerModeLabel,
            "player:subs" to "💬",
            "player:speed" to "${speed}×",
            "screen:-" to "🖥−",
            "screen:+" to "🖥+",
            "dual:toggle" to "🖥🖥",
            "scene:next" to "🏝⏭",
            "nav:home" to "🏠",
            "bar:hide" to "⬇"
        )
        val bw = (BAR_W - 72f) / labels.size
        labels.forEachIndexed { i, (id, label) ->
            button(c, barRegions, id, 36f + i * bw + 4f, 196f, bw - 8f, 120f, label, 36f)
        }
        smallPaint.textSize = 28f
        drawCentered(c, "Screen সরাতে উপরের ধার, আকার বদলাতে নিচের-ডান কোণ pinch ধরে টানুন",
            BAR_W / 2f, 356f, smallPaint)
    }

    private fun drawBrowserBar(c: Canvas) {
        textPaint.textSize = 34f
        c.drawText(fitText(browserTitle.ifBlank { "Browser" }, textPaint, 700f), 36f, 62f, textPaint)
        smallPaint.textSize = 30f
        c.drawText(fitText(browserUrl, smallPaint, 1500f), 36f, 108f, smallPaint)
        if (browserLoading) {
            val fill = Paint().apply { color = Color.rgb(245, 197, 24) }
            c.drawRect(0f, 122f, BAR_W * browserProgress / 100f, 134f, fill)
        }
        val labels = listOf(
            "browser:back" to if (browserCanBack) "⬅" else "⬅·",
            "browser:forward" to if (browserCanForward) "➡" else "➡·",
            "browser:reload" to if (browserLoading) "✕" else "↻",
            "browser:address" to "⌨ ঠিকানা",
            "browser:youtube" to "▶ YouTube",
            "browser:tabs" to "🗂 Tabs",
            "browser:bookmark" to if (browserBookmarked) "★" else "☆",
            "browser:extensions" to "🧩",
            "browser:keyboard" to "⌨ লিখুন",
            "screen:-" to "🖥−",
            "screen:+" to "🖥+",
            "dual:toggle" to "🖥🖥",
            "scene:next" to "🏝⏭",
            "nav:home" to "🏠",
            "bar:hide" to "⬇"
        )
        val bw = (BAR_W - 72f) / labels.size
        labels.forEachIndexed { i, (id, label) ->
            button(c, barRegions, id, 36f + i * bw + 4f, 150f, bw - 8f, 130f, label, 36f)
        }
        smallPaint.textSize = 28f
        drawCentered(c, "Pinch = click • Pinch ধরে টানুন = scroll • Swipe ←/→ = back/forward",
            BAR_W / 2f, 340f, smallPaint)
    }

    companion object {
        const val MAIN_W = 1600
        const val MAIN_H = 900
        const val BAR_W = 1600
        const val BAR_H = 380

        val SUGGESTED_EXTENSIONS = listOf(
            "ublock-origin" to "uBlock Origin (ad blocker)",
            "darkreader" to "Dark Reader",
            "sponsorblock" to "SponsorBlock (YouTube)",
            "return-youtube-dislikes" to "Return YouTube Dislike"
        )

        val ENGLISH_ROWS = listOf(
            "1 2 3 4 5 6 7 8 9 0",
            "q w e r t y u i o p",
            "a s d f g h j k l",
            "z x c v b n m . / :",
            "- _ ? = & % @ # +"
        )

        val BANGLA_ROWS = listOf(
            "অ আ ই ঈ উ ঊ ঋ এ ঐ ও ঔ",
            "ক খ গ ঘ ঙ চ ছ জ ঝ ঞ",
            "ট ঠ ড ঢ ণ ত থ দ ধ ন",
            "প ফ ব ভ ম য র ল শ ষ",
            "স হ া ি ী ু ূ ে ো ্",
            "ং ঃ ঁ ড় ঢ় য় ৃ ৈ ৌ ।"
        )
    }
}
