package com.labib.vrbox

import android.Manifest
import android.content.Intent
import android.content.pm.PackageManager
import android.graphics.Color
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.os.Environment
import android.provider.Settings
import android.view.Gravity
import android.widget.Button
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import android.widget.Toast
import androidx.appcompat.app.AppCompatActivity
import androidx.core.app.ActivityCompat
import androidx.core.content.ContextCompat
import com.labib.vrbox.update.UpdateInfo
import com.labib.vrbox.update.UpdateManager
import java.util.concurrent.Executors

/**
 * Normal 2D setup screen. All system permission dialogs happen HERE,
 * before the phone goes into the VR box, so nothing pops up inside VR.
 */
class MainActivity : AppCompatActivity() {

    private lateinit var statusText: TextView

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        val root = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(48, 48, 48, 48)
            setBackgroundColor(Color.rgb(11, 14, 20))
        }
        fun title(text: String, size: Float, color: Int = Color.WHITE) = TextView(this).apply {
            this.text = text; textSize = size; setTextColor(color)
            setPadding(0, 18, 0, 10)
        }
        fun body(text: String) = TextView(this).apply {
            this.text = text; textSize = 16f; setTextColor(Color.rgb(200, 210, 225))
            setPadding(0, 6, 0, 6)
        }
        fun actionButton(text: String, onClick: () -> Unit) = Button(this).apply {
            this.text = text; textSize = 18f
            setPadding(24, 28, 24, 28)
            setOnClickListener { onClick() }
            layoutParams = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT,
                LinearLayout.LayoutParams.WRAP_CONTENT
            ).apply { setMargins(0, 14, 0, 14) }
        }

        root.addView(title("VR Box Player", 34f, Color.rgb(245, 197, 24)))
        root.addView(body(
            "ফোনটি VR বক্সে (Cardboard ধরনের) ঢুকিয়ে হাতের ইশারায় চালানোর অ্যাপ। " +
            "লোকাল ভিডিও, YouTube, ব্রাউজার (extension সহ) — সবই ভাসমান বড় স্ক্রিনে, " +
            "চারপাশে 360° দৃশ্য।"
        ))
        root.addView(title("⚠️ জরুরি: ক্যামেরার জন্য খোলা জায়গা", 20f, Color.rgb(255, 170, 60)))
        root.addView(body(
            "হাতের ইশারা পেছনের (rear) ক্যামেরা দিয়ে দেখা হয়। আপনার VR বক্সে পেছনের " +
            "ক্যামেরার সামনে খোলা জায়গা/ছিদ্র থাকতে হবে, নাহলে হাত দেখা যাবে না। " +
            "বক্সের সামনে হাত রেখে আঙুল নাড়ালেই cursor নড়বে।\n\n" +
            "• আঙুলের ডগা = cursor\n" +
            "• বুড়ো আঙুল + তর্জনী pinch = click\n" +
            "• Pinch ধরে টানা = scroll / drag\n" +
            "• খোলা হাত ১ সেকেন্ড = menu দেখান/লুকান\n" +
            "• বামে/ডানে swipe = back / forward\n" +
            "• \"V\" চিহ্ন ১ সেকেন্ড = view recenter\n" +
            "• হাত না পেলে gaze cursor: বোতামের দিকে ২ সেকেন্ড তাকিয়ে থাকুন\n\n" +
            "🖱 Bluetooth mouse: ফোনের Bluetooth settings থেকে mouse pair করে " +
            "VR-এ ঢুকলেই mouse দিয়ে cursor/click/scroll চলবে " +
            "(right click = back, middle click = recenter)।\n" +
            "🖥 Customize: Home স্ক্রিন থেকে scene বদল, screen বড়/ছোট, dual screen " +
            "(পাশে দ্বিতীয় screen) চালু করা যায়। Screen সরাতে উপরের ধার, " +
            "আকার বদলাতে নিচের-ডান কোণ pinch/mouse ধরে টানুন।"
        ))
        root.addView(title("ধাপ ১: Permission দিন (একবারই)", 20f))
        statusText = body("")
        root.addView(statusText)
        root.addView(actionButton("📷 ক্যামেরা + মাইক + ভিডিও permission দিন") {
            requestCorePermissions()
        })
        root.addView(actionButton("🗂 সব ফাইলের access দিন (Downloads + delete-এর জন্য)") {
            requestAllFiles()
        })
        root.addView(body(
            "সব ফাইলের access দিলে VR-এর ভেতরে কোনো system dialog আসবে না — " +
            "Downloads-এর সব ভিডিও দেখা যাবে এবং delete-ও সরাসরি হবে। " +
            "না দিলেও অ্যাপ চলবে, শুধু MediaStore-এ থাকা ভিডিও দেখাবে।"
        ))
        root.addView(title("ধাপ ২: VR-এ ঢুকুন", 20f))
        root.addView(actionButton("🥽 VR শুরু করুন") {
            if (!hasPermission(Manifest.permission.CAMERA)) {
                Toast.makeText(this,
                    "ক্যামেরা permission ছাড়া হাতের ইশারা চলবে না — শুধু gaze cursor চলবে।",
                    Toast.LENGTH_LONG).show()
            }
            startActivity(Intent(this, VrActivity::class.java))
        })
        root.addView(body(
            "ফোনটি landscape করে VR বক্সে ঢোকান। স্ক্রিনে দুই চোখের জন্য আলাদা ছবি " +
            "(side-by-side) দেখাবে, lens distortion correction সহ।"
        ))
        root.addView(title("ধাপ ৩: Update", 20f))
        root.addView(body(
            "বর্তমান version: ${BuildConfig.VERSION_NAME}। নতুন version এলে অ্যাপ খুললেই " +
            "এখানে update window আসবে — GitHub থেকে আলাদা করে download করতে হবে না।"
        ))
        root.addView(actionButton("🔄 Update আছে কিনা দেখুন") {
            checkForUpdate(manual = true)
        })
        val scroll = ScrollView(this).apply { addView(root) }
        scroll.setBackgroundColor(Color.rgb(11, 14, 20))
        setContentView(scroll)
        refreshStatus()
        // Automatic update check on every app open.
        checkForUpdate(manual = false)
    }

    private val updateExecutor = Executors.newSingleThreadExecutor()
    private var updateDialogShown = false

    private fun checkForUpdate(manual: Boolean) {
        if (manual) {
            Toast.makeText(this, "Update খুঁজছি…", Toast.LENGTH_SHORT).show()
        }
        updateExecutor.execute {
            val info = UpdateManager.checkForUpdate()
            runOnUiThread {
                if (isFinishing || isDestroyed) return@runOnUiThread
                when {
                    info != null && !updateDialogShown -> showUpdateDialog(info)
                    manual -> Toast.makeText(
                        this,
                        "আপনি সর্বশেষ version (${BuildConfig.VERSION_NAME}) ব্যবহার করছেন ✅",
                        Toast.LENGTH_LONG
                    ).show()
                }
            }
        }
    }

    private fun showUpdateDialog(info: UpdateInfo) {
        updateDialogShown = true
        val sizeMb = if (info.apkSizeBytes > 0)
            " (${info.apkSizeBytes / (1024 * 1024)} MB)" else ""
        androidx.appcompat.app.AlertDialog.Builder(this)
            .setTitle("🎉 নতুন update: v${info.versionName}")
            .setMessage(
                "বর্তমান: v${BuildConfig.VERSION_NAME} → নতুন: v${info.versionName}$sizeMb\n\n" +
                    info.releaseNotes.take(600)
            )
            .setPositiveButton("⬇ Update করুন") { _, _ -> startUpdateDownload(info) }
            .setNegativeButton("পরে") { _, _ -> updateDialogShown = false }
            .setCancelable(true)
            .show()
    }

    private fun startUpdateDownload(info: UpdateInfo) {
        if (!UpdateManager.canInstall(this)) {
            Toast.makeText(
                this,
                "প্রথমবার Android-এর অনুমতি লাগবে: 'Allow from this source' চালু করে ফিরে আসুন, তারপর আবার Update চাপুন।",
                Toast.LENGTH_LONG
            ).show()
            UpdateManager.requestInstallPermission(this)
            updateDialogShown = false
            return
        }
        val progressText = TextView(this).apply {
            text = "Download হচ্ছে… 0%"
            textSize = 18f
            setPadding(64, 48, 64, 48)
        }
        val dialog = androidx.appcompat.app.AlertDialog.Builder(this)
            .setTitle("v${info.versionName} download হচ্ছে")
            .setView(progressText)
            .setCancelable(false)
            .show()
        updateExecutor.execute {
            val apk = UpdateManager.downloadUpdate(this, info) { percent ->
                runOnUiThread { progressText.text = "Download হচ্ছে… $percent%" }
            }
            runOnUiThread {
                dialog.dismiss()
                updateDialogShown = false
                if (apk != null) {
                    Toast.makeText(
                        this, "Download শেষ — এখন Install চাপুন", Toast.LENGTH_LONG
                    ).show()
                    UpdateManager.installApk(this, apk)
                } else {
                    Toast.makeText(
                        this,
                        "Download হয়নি — internet দেখে আবার চেষ্টা করুন",
                        Toast.LENGTH_LONG
                    ).show()
                }
            }
        }
    }

    override fun onResume() {
        super.onResume()
        refreshStatus()
    }

    private fun hasPermission(p: String): Boolean =
        ContextCompat.checkSelfPermission(this, p) == PackageManager.PERMISSION_GRANTED

    private fun refreshStatus() {
        if (!::statusText.isInitialized) return
        fun mark(ok: Boolean) = if (ok) "✅" else "❌"
        val videoPerm = if (Build.VERSION.SDK_INT >= 33)
            hasPermission(Manifest.permission.READ_MEDIA_VIDEO)
        else hasPermission(Manifest.permission.READ_EXTERNAL_STORAGE)
        val allFiles = Build.VERSION.SDK_INT < 30 || Environment.isExternalStorageManager()
        statusText.text =
            "${mark(hasPermission(Manifest.permission.CAMERA))} ক্যামেরা (হাতের ইশারা)\n" +
            "${mark(hasPermission(Manifest.permission.RECORD_AUDIO))} মাইক (voice typing)\n" +
            "${mark(videoPerm)} ভিডিও ফাইল পড়া\n" +
            "${mark(allFiles)} সব ফাইলের access (Downloads/delete)"
        statusText.gravity = Gravity.START
    }

    private fun requestCorePermissions() {
        val perms = mutableListOf(
            Manifest.permission.CAMERA,
            Manifest.permission.RECORD_AUDIO
        )
        if (Build.VERSION.SDK_INT >= 33) perms += Manifest.permission.READ_MEDIA_VIDEO
        else perms += Manifest.permission.READ_EXTERNAL_STORAGE
        ActivityCompat.requestPermissions(this, perms.toTypedArray(), 1001)
    }

    private fun requestAllFiles() {
        if (Build.VERSION.SDK_INT >= 30 && !Environment.isExternalStorageManager()) {
            try {
                val intent = Intent(
                    Settings.ACTION_MANAGE_APP_ALL_FILES_ACCESS_PERMISSION,
                    Uri.parse("package:$packageName")
                )
                startActivity(intent)
            } catch (_: Exception) {
                startActivity(Intent(Settings.ACTION_MANAGE_ALL_FILES_ACCESS_PERMISSION))
            }
        } else {
            Toast.makeText(this, "সব ফাইলের access ইতিমধ্যে দেওয়া আছে ✅",
                Toast.LENGTH_SHORT).show()
        }
    }

    override fun onRequestPermissionsResult(
        requestCode: Int, permissions: Array<out String>, grantResults: IntArray
    ) {
        super.onRequestPermissionsResult(requestCode, permissions, grantResults)
        refreshStatus()
    }
}
