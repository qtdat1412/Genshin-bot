package com.genshin.bot

import android.accessibilityservice.AccessibilityServiceInfo
import android.content.Intent
import android.content.res.ColorStateList
import android.graphics.Color
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.provider.Settings
import android.view.Gravity
import android.view.View
import android.view.accessibility.AccessibilityManager
import android.widget.Button
import android.widget.FrameLayout
import android.widget.LinearLayout
import android.widget.ProgressBar
import android.widget.RadioButton
import android.widget.RadioGroup
import android.widget.ScrollView
import android.widget.TextView
import androidx.activity.result.contract.ActivityResultContracts
import androidx.appcompat.app.AppCompatActivity
import org.json.JSONArray
import org.json.JSONObject

class MainActivity : AppCompatActivity() {

    private lateinit var statusText: TextView
    private lateinit var assetsSummaryText: TextView
    private lateinit var modeGroup: RadioGroup

    private var pickingForTree = false
    private var woodCatalogCount = 0
    private var materialCatalogCount = 0
    private val uiHandler = Handler(Looper.getMainLooper())

    private val pickImageLauncher = registerForActivityResult(
        ActivityResultContracts.OpenDocument()
    ) { uri: Uri? ->
        if (uri == null) return@registerForActivityResult
        try {
            contentResolver.takePersistableUriPermission(
                uri,
                Intent.FLAG_GRANT_READ_URI_PERMISSION
            )
        } catch (_: SecurityException) {
        }

        val key = if (pickingForTree) KEY_TREE_IMAGES else KEY_MATERIAL_IMAGES
        val prefs = getSharedPreferences(PREFS_ASSETS, MODE_PRIVATE)
        val current = prefs.getStringSet(key, emptySet())?.toMutableSet() ?: mutableSetOf()
        current.add(uri.toString())
        prefs.edit().putStringSet(key, current).apply()
        refreshAssetsSummary()
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)

        woodCatalogCount = countCatalogItems(listOf("7.3.wood_catalog.json", "wood_catalog.json"))
        materialCatalogCount = countCatalogItems(listOf("7.4.materials_catalog.json", "materials_catalog.json"))

        val density = resources.displayMetrics.density
        val rootFrame = FrameLayout(this).apply {
            setBackgroundColor(Color.parseColor("#0B1120"))
        }

        // === MÀN HÌNH CHÍNH ===
        val scrollView = ScrollView(this).apply {
            isFillViewport = true
            layoutParams = FrameLayout.LayoutParams(
                FrameLayout.LayoutParams.MATCH_PARENT,
                FrameLayout.LayoutParams.MATCH_PARENT
            )
        }

