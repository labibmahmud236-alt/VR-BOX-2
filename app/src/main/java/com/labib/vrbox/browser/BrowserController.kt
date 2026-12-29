package com.labib.vrbox.browser

import android.content.Context
import android.graphics.SurfaceTexture
import android.os.SystemClock
import android.util.Log
import android.view.KeyEvent
import android.view.MotionEvent
import android.view.Surface
import android.view.inputmethod.BaseInputConnection
import android.view.inputmethod.EditorInfo
import androidx.annotation.UiThread
import org.json.JSONArray
import org.json.JSONObject
import org.mozilla.geckoview.AllowOrDeny
import org.mozilla.geckoview.GeckoDisplay
import org.mozilla.geckoview.GeckoResult
import org.mozilla.geckoview.GeckoRuntime
import org.mozilla.geckoview.GeckoSession
import org.mozilla.geckoview.WebExtension
import org.mozilla.geckoview.WebExtensionController

data class Bookmark(val title: String, val url: String)
data class HistoryEntry(val title: String, val url: String, val atMs: Long)
data class ExtensionInfo(
    val id: String, val name: String, val version: String,
    val enabled: Boolean, val description: String?
)

class BrowserTab(val session: GeckoSession) {
    var title: String = "New Tab"
    var url: String = "about:blank"
    var canGoBack: Boolean = false
    var canGoForward: Boolean = false
    var loading: Boolean = false
    var progress: Int = 0
    var display: GeckoDisplay? = null
}

/**
 * GeckoView browser rendered into the VR screen texture.
 *
 * One GeckoSession per tab; the active tab owns the GeckoDisplay bound to
 * the renderer's SurfaceTexture. Hand-cursor pinch/drag is forwarded as
 * touch events in browser-viewport pixels; the in-VR keyboard sends
 * KeyEvents (English) and InputConnection.commitText (Bangla/voice).
 *
 * YouTube is opened as the normal website — no downloading, no ToS tricks,
 * no user-agent spoofing. Google sign-in inside an embedded GeckoView may
 * be blocked by Google ("browser not secure"); that is reported honestly
 * in the README and must be tested on a real device.
 */
class BrowserController(private val context: Context) {
    private val prefs = context.getSharedPreferences("vrbox_browser", Context.MODE_PRIVATE)
    private var runtime: GeckoRuntime? = null
    private var surfaceTexture: SurfaceTexture? = null
    private var surface: Surface? = null

    val tabs = ArrayList<BrowserTab>()
    var activeIndex: Int = -1
        private set
    val activeTab: BrowserTab? get() = tabs.getOrNull(activeIndex)

    var onStateChanged: (() -> Unit)? = null
    var onFullscreen: ((Boolean) -> Unit)? = null
    var onTextFieldFocus: ((Boolean) -> Unit)? = null
    var onPrompt: ((String) -> Unit)? = null

    @UiThread
    private fun ensureRuntime(): GeckoRuntime {
        runtime?.let { return it }
        val rt = GeckoRuntime.create(context)
        runtime = rt
        // Extension install prompts: user initiates installs from the VR UI,
        // so allow after showing what is being installed.
        try {
            rt.webExtensionController.setPromptDelegate(
                object : WebExtensionController.PromptDelegate {
                    override fun onInstallPrompt(
                        extension: WebExtension,
                        permissions: Array<out String>,
                        origins: Array<out String>
                    ): GeckoResult<AllowOrDeny> {
                        onPrompt?.invoke("Extension install: ${extension.metaData.name}")
                        return GeckoResult.fromValue(AllowOrDeny.ALLOW)
                    }

                    override fun onUpdatePrompt(
                        extension: WebExtension,
                        newExtension: WebExtension,
                        newPermissions: Array<out String>,
                        newOrigins: Array<out String>
                    ): GeckoResult<AllowOrDeny> =
                        GeckoResult.fromValue(AllowOrDeny.ALLOW)
                }
            )
        } catch (e: Exception) {
            Log.w(TAG, "Extension prompt delegate signature mismatch", e)
        }
        return rt
    }

    fun attachSurfaceTexture(st: SurfaceTexture) {
        surfaceTexture = st
        surface?.release()
        surface = Surface(st)
        activeTab?.let { bindDisplay(it) }
    }

    private fun bindDisplay(tab: BrowserTab) {
        val surf = surface ?: return
        releaseDisplay(tab)
        val display = tab.session.acquireDisplay()
        tab.display = display
        display.surfaceChanged(
            GeckoDisplay.SurfaceInfo.Builder(surf)
                .size(VIEWPORT_W, VIEWPORT_H)
                .build()
        )
        tab.session.setActive(true)
        tab.session.setFocused(true)
    }

    private fun releaseDisplay(tab: BrowserTab) {
        tab.display?.let { d ->
            try { d.surfaceDestroyed() } catch (_: Exception) {}
            try { tab.session.releaseDisplay(d) } catch (_: Exception) {}
        }
        tab.display = null
    }

    @UiThread
    fun newTab(url: String = HOME_URL): BrowserTab {
        val rt = ensureRuntime()
        val session = GeckoSession()
        val tab = BrowserTab(session)
        wireDelegates(tab)
        session.open(rt)
        tabs += tab
        switchTo(tabs.lastIndex)
        if (url.isNotBlank()) session.loadUri(url)
        return tab
    }

    fun switchTo(index: Int) {
        if (index !in tabs.indices) return
        activeTab?.let { old ->
            if (old !== tabs[index]) {
                releaseDisplay(old)
                old.session.setActive(false)
                old.session.setFocused(false)
            }
        }
        activeIndex = index
        bindDisplay(tabs[index])
        onStateChanged?.invoke()
    }

    fun closeTab(index: Int) {
        if (index !in tabs.indices) return
        val tab = tabs.removeAt(index)
        releaseDisplay(tab)
        try { tab.session.close() } catch (_: Exception) {}
        if (tabs.isEmpty()) {
            activeIndex = -1
            newTab()
            return
        }
        activeIndex = index.coerceAtMost(tabs.lastIndex)
        bindDisplay(tabs[activeIndex])
        onStateChanged?.invoke()
    }

    fun ensureTab(url: String = HOME_URL) {
        if (tabs.isEmpty()) newTab(url) else if (url != HOME_URL) load(url)
    }

    fun load(url: String) {
        val tab = activeTab ?: run { newTab(url); return }
        tab.session.loadUri(normalizeUrl(url))
    }

    fun openYouTube() = load("https://www.youtube.com")
    fun search(query: String) =
        load("https://www.google.com/search?q=" + android.net.Uri.encode(query))

    fun goBack() { activeTab?.session?.goBack() }
    fun goForward() { activeTab?.session?.goForward() }
    fun reload() { activeTab?.session?.reload() }
    fun stopLoading() { activeTab?.session?.stop() }

    // ---------- input forwarding (browser viewport pixels) ----------
    private var touchDownTime = 0L

    fun touchDown(xPx: Float, yPx: Float) {
        touchDownTime = SystemClock.uptimeMillis()
        sendTouch(MotionEvent.ACTION_DOWN, xPx, yPx)
    }

    fun touchMove(xPx: Float, yPx: Float) = sendTouch(MotionEvent.ACTION_MOVE, xPx, yPx)
    fun touchUp(xPx: Float, yPx: Float) = sendTouch(MotionEvent.ACTION_UP, xPx, yPx)

    private fun sendTouch(action: Int, xPx: Float, yPx: Float) {
        val session = activeTab?.session ?: return
        val ev = MotionEvent.obtain(
            touchDownTime, SystemClock.uptimeMillis(), action,
            xPx.coerceIn(0f, VIEWPORT_W.toFloat()),
            yPx.coerceIn(0f, VIEWPORT_H.toFloat()), 0
        )
        try { session.panZoomController.onTouchEvent(ev) } catch (e: Exception) {
            Log.w(TAG, "touch forward failed", e)
        }
        ev.recycle()
    }

    /** Hover move (mouse) so pages see cursor position without a pinch. */
    fun hover(xPx: Float, yPx: Float) {
        val session = activeTab?.session ?: return
        val ev = MotionEvent.obtain(
            SystemClock.uptimeMillis(), SystemClock.uptimeMillis(),
            MotionEvent.ACTION_HOVER_MOVE,
            xPx.coerceIn(0f, VIEWPORT_W.toFloat()),
            yPx.coerceIn(0f, VIEWPORT_H.toFloat()), 0
        )
        try { session.panZoomController.onMouseEvent(ev) } catch (_: Exception) {}
        ev.recycle()
    }

    // ---------- text input from the in-VR keyboard ----------
    fun sendKey(keyCode: Int, unicodeChar: Int = 0) {
        val session = activeTab?.session ?: return
        val now = SystemClock.uptimeMillis()
        val down = KeyEvent(now, now, KeyEvent.ACTION_DOWN, keyCode, 0, 0, 0, unicodeChar)
        val up = KeyEvent(now, now, KeyEvent.ACTION_UP, keyCode, 0, 0, 0, unicodeChar)
        try {
            session.textInput.onKeyDown(keyCode, down)
            session.textInput.onKeyUp(keyCode, up)
        } catch (e: Exception) { Log.w(TAG, "key forward failed", e) }
    }