        val content = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(48, 64, 48, 64)
        }

        val title = TextView(this).apply {
            text = "GenshinBot (Beta)"
            textSize = 22f
            setTypeface(null, Typeface.BOLD)
            setTextColor(Color.WHITE)
        }
        content.addView(title)

        statusText = TextView(this).apply {
            textSize = 14f
            setTextColor(Color.parseColor("#D1D5DB"))
            setPadding(0, 16, 0, 20)
        }
        content.addView(statusText)

        content.addView(Button(this).apply {
            text = "1. Cấp quyền Overlay (Hiển thị nổi)"
            setOnClickListener {
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.M) {
                    startActivity(
                        Intent(Settings.ACTION_MANAGE_OVERLAY_PERMISSION, Uri.parse("package:$packageName"))
                    )
                }
            }
        })

        content.addView(Button(this).apply {
            text = "2. Mở cài đặt Trợ năng (Accessibility)"
            setOnClickListener {
                startActivity(Intent(Settings.ACTION_ACCESSIBILITY_SETTINGS))
            }
        })

        content.addView(Button(this).apply {
            text = "+ Thêm ảnh nguyên liệu"
            setOnClickListener {
                pickingForTree = false
                pickImageLauncher.launch(arrayOf("image/*"))
            }
        })

        content.addView(Button(this).apply {
            text = "+ Thêm ảnh cây (chặt gỗ)"
            setOnClickListener {
                pickingForTree = true
                pickImageLauncher.launch(arrayOf("image/*"))
            }
        })

        content.addView(Button(this).apply {
            text = "Xóa danh sách ảnh đã chọn"
            setOnClickListener {
                getSharedPreferences(PREFS_ASSETS, MODE_PRIVATE)
                    .edit()
                    .remove(KEY_MATERIAL_IMAGES)
                    .remove(KEY_TREE_IMAGES)
                    .apply()
                refreshAssetsSummary()
                statusText.text = "Đã xóa danh sách ảnh đã lưu."
            }
        })

        assetsSummaryText = TextView(this).apply {
            textSize = 13f
            setTextColor(Color.parseColor("#9CA3AF"))
            setPadding(0, 10, 0, 18)
        }
        content.addView(assetsSummaryText)

        modeGroup = RadioGroup(this).apply { setPadding(0, 8, 0, 24) }
        MacroMode.entries.forEachIndexed { idx, mode ->
            modeGroup.addView(RadioButton(this).apply {
                id = idx + 1
                text = "[${mode.section.title}] ${mode.label}"
                tag = mode
                setTextColor(Color.WHITE)
            })
        }
        if (MacroMode.entries.isNotEmpty()) modeGroup.check(1)
        content.addView(modeGroup)

        content.addView(Button(this).apply {
            text = "3. Bật bong bóng nổi"
            gravity = Gravity.CENTER
            setOnClickListener {
                if (!hasOverlayPermission()) {
                    statusText.text = "Thiếu quyền Overlay — hãy bấm bước 1 trước."
                    return@setOnClickListener
                }
                if (!isAccessibilityEnabled()) {
                    statusText.text = "Chưa bật Trợ năng — hãy bấm bước 2 trước."
                    return@setOnClickListener
                }
                val checked = findViewById<RadioButton>(modeGroup.checkedRadioButtonId)
                val selectedMode = (checked?.tag as? MacroMode) ?: MacroMode.DIALOG_SKIP
                val intent = Intent(this@MainActivity, FloatingOverlayService::class.java).apply {
                    putExtra(FloatingOverlayService.EXTRA_MODE, selectedMode.name)
                }
                startService(intent)
                statusText.text = "Đã bật bong bóng nổi (${selectedMode.label}). Vào game để kéo và chạm mở menu."
            }
        })

        scrollView.addView(content)
        rootFrame.addView(scrollView)

        // === THẺ LOADER LÚC MỞ APP ===
        val loaderOverlay = buildLoaderOverlay(density)
        rootFrame.addView(loaderOverlay)

        setContentView(rootFrame)
    }

    private fun buildLoaderOverlay(density: Float): FrameLayout {
        val overlay = FrameLayout(this).apply {
            setBackgroundColor(Color.parseColor("#E6060913"))
            layoutParams = FrameLayout.LayoutParams(
                FrameLayout.LayoutParams.MATCH_PARENT,
                FrameLayout.LayoutParams.MATCH_PARENT
            )
            isClickable = true
        }

        val card = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            gravity = Gravity.CENTER_HORIZONTAL
            setPadding((24 * density).toInt(), (24 * density).toInt(), (24 * density).toInt(), (22 * density).toInt())
            background = GradientDrawable().apply {
                cornerRadius = 18 * density
                setColor(Color.parseColor("#0B0F19"))
                setStroke((1 * density).toInt(), Color.parseColor("#1E293B"))
            }
            layoutParams = FrameLayout.LayoutParams(
                (300 * density).toInt(),
                FrameLayout.LayoutParams.WRAP_CONTENT,
                Gravity.CENTER
            )
        }

        val loaderTitle = TextView(this).apply {
            text = "GenshinBot Loader"
            textSize = 20f
            setTypeface(null, Typeface.BOLD)
            setTextColor(Color.WHITE)
        }
        card.addView(loaderTitle)

        val loaderSub = TextView(this).apply {
            text = "Khởi tạo hệ thống"
            textSize = 13.5f
            setTextColor(Color.parseColor("#94A3B8"))
            setPadding(0, (4 * density).toInt(), 0, (10 * density).toInt())
        }
        card.addView(loaderSub)

        // Thanh gạch gradient xanh dương -> tím
        val accentLine = View(this).apply {
            background = GradientDrawable(
                GradientDrawable.Orientation.LEFT_RIGHT,
                intArrayOf(Color.parseColor("#60A5FA"), Color.parseColor("#A855F7"))
            ).apply { cornerRadius = 4 * density }
            layoutParams = LinearLayout.LayoutParams((72 * density).toInt(), (3 * density).toInt()).apply {
                bottomMargin = (18 * density).toInt()
            }
        }
        card.addView(accentLine)

        // Vòng xoay loading
        val spinner = ProgressBar(this).apply {
            indeterminateTintList = ColorStateList.valueOf(Color.parseColor("#818CF8"))
            layoutParams = LinearLayout.LayoutParams((44 * density).toInt(), (44 * density).toInt()).apply {
                bottomMargin = (18 * density).toInt()
            }
        }
        card.addView(spinner)

        val moduleText = TextView(this).apply {
            text = "Đang tải module... 0%"
            textSize = 12.5f
            setTextColor(Color.parseColor("#E2E8F0"))
            gravity = Gravity.START
            layoutParams = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT,
                LinearLayout.LayoutParams.WRAP_CONTENT
            ).apply {
                bottomMargin = (8 * density).toInt()
            }
        }
        card.addView(moduleText)

        // Thanh tiến trình ngang + chữ % nằm đè giữa
        val barHolder = FrameLayout(this).apply {
            layoutParams = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT,
                (16 * density).toInt()
            )
            background = GradientDrawable().apply {
                cornerRadius = 8 * density
                setColor(Color.parseColor("#111827"))
                setStroke((1 * density).toInt(), Color.parseColor("#334155"))
            }
        }

        val barFill = View(this).apply {
            background = GradientDrawable().apply {
                cornerRadius = 8 * density
                setColor(Color.parseColor("#60A5FA"))
            }
            layoutParams = FrameLayout.LayoutParams(0, FrameLayout.LayoutParams.MATCH_PARENT)
        }
        barHolder.addView(barFill)

        val percentTv = TextView(this).apply {
            text = "0%"
            textSize = 11f
            setTypeface(null, Typeface.BOLD)
            setTextColor(Color.WHITE)
            gravity = Gravity.CENTER
            layoutParams = FrameLayout.LayoutParams(
                FrameLayout.LayoutParams.MATCH_PARENT,
                FrameLayout.LayoutParams.MATCH_PARENT
            )
        }
        barHolder.addView(percentTv)
        card.addView(barHolder)

        overlay.addView(card)

        // Chạy hiệu ứng tải mượt từ 0% -> 100%
        val totalModules = (woodCatalogCount + materialCatalogCount).coerceAtLeast(12)
        val steps = listOf(15, 38, 64, 86, 100)
        steps.forEachIndexed { idx, pct ->
            uiHandler.postDelayed({
                val loaded = (totalModules * pct) / 100
                moduleText.text = "Đang tải module... $pct% ($loaded/$totalModules)"
                percentTv.text = "$pct%"
                barHolder.post {
                    val lp = barFill.layoutParams
                    lp.width = (barHolder.width * pct) / 100
                    barFill.layoutParams = lp
                }
                if (pct == 100) {
                    overlay.animate()
                        .alpha(0f)
                        .setDuration(280L)
                        .withEndAction { overlay.visibility = View.GONE }
                        .start()
                }
            }, (idx + 1) * 240L)
        }

        return overlay
    }

    override fun onResume() {
        super.onResume()
        val overlayOk = hasOverlayPermission()
        val accOk = isAccessibilityEnabled()
        statusText.text =
            "Overlay: ${if (overlayOk) "OK" else "Chưa cấp"} | Trợ năng: ${if (accOk) "OK" else "Chưa bật"}"
        refreshAssetsSummary()
    }

    override fun onDestroy() {
        uiHandler.removeCallbacksAndMessages(null)
        super.onDestroy()
    }

    private fun refreshAssetsSummary() {
        val prefs = getSharedPreferences(PREFS_ASSETS, MODE_PRIVATE)
        val mats = prefs.getStringSet(KEY_MATERIAL_IMAGES, emptySet())?.size ?: 0
        val trees = prefs.getStringSet(KEY_TREE_IMAGES, emptySet())?.size ?: 0
        assetsSummaryText.text =
            "Ảnh đã lưu — Nguyên liệu: $mats | Cây: $trees\n" +
            "Catalog JSON — Nguyên liệu: $materialCatalogCount | Gỗ: $woodCatalogCount"
    }

    private fun countCatalogItems(candidates: List<String>): Int {
        for (fileName in candidates) {
            try {
                val raw = assets.open(fileName).bufferedReader().use { it.readText() }.trim()
                if (raw.startsWith("[")) return JSONArray(raw).length()
                val arr = JSONObject(raw).optJSONArray("items")
                if (arr != null) return arr.length()
            } catch (_: Exception) {
            }
        }
        return 0
    }

    private fun hasOverlayPermission(): Boolean {
        return if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.M) {
            Settings.canDrawOverlays(this)
        } else true
    }

    private fun isAccessibilityEnabled(): Boolean {
        val am = getSystemService(ACCESSIBILITY_SERVICE) as AccessibilityManager
        val enabled = am.getEnabledAccessibilityServiceList(AccessibilityServiceInfo.FEEDBACK_ALL_MASK)
        return enabled.any { it.resolveInfo.serviceInfo.packageName == packageName }
    }

    companion object {
        private const val PREFS_ASSETS = "genshin_bot_assets"
        private const val KEY_MATERIAL_IMAGES = "material_images"
        private const val KEY_TREE_IMAGES = "tree_images"
    }
}