    /** Commit arbitrary text (Bangla keyboard, voice input). */
    fun commitText(text: String) {
        val session = activeTab?.session ?: return
        try {
            val editorInfo = EditorInfo()
            val ic = session.textInput.onCreateInputConnection(editorInfo)
            if (ic != null) {
                ic.commitText(text, 1)
            } else {
                // Fallback: send as key events where possible.
                for (ch in text) sendKey(KeyEvent.KEYCODE_UNKNOWN, ch.code)
            }
        } catch (e: Exception) {
            Log.w(TAG, "commitText failed", e)
        }
    }

    fun backspace() = sendKey(KeyEvent.KEYCODE_DEL)
    fun enter() = sendKey(KeyEvent.KEYCODE_ENTER)

    // ---------- bookmarks & history ----------
    fun bookmarks(): List<Bookmark> {
        val raw = prefs.getString("bookmarks", "[]") ?: "[]"
        val arr = JSONArray(raw)
        return List(arr.length()) { i ->
            val o = arr.getJSONObject(i)
            Bookmark(o.optString("t"), o.optString("u"))
        }
    }

    fun toggleBookmark() {
        val tab = activeTab ?: return
        val list = bookmarks().toMutableList()
        val existing = list.indexOfFirst { it.url == tab.url }
        if (existing >= 0) list.removeAt(existing)
        else list.add(0, Bookmark(tab.title, tab.url))
        val arr = JSONArray()
        list.forEach { arr.put(JSONObject().put("t", it.title).put("u", it.url)) }
        prefs.edit().putString("bookmarks", arr.toString()).apply()
        onStateChanged?.invoke()
    }

    fun isBookmarked(url: String): Boolean = bookmarks().any { it.url == url }

    fun history(): List<HistoryEntry> {
        val raw = prefs.getString("history", "[]") ?: "[]"
        val arr = JSONArray(raw)
        return List(arr.length()) { i ->
            val o = arr.getJSONObject(i)
            HistoryEntry(o.optString("t"), o.optString("u"), o.optLong("at"))
        }
    }

    private fun recordHistory(title: String, url: String) {
        if (!url.startsWith("http")) return
        val list = history().toMutableList()
        list.removeAll { it.url == url }
        list.add(0, HistoryEntry(title.ifBlank { url }, url, System.currentTimeMillis()))
        val arr = JSONArray()
        list.take(200).forEach {
            arr.put(JSONObject().put("t", it.title).put("u", it.url).put("at", it.atMs))
        }
        prefs.edit().putString("history", arr.toString()).apply()
    }

    fun clearHistory() {
        prefs.edit().remove("history").apply()
        onStateChanged?.invoke()
    }

    // ---------- extensions ----------
    @UiThread
    fun listExtensions(callback: (List<ExtensionInfo>) -> Unit) {
        val rt = ensureRuntime()
        rt.webExtensionController.list().accept(
            { list ->
                callback(list?.map {
                    ExtensionInfo(
                        it.id, it.metaData.name ?: it.id,
                        it.metaData.version ?: "",
                        it.metaData.enabled,
                        it.metaData.description
                    )
                } ?: emptyList())
            },
            { e -> Log.w(TAG, "list extensions failed", e); callback(emptyList()) }
        )
    }

    /** Install a Mozilla-signed .xpi from a URL (e.g. addons.mozilla.org). */
    @UiThread
    fun installExtension(xpiUrl: String, callback: (Boolean, String) -> Unit) {
        val rt = ensureRuntime()
        rt.webExtensionController.install(xpiUrl).accept(
            { ext -> callback(true, "Installed: ${ext?.metaData?.name ?: xpiUrl}") },
            { e -> callback(false, "Install failed: ${e?.message}") }
        )
    }

    @UiThread
    fun setExtensionEnabled(id: String, enabled: Boolean, callback: () -> Unit) {
        val ctrl = ensureRuntime().webExtensionController
        ctrl.list().accept({ list ->
            val ext = list?.firstOrNull { it.id == id }
            if (ext == null) { callback(); return@accept }
            val result = if (enabled)
                ctrl.enable(ext, WebExtensionController.EnableSource.USER)
            else
                ctrl.disable(ext, WebExtensionController.EnableSource.USER)
            result.accept({ callback() }, { callback() })
        }, { callback() })
    }

    @UiThread
    fun uninstallExtension(id: String, callback: () -> Unit) {
        val ctrl = ensureRuntime().webExtensionController
        ctrl.list().accept({ list ->
            val ext = list?.firstOrNull { it.id == id }
            if (ext == null) { callback(); return@accept }
            ctrl.uninstall(ext).accept({ callback() }, { callback() })
        }, { callback() })
    }

    // ---------- delegates ----------
    private fun wireDelegates(tab: BrowserTab) {
        val session = tab.session
        session.navigationDelegate = object : GeckoSession.NavigationDelegate {
            override fun onLocationChange(
                session: GeckoSession, url: String?,
                perms: MutableList<GeckoSession.PermissionDelegate.ContentPermission>,
                hasUserGesture: Boolean
            ) {
                tab.url = url ?: tab.url
                recordHistory(tab.title, tab.url)
                onStateChanged?.invoke()
            }

            override fun onCanGoBack(session: GeckoSession, canGoBack: Boolean) {
                tab.canGoBack = canGoBack; onStateChanged?.invoke()
            }

            override fun onCanGoForward(session: GeckoSession, canGoForward: Boolean) {
                tab.canGoForward = canGoForward; onStateChanged?.invoke()
            }

            override fun onNewSession(session: GeckoSession, uri: String): GeckoResult<GeckoSession>? {
                val newTab = newTab(uri)
                return GeckoResult.fromValue(newTab.session)
            }
        }
        session.progressDelegate = object : GeckoSession.ProgressDelegate {
            override fun onPageStart(session: GeckoSession, url: String) {
                tab.loading = true; tab.progress = 0; onStateChanged?.invoke()
            }

            override fun onPageStop(session: GeckoSession, success: Boolean) {
                tab.loading = false; tab.progress = 100; onStateChanged?.invoke()
            }

            override fun onProgressChange(session: GeckoSession, progress: Int) {
                tab.progress = progress; onStateChanged?.invoke()
            }
        }
        session.contentDelegate = object : GeckoSession.ContentDelegate {
            override fun onTitleChange(session: GeckoSession, title: String?) {
                tab.title = title ?: tab.url
                recordHistory(tab.title, tab.url)
                onStateChanged?.invoke()
            }

            override fun onFullScreen(session: GeckoSession, fullScreen: Boolean) {
                onFullscreen?.invoke(fullScreen)
            }

            override fun onCrash(session: GeckoSession) {
                onPrompt?.invoke("Browser tab crashed — reopening")
            }
        }
        session.permissionDelegate = object : GeckoSession.PermissionDelegate {
            override fun onAndroidPermissionsRequest(
                session: GeckoSession, permissions: Array<out String>?,
                callback: GeckoSession.PermissionDelegate.Callback
            ) {
                // Deny by default inside VR; the 2D setup screen owns permissions.
                callback.reject()
            }

            override fun onContentPermissionRequest(
                session: GeckoSession,
                perm: GeckoSession.PermissionDelegate.ContentPermission
            ): GeckoResult<Int>? {
                // Deny camera/mic/location from web pages by default.
                return GeckoResult.fromValue(
                    GeckoSession.PermissionDelegate.ContentPermission.VALUE_DENY)
            }
        }
        session.promptDelegate = object : GeckoSession.PromptDelegate {
            override fun onAlertPrompt(
                session: GeckoSession, prompt: GeckoSession.PromptDelegate.AlertPrompt
            ): GeckoResult<GeckoSession.PromptDelegate.PromptResponse>? {
                onPrompt?.invoke(prompt.message ?: "")
                return GeckoResult.fromValue(prompt.dismiss())
            }

            override fun onButtonPrompt(
                session: GeckoSession, prompt: GeckoSession.PromptDelegate.ButtonPrompt
            ): GeckoResult<GeckoSession.PromptDelegate.PromptResponse>? {
                onPrompt?.invoke(prompt.message ?: "")
                return GeckoResult.fromValue(prompt.confirm(
                    GeckoSession.PromptDelegate.ButtonPrompt.Type.POSITIVE))
            }
        }
        try {
            session.textInput.setDelegate(object : GeckoSession.TextInputDelegate {
                override fun showSoftInput(session: GeckoSession) {
                    onTextFieldFocus?.invoke(true)
                }

                override fun hideSoftInput(session: GeckoSession) {
                    onTextFieldFocus?.invoke(false)
                }
            })
        } catch (e: Exception) {
            Log.w(TAG, "TextInputDelegate unavailable", e)
        }
    }

    fun release() {
        tabs.forEach { releaseDisplay(it); try { it.session.close() } catch (_: Exception) {} }
        tabs.clear()
        surface?.release()
        // GeckoRuntime is process-wide; leave it alive for re-entry.
    }

    companion object {
        private const val TAG = "BrowserController"
        const val VIEWPORT_W = 1280
        const val VIEWPORT_H = 720
        const val HOME_URL = "https://www.google.com"

        fun normalizeUrl(input: String): String {
            val t = input.trim()
            if (t.isEmpty()) return HOME_URL
            if (t.startsWith("http://") || t.startsWith("https://") ||
                t.startsWith("about:")) return t
            val looksLikeDomain = t.contains('.') && !t.contains(' ')
            return if (looksLikeDomain) "https://$t"
            else "https://www.google.com/search?q=" + android.net.Uri.encode(t)
        }
    }
}
