package com.genshin.bot

import android.accessibilityservice.AccessibilityServiceInfo
import android.content.ClipData
import android.content.ClipboardManager
import android.content.Intent
import android.content.res.ColorStateList
import android.graphics.Color
import android.graphics.Typeface
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.os.PowerManager
import android.provider.Settings
import android.text.Editable
import android.text.TextUtils
import android.text.TextWatcher
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.view.Window
import android.view.accessibility.AccessibilityManager
import android.widget.BaseAdapter
import android.widget.EditText
import android.widget.FrameLayout
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.ListView
import android.widget.RadioButton
import android.widget.RadioGroup
import android.widget.ScrollView
import android.widget.TextView
import android.widget.Toast
import androidx.activity.result.contract.ActivityResultContracts
import androidx.appcompat.app.AlertDialog
import androidx.appcompat.app.AppCompatActivity
import java.util.concurrent.Executors

class MainActivity : AppCompatActivity() {

    private lateinit var overlayBadge: TextView
    private lateinit var accBadge: TextView
    private lateinit var captureBadge: TextView
    private lateinit var statusMessageText: TextView
    private lateinit var sessionSummaryText: TextView
    private lateinit var assetsSummaryText: TextView
    private lateinit var catalogSummaryText: TextView
    private lateinit var modeGroup: RadioGroup

    private lateinit var homeTabView: ScrollView
    private lateinit var catalogTabView: LinearLayout
    private lateinit var settingsTabView: ScrollView

    private lateinit var navHomeBtn: TextView
    private lateinit var navCatalogBtn: TextView
    private lateinit var navSettingsBtn: TextView

    // Catalog UI
    private lateinit var filterTodayBtn: TextView
    private lateinit var filterMaterialsBtn: TextView
    private lateinit var filterWoodsBtn: TextView
    private lateinit var catalogCountText: TextView
    private lateinit var catalogSearchInput: EditText
    private lateinit var catalogAdapter: CatalogAdapter
    private var catalogFilter = 0
    private var catalogSearchQuery = ""

    private var pickingForTree = false
    private var woodCatalogCount = 0
    private var materialCatalogCount = 0
    private var currentTab = 0
    private val uiHandler = Handler(Looper.getMainLooper())
    private val iconExecutor = Executors.newFixedThreadPool(3)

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
        val current = SafePrefs.getStringSetSafe(prefs, key)
        current.add(uri.toString())
        prefs.edit().putStringSet(key, current).apply()
        refreshAssetsSummary()
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        supportRequestWindowFeature(Window.FEATURE_NO_TITLE)
        window.statusBarColor = UiTheme.BG_ROOT
        window.navigationBarColor = UiTheme.BG_NAV

        woodCatalogCount = CatalogRepository.getWoods(this).size
        materialCatalogCount = CatalogRepository.getMaterials(this).size

        val density = resources.displayMetrics.density
        val mainLayout = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setBackgroundColor(UiTheme.BG_ROOT)
            layoutParams = ViewGroup.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.MATCH_PARENT
            )
        }

        val tabContainer = FrameLayout(this).apply {
            layoutParams = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT,
                0,
                1f
            )
        }

        homeTabView = buildHomeTab(density)
        catalogTabView = buildCatalogTab(density)
        settingsTabView = buildSettingsTab(density)

        tabContainer.addView(homeTabView)
        tabContainer.addView(catalogTabView)
        tabContainer.addView(settingsTabView)
        mainLayout.addView(tabContainer)
        mainLayout.addView(buildBottomNav(density))

        val restoredModeName = savedInstanceState?.getString(STATE_MODE_NAME)
        if (!restoredModeName.isNullOrBlank()) {
            for (i in 0 until modeGroup.childCount) {
                val rb = modeGroup.getChildAt(i) as? RadioButton ?: continue
                if ((rb.tag as? MacroMode)?.name == restoredModeName) {
                    rb.isChecked = true
                    break
                }
            }
        }
        switchTab((savedInstanceState?.getInt(STATE_TAB, 0) ?: 0).coerceIn(0, 2), density)
        applyCatalogFilter((savedInstanceState?.getInt(STATE_FILTER, 0) ?: 0).coerceIn(0, 2), density)
        setContentView(mainLayout)
    }

    // ==================== TAB 1: TRANG CHỦ ====================
    private fun buildHomeTab(density: Float): ScrollView {
        val scroll = ScrollView(this).apply {
            isFillViewport = true
            layoutParams = FrameLayout.LayoutParams(
                FrameLayout.LayoutParams.MATCH_PARENT,
                FrameLayout.LayoutParams.MATCH_PARENT
            )
        }

        val content = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(16, density), pageVPad(density), dp(16, density), pageVPad(density))
        }

        val headerRow = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            layoutParams = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT,
                LinearLayout.LayoutParams.WRAP_CONTENT
            ).apply { bottomMargin = dp(16, density) }
        }

        val title = TextView(this).apply {
            text = "GenshinBot"
            textSize = 22f
            setTypeface(null, Typeface.BOLD)
            setTextColor(UiTheme.TEXT_PRIMARY)
            layoutParams = LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f)
        }
        val versionPill = TextView(this).apply {
            text = "v1.1"
            textSize = 12f
            setTypeface(null, Typeface.BOLD)
            setTextColor(UiTheme.TEXT_SECONDARY)
            setPadding(dp(10, density), dp(4, density), dp(10, density), dp(4, density))
            background = UiTheme.rounded(UiTheme.BG_SURFACE, UiTheme.BORDER, 6f, density)
        }
        headerRow.addView(title)
        headerRow.addView(versionPill)
        content.addView(headerRow)

        val statusCard = createCard(density)
        statusCard.addView(createSectionTitle("TRẠNG THÁI", density))

        val badgeRow = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            layoutParams = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT,
                LinearLayout.LayoutParams.WRAP_CONTENT
            ).apply { topMargin = dp(10, density) }
        }

        overlayBadge = createStatusPill(density, marginEndDp = 6) { switchTab(2, density) }
        accBadge = createStatusPill(density, marginEndDp = 6) { switchTab(2, density) }
        captureBadge = createStatusPill(density, marginEndDp = 0) {
            runCatching {
                startActivity(Intent(this, ScreenCapturePermissionActivity::class.java))
            }.onFailure {
                statusMessageText.text = "Không mở được màn hình cấp quyền Đôi mắt."
                statusMessageText.setTextColor(UiTheme.DANGER_TEXT)
            }
        }

        badgeRow.addView(overlayBadge)
        badgeRow.addView(accBadge)
        badgeRow.addView(captureBadge)
        statusCard.addView(badgeRow)

        statusMessageText = TextView(this).apply {
            text = "Sẵn sàng mở menu nổi."
            textSize = 13f
            setTextColor(UiTheme.TEXT_SECONDARY)
            layoutParams = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT,
                LinearLayout.LayoutParams.WRAP_CONTENT
            ).apply { topMargin = dp(10, density) }
        }
        statusCard.addView(statusMessageText)

        sessionSummaryText = TextView(this).apply {
            text = LiveSessionStatsHolder.snapshot.formatCompactSummary()
            textSize = 12f
            setTextColor(UiTheme.TEXT_MUTED)
            layoutParams = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT,
                LinearLayout.LayoutParams.WRAP_CONTENT
            ).apply { topMargin = dp(6, density) }
        }
        statusCard.addView(sessionSummaryText)
        content.addView(statusCard)

        val modeCard = createCard(density)
        modeCard.addView(createSectionTitle("CHẾ ĐỘ MẶC ĐỊNH", density))

        modeGroup = RadioGroup(this).apply {
            setPadding(0, dp(6, density), 0, 0)
        }
        val radioTint = ColorStateList(
            arrayOf(intArrayOf(android.R.attr.state_checked), intArrayOf()),
            intArrayOf(UiTheme.ACCENT, UiTheme.TEXT_MUTED)
        )
        MacroMode.entries.forEachIndexed { idx, mode ->
            modeGroup.addView(RadioButton(this).apply {
                id = View.generateViewId()
                text = "${mode.label} (${mode.section.title})"
                tag = mode
                textSize = 14f
                minHeight = dp(44, density)
                setTextColor(UiTheme.TEXT_PRIMARY)
                buttonTintList = radioTint
                setPadding(dp(8, density), dp(6, density), dp(4, density), dp(6, density))
                if (idx == 0) isChecked = true
            })
        }
        modeCard.addView(modeGroup)
        content.addView(modeCard)

        val preflightBtn = createActionButton(
            label = "Kiểm tra nhanh trước khi chạy",
            fillColor = UiTheme.BG_ELEVATED,
            pressedColor = UiTheme.BORDER,
            borderColor = UiTheme.BORDER_STRONG,
            textColor = UiTheme.TEXT_PRIMARY,
            density = density,
            minHeightDp = 44
        ).apply {
            setOnClickListener { runPreflightSelfCheck(density) }
        }
        content.addView(preflightBtn)

        val launchBtn = createActionButton(
            label = "Bật menu nổi",
            fillColor = UiTheme.ACCENT,
            pressedColor = UiTheme.ACCENT_PRESSED,
            borderColor = Color.TRANSPARENT,
            textColor = UiTheme.ON_ACCENT,
            density = density,
            minHeightDp = 48
        ).apply {
            setOnClickListener {
                val report = evaluatePreflight(requiresBurst = false)
                if (!report.canStart) {
                    statusMessageText.text = report.summaryLine()
                    statusMessageText.setTextColor(UiTheme.DANGER_TEXT)
                    runPreflightSelfCheck(density)
                    return@setOnClickListener
                }
                val checked = findViewById<RadioButton>(modeGroup.checkedRadioButtonId)
                val selectedMode = (checked?.tag as? MacroMode) ?: MacroMode.DIALOG_SKIP
                val intent = Intent(this@MainActivity, FloatingOverlayService::class.java).apply {
                    putExtra(FloatingOverlayService.EXTRA_MODE, selectedMode.name)
                }
                startService(intent)
                statusMessageText.text = "Đã bật menu nổi (${selectedMode.label})."
                statusMessageText.setTextColor(UiTheme.SUCCESS_TEXT)
            }
        }
        content.addView(launchBtn)

        scroll.addView(content)
        return scroll
    }

    private fun createStatusPill(
        density: Float,
        marginEndDp: Int,
        onClick: () -> Unit
    ): TextView {
        return TextView(this).apply {
            textSize = 11.5f
            setTypeface(null, Typeface.BOLD)
            gravity = Gravity.CENTER
            maxLines = 1
            ellipsize = TextUtils.TruncateAt.END
            minHeight = dp(40, density)
            setPadding(dp(6, density), dp(8, density), dp(6, density), dp(8, density))
            layoutParams = LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f).apply {
                if (marginEndDp > 0) marginEnd = dp(marginEndDp, density)
            }
            setOnClickListener { onClick() }
        }
    }

    // ==================== TAB 2: TRA CỨU ====================
    private fun buildCatalogTab(density: Float): LinearLayout {
        val root = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(16, density), pageVPad(density), dp(16, density), dp(8, density))
            layoutParams = FrameLayout.LayoutParams(
                FrameLayout.LayoutParams.MATCH_PARENT,
                FrameLayout.LayoutParams.MATCH_PARENT
            )
        }

        val titleRow = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            layoutParams = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT,
                LinearLayout.LayoutParams.WRAP_CONTENT
            ).apply { bottomMargin = dp(if (isLandscape()) 6 else 12, density) }
        }

        val title = TextView(this).apply {
            text = "Tra cứu"
            textSize = 22f
            setTypeface(null, Typeface.BOLD)
            setTextColor(UiTheme.TEXT_PRIMARY)
            layoutParams = LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f)
        }
        catalogCountText = TextView(this).apply {
            textSize = 12.5f
            setTextColor(UiTheme.TEXT_SECONDARY)
        }
        titleRow.addView(title)
        titleRow.addView(catalogCountText)
        root.addView(titleRow)

        catalogSearchInput = EditText(this).apply {
            hint = "Tìm tên tiếng Việt hoặc tiếng Anh..."
            setHintTextColor(UiTheme.TEXT_MUTED)
            setTextColor(UiTheme.TEXT_PRIMARY)
            textSize = 14f
            isSingleLine = true
            minHeight = dp(44, density)
            setPadding(dp(12, density), dp(10, density), dp(12, density), dp(10, density))
            background = UiTheme.rounded(UiTheme.BG_SURFACE, UiTheme.BORDER, 8f, density)
            layoutParams = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT,
                LinearLayout.LayoutParams.WRAP_CONTENT
            ).apply { bottomMargin = dp(10, density) }
            addTextChangedListener(object : TextWatcher {
                override fun beforeTextChanged(s: CharSequence?, start: Int, count: Int, after: Int) = Unit
                override fun onTextChanged(s: CharSequence?, start: Int, before: Int, count: Int) {
                    catalogSearchQuery = s?.toString()?.trim() ?: ""
                    updateCatalogList()
                }
                override fun afterTextChanged(s: Editable?) = Unit
            })
        }
        root.addView(catalogSearchInput)

        val filterRow = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            layoutParams = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT,
                LinearLayout.LayoutParams.WRAP_CONTENT
            ).apply { bottomMargin = dp(12, density) }
        }

        filterTodayBtn = createFilterChip("Hôm nay", density, endMargin = 6) {
            applyCatalogFilter(0, density)
        }
        filterMaterialsBtn = createFilterChip("Nguyên liệu", density, endMargin = 6) {
            applyCatalogFilter(1, density)
        }
        filterWoodsBtn = createFilterChip("Gỗ ($woodCatalogCount)", density) {
            applyCatalogFilter(2, density)
        }
        filterRow.addView(filterTodayBtn)
        filterRow.addView(filterMaterialsBtn)
        filterRow.addView(filterWoodsBtn)
        root.addView(filterRow)

        catalogAdapter = CatalogAdapter(density)
        val listView = ListView(this).apply {
            adapter = catalogAdapter
            divider = null
            dividerHeight = dp(8, density)
            overScrollMode = View.OVER_SCROLL_NEVER
            setSelector(android.R.color.transparent)
            layoutParams = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT,
                0,
                1f
            )
            setOnItemClickListener { _, _, position, _ ->
                showItemDetailDialog(catalogAdapter.getItem(position), density)
            }
        }
        root.addView(listView)

        return root
    }

    private fun createFilterChip(
        label: String,
        density: Float,
        endMargin: Int = 0,
        onClick: () -> Unit
    ): TextView {
        return TextView(this).apply {
            text = label
            textSize = 13f
            setTypeface(null, Typeface.BOLD)
            gravity = Gravity.CENTER
            maxLines = 1
            ellipsize = TextUtils.TruncateAt.END
            minHeight = dp(if (isLandscape()) 34 else 40, density)
            setPadding(dp(8, density), dp(6, density), dp(8, density), dp(6, density))
            layoutParams = LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f).apply {
                if (endMargin > 0) marginEnd = dp(endMargin, density)
            }
            setOnClickListener { onClick() }
        }
    }

    private fun applyCatalogFilter(index: Int, density: Float) {
        catalogFilter = index
        val buttons = listOf(filterTodayBtn, filterMaterialsBtn, filterWoodsBtn)
        buttons.forEachIndexed { idx, btn ->
            val selected = idx == index
            btn.background = if (selected) {
                UiTheme.rounded(UiTheme.ACCENT_SUBTLE, UiTheme.ACCENT, 8f, density)
            } else {
                UiTheme.rounded(UiTheme.BG_SURFACE, UiTheme.BORDER, 8f, density)
            }
            btn.setTextColor(if (selected) UiTheme.ACCENT else UiTheme.TEXT_SECONDARY)
        }
        updateCatalogList()
    }

    private fun updateCatalogList() {
        val source = when (catalogFilter) {
            0 -> CatalogRepository.getTodayDomains(this)
            1 -> CatalogRepository.getMaterials(this)
            else -> CatalogRepository.getWoods(this)
        }
        val filtered = if (catalogSearchQuery.isBlank()) {
            source
        } else {
            val q = catalogSearchQuery.lowercase()
            source.filter { item ->
                item.nameVi.lowercase().contains(q) ||
                    item.nameEn.lowercase().contains(q) ||
                    item.regions.any { it.lowercase().contains(q) }
            }
        }
        catalogAdapter.submitList(filtered)
        catalogCountText.text = "${filtered.size} mục"
    }

    private fun showItemDetailDialog(item: CatalogItem, density: Float) {
        val box = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            gravity = Gravity.CENTER_HORIZONTAL
            setBackgroundColor(UiTheme.BG_SURFACE)
            setPadding(dp(20, density), dp(20, density), dp(20, density), dp(16, density))
        }

        val iconView = ImageView(this).apply {
            layoutParams = LinearLayout.LayoutParams(dp(64, density), dp(64, density)).apply {
                bottomMargin = dp(12, density)
            }
            scaleType = ImageView.ScaleType.FIT_CENTER
            background = UiTheme.rounded(UiTheme.BG_ROOT, UiTheme.BORDER, 10f, density)
            setPadding(dp(8, density), dp(8, density), dp(8, density), dp(8, density))
        }
        if (item.iconLocal.isNotBlank() && !iconExecutor.isShutdown) {
            val iconPath = item.iconLocal
            iconExecutor.execute {
                val bmp = CatalogRepository.loadIcon(this, iconPath)
                if (bmp != null) {
                    uiHandler.post {
                        if (!isDestroyed && !isFinishing) {
                            iconView.setImageBitmap(bmp)
                        }
                    }
                }
            }
        }
        box.addView(iconView)

        box.addView(TextView(this).apply {
            text = item.displayName
            textSize = 17f
            setTypeface(null, Typeface.BOLD)
            setTextColor(UiTheme.TEXT_PRIMARY)
            gravity = Gravity.CENTER
        })

        if (item.nameVi.isNotBlank() && item.nameEn.isNotBlank() && item.nameVi != item.nameEn) {
            box.addView(TextView(this).apply {
                text = item.nameEn
                textSize = 13f
                setTextColor(UiTheme.TEXT_SECONDARY)
                gravity = Gravity.CENTER
                setPadding(0, dp(2, density), 0, dp(8, density))
            })
        }

        val regionsStr = item.regions.joinToString(", ").ifBlank { "Chưa phân vùng" }
        val info = buildString {
            append("Khu vực: $regionsStr\n")
            append("Phân loại: ${formatSubcategory(item.subcategory)}")
            if (item.tags.isNotEmpty()) {
                append("\nNhãn: ${item.tags.joinToString(", ")}")
            }
        }
        box.addView(TextView(this).apply {
            text = info
            textSize = 13f
            setTextColor(UiTheme.TEXT_PRIMARY)
            layoutParams = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT,
                LinearLayout.LayoutParams.WRAP_CONTENT
            ).apply { topMargin = dp(8, density) }
        })

        val dialogScroll = ScrollView(this).apply {
            setBackgroundColor(UiTheme.BG_SURFACE)
            addView(box)
        }

        AlertDialog.Builder(this)
            .setView(dialogScroll)
            .setPositiveButton("Đóng", null)
            .show()
    }

    private fun formatSubcategory(raw: String): String = when (raw) {
        "wood" -> "Gỗ"
        "local_specialty" -> "Đặc sản khu vực"
        "talent_book" -> "Sách Thiên Phú"
        "weapon_ascension" -> "Nguyên liệu Vũ khí"
        "character_enemy_drop" -> "Nguyên liệu Quái"
        "boss_material" -> "Nguyên liệu Boss"
        "weekly_boss" -> "Boss Tuần"
        else -> raw.replace('_', ' ').ifBlank { "Khác" }
    }

    private inner class CatalogAdapter(private val density: Float) : BaseAdapter() {
        private var items: List<CatalogItem> = emptyList()

        fun submitList(newItems: List<CatalogItem>) {
            items = newItems
            notifyDataSetChanged()
        }

        override fun getCount(): Int = items.size
        override fun getItem(position: Int): CatalogItem = items[position]
        override fun getItemId(position: Int): Long = position.toLong()

        override fun getView(position: Int, convertView: View?, parent: ViewGroup?): View {
            val holder: RowHolder
            val rowView: LinearLayout

            if (convertView == null) {
                rowView = LinearLayout(this@MainActivity).apply {
                    orientation = LinearLayout.HORIZONTAL
                    gravity = Gravity.CENTER_VERTICAL
                    setPadding(dp(12, density), dp(10, density), dp(12, density), dp(10, density))
                    background = UiTheme.rounded(UiTheme.BG_SURFACE, UiTheme.BORDER, 10f, density)
                }

                val icon = ImageView(this@MainActivity).apply {
                    layoutParams = LinearLayout.LayoutParams(dp(42, density), dp(42, density)).apply {
                        marginEnd = dp(12, density)
                    }
                    scaleType = ImageView.ScaleType.FIT_CENTER
                    background = UiTheme.rounded(UiTheme.BG_ROOT, UiTheme.BORDER, 8f, density)
                    setPadding(dp(4, density), dp(4, density), dp(4, density), dp(4, density))
                }

                val textCol = LinearLayout(this@MainActivity).apply {
                    orientation = LinearLayout.VERTICAL
                    layoutParams = LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f)
                }

                val titleTv = TextView(this@MainActivity).apply {
                    textSize = 14f
                    setTypeface(null, Typeface.BOLD)
                    setTextColor(UiTheme.TEXT_PRIMARY)
                    maxLines = 1
                    ellipsize = TextUtils.TruncateAt.END
                }

                val subTv = TextView(this@MainActivity).apply {
                    textSize = 12f
                    setTextColor(UiTheme.TEXT_SECONDARY)
                    maxLines = 1
                    ellipsize = TextUtils.TruncateAt.END
                }

                textCol.addView(titleTv)
                textCol.addView(subTv)
                rowView.addView(icon)
                rowView.addView(textCol)

                holder = RowHolder(icon, titleTv, subTv)
                rowView.tag = holder
            } else {
                rowView = convertView as LinearLayout
                holder = rowView.tag as RowHolder
            }

            val item = items[position]
            holder.title.text = item.displayName
            val regionLabel = item.regions.joinToString(", ")
            val subLabel = formatSubcategory(item.subcategory)
            holder.sub.text = if (regionLabel.isNotBlank()) "$regionLabel • $subLabel" else subLabel

            holder.icon.tag = item.iconLocal
            holder.icon.setImageDrawable(null)
            if (item.iconLocal.isNotBlank() && !iconExecutor.isShutdown) {
                val path = item.iconLocal
                iconExecutor.execute {
                    val bmp = CatalogRepository.loadIcon(this@MainActivity, path)
                    if (bmp != null) {
                        uiHandler.post {
                            if (!isDestroyed && !isFinishing && holder.icon.tag == path) {
                                holder.icon.setImageBitmap(bmp)
                            }
                        }
                    }
                }
            }

            return rowView
        }
    }

    private class RowHolder(
        val icon: ImageView,
        val title: TextView,
        val sub: TextView
    )

    // ==================== TAB 3: CÀI ĐẶT ====================
    private fun buildSettingsTab(density: Float): ScrollView {
        val scroll = ScrollView(this).apply {
            isFillViewport = true
            layoutParams = FrameLayout.LayoutParams(
                FrameLayout.LayoutParams.MATCH_PARENT,
                FrameLayout.LayoutParams.MATCH_PARENT
            )
        }

        val content = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(16, density), pageVPad(density), dp(16, density), pageVPad(density))
        }

        val title = TextView(this).apply {
            text = "Cài đặt"
            textSize = 22f
            setTypeface(null, Typeface.BOLD)
            setTextColor(UiTheme.TEXT_PRIMARY)
            layoutParams = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT,
                LinearLayout.LayoutParams.WRAP_CONTENT
            ).apply { bottomMargin = dp(16, density) }
        }
        content.addView(title)

        val permCard = createCard(density)
        permCard.addView(createSectionTitle("QUYỀN HỆ THỐNG", density))

        permCard.addView(createActionButton(
            label = "1. Quyền hiển thị nổi",
            fillColor = UiTheme.BG_ELEVATED,
            pressedColor = UiTheme.BORDER,
            borderColor = UiTheme.BORDER,
            textColor = UiTheme.TEXT_PRIMARY,
            density = density
        ).apply {
            setOnClickListener {
                runCatching {
                    startActivity(
                        Intent(Settings.ACTION_MANAGE_OVERLAY_PERMISSION, Uri.parse("package:$packageName"))
                    )
                }.onFailure {
                    statusMessageText.text = "Không mở được cài đặt quyền hiển thị nổi."
                }
            }
        })

        permCard.addView(createActionButton(
            label = "2. Dịch vụ Trợ năng",
            fillColor = UiTheme.BG_ELEVATED,
            pressedColor = UiTheme.BORDER,
            borderColor = UiTheme.BORDER,
            textColor = UiTheme.TEXT_PRIMARY,
            density = density
        ).apply {
            setOnClickListener {
                runCatching {
                    startActivity(Intent(Settings.ACTION_ACCESSIBILITY_SETTINGS))
                }.onFailure {
                    statusMessageText.text = "Không mở được cài đặt Trợ năng."
                }
            }
        })

        permCard.addView(createActionButton(
            label = "3. Quyền Đôi mắt (Ghi màn hình)",
            fillColor = UiTheme.BG_ELEVATED,
            pressedColor = UiTheme.BORDER,
            borderColor = UiTheme.BORDER,
            textColor = UiTheme.TEXT_PRIMARY,
            density = density
        ).apply {
            setOnClickListener {
                runCatching {
                    startActivity(Intent(this@MainActivity, ScreenCapturePermissionActivity::class.java))
                }.onFailure {
                    statusMessageText.text = "Không mở được màn hình cấp quyền Đôi mắt."
                }
            }
        })

        permCard.addView(createActionButton(
            label = "4. Bỏ tối ưu hóa pin (treo 6–8 tiếng)",
            fillColor = UiTheme.BG_ELEVATED,
            pressedColor = UiTheme.BORDER,
            borderColor = UiTheme.BORDER,
            textColor = UiTheme.TEXT_PRIMARY,
            density = density
        ).apply {
            setOnClickListener { openBatteryOptimizationSettings() }
        })
        content.addView(permCard)

        val backupCard = createCard(density)
        backupCard.addView(createSectionTitle("SAO LƯU & KHÔI PHỤC CẤU HÌNH (JSON)", density))
        backupCard.addView(TextView(this).apply {
            text = "Lưu toàn bộ tọa độ nút, combo tùy biến, mẫu màu Q, Lặp chạm, tự dừng & bảo vệ để cài lại APK không cần căn lại."
            textSize = 12.5f
            setTextColor(UiTheme.TEXT_SECONDARY)
            layoutParams = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT,
                LinearLayout.LayoutParams.WRAP_CONTENT
            ).apply { topMargin = dp(6, density) }
        })
        backupCard.addView(createActionButton(
            label = "Sao chép cấu hình JSON",
            fillColor = UiTheme.ACCENT_SUBTLE,
            pressedColor = UiTheme.BORDER,
            borderColor = UiTheme.ACCENT,
            textColor = UiTheme.ACCENT,
            density = density
        ).apply {
            setOnClickListener { exportConfigJsonToClipboard() }
        })
        backupCard.addView(createActionButton(
            label = "Dán & Khôi phục cấu hình JSON",
            fillColor = UiTheme.BG_ELEVATED,
            pressedColor = UiTheme.BORDER,
            borderColor = UiTheme.BORDER,
            textColor = UiTheme.TEXT_PRIMARY,
            density = density
        ).apply {
            setOnClickListener { showImportConfigDialog(density) }
        })
        content.addView(backupCard)

        val dataCard = createCard(density)
        dataCard.addView(createSectionTitle("DỮ LIỆU & HÌNH ẢNH", density))

        catalogSummaryText = TextView(this).apply {
            textSize = 13f
            setTextColor(UiTheme.TEXT_PRIMARY)
            layoutParams = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT,
                LinearLayout.LayoutParams.WRAP_CONTENT
            ).apply { topMargin = dp(8, density) }
        }
        dataCard.addView(catalogSummaryText)

        assetsSummaryText = TextView(this).apply {
            textSize = 12.5f
            setTextColor(UiTheme.TEXT_SECONDARY)
            layoutParams = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT,
                LinearLayout.LayoutParams.WRAP_CONTENT
            ).apply {
                topMargin = dp(4, density)
                bottomMargin = dp(6, density)
            }
        }
        dataCard.addView(assetsSummaryText)

        dataCard.addView(createActionButton(
            label = "Thêm ảnh nguyên liệu",
            fillColor = UiTheme.BG_ELEVATED,
            pressedColor = UiTheme.BORDER,
            borderColor = UiTheme.BORDER,
            textColor = UiTheme.TEXT_PRIMARY,
            density = density
        ).apply {
            setOnClickListener {
                pickingForTree = false
                pickImageLauncher.launch(arrayOf("image/*"))
            }
        })

        dataCard.addView(createActionButton(
            label = "Thêm ảnh cây (chặt gỗ)",
            fillColor = UiTheme.BG_ELEVATED,
            pressedColor = UiTheme.BORDER,
            borderColor = UiTheme.BORDER,
            textColor = UiTheme.TEXT_PRIMARY,
            density = density
        ).apply {
            setOnClickListener {
                pickingForTree = true
                pickImageLauncher.launch(arrayOf("image/*"))
            }
        })

        dataCard.addView(createActionButton(
            label = "Xóa danh sách ảnh đã chọn",
            fillColor = UiTheme.DANGER_BG,
            pressedColor = UiTheme.DANGER_PRESSED,
            borderColor = UiTheme.DANGER_BORDER,
            textColor = UiTheme.DANGER_TEXT,
            density = density
        ).apply {
            setOnClickListener {
                getSharedPreferences(PREFS_ASSETS, MODE_PRIVATE)
                    .edit()
                    .remove(KEY_MATERIAL_IMAGES)
                    .remove(KEY_TREE_IMAGES)
                    .apply()
                refreshAssetsSummary()
                statusMessageText.text = "Đã xóa danh sách ảnh đã lưu."
            }
        })
        content.addView(dataCard)

        val contactCard = createCard(density)
        contactCard.addView(createSectionTitle("LIÊN HỆ", density))

        val row1 = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            layoutParams = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT,
                LinearLayout.LayoutParams.WRAP_CONTENT
            )
        }
        row1.addView(createContactButton("Discord", density, endMargin = 8) {
            openExternalLink(LINK_DISCORD)
        })
        row1.addView(createContactButton("Facebook", density) {
            openExternalLink(LINK_FACEBOOK)
        })
        contactCard.addView(row1)

        val row2 = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            layoutParams = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT,
                LinearLayout.LayoutParams.WRAP_CONTENT
            )
        }
        row2.addView(createContactButton("TikTok", density, endMargin = 8) {
            openExternalLink(LINK_TIKTOK)
        })
        row2.addView(createContactButton("Email", density) {
            openGmailCompose()
        })
        contactCard.addView(row2)
        content.addView(contactCard)

        scroll.addView(content)
        return scroll
    }

    // ==================== BOTTOM NAV ====================
    private fun buildBottomNav(density: Float): LinearLayout {
        val wrapper = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setBackgroundColor(UiTheme.BG_NAV)
        }

        wrapper.addView(View(this).apply {
            setBackgroundColor(UiTheme.BORDER)
            layoutParams = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT,
                dp(1, density).coerceAtLeast(1)
            )
        })

        val bar = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            setPadding(dp(12, density), dp(if (isLandscape()) 4 else 8, density), dp(12, density), dp(if (isLandscape()) 4 else 10, density))
            layoutParams = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT,
                LinearLayout.LayoutParams.WRAP_CONTENT
            )
        }

        navHomeBtn = createNavButton("Trang chủ", density, endMargin = 6) { switchTab(0, density) }
        navCatalogBtn = createNavButton("Tra cứu", density, endMargin = 6) { switchTab(1, density) }
        navSettingsBtn = createNavButton("Cài đặt", density) { switchTab(2, density) }

        bar.addView(navHomeBtn)
        bar.addView(navCatalogBtn)
        bar.addView(navSettingsBtn)
        wrapper.addView(bar)
        return wrapper
    }

    private fun createNavButton(
        label: String,
        density: Float,
        endMargin: Int = 0,
        onClick: () -> Unit
    ): TextView {
        return TextView(this).apply {
            text = label
            textSize = 13f
            setTypeface(null, Typeface.BOLD)
            gravity = Gravity.CENTER
            maxLines = 1
            ellipsize = TextUtils.TruncateAt.END
            minHeight = dp(if (isLandscape()) 38 else 44, density)
            val vPad = dp(if (isLandscape()) 7 else 10, density)
            setPadding(0, vPad, 0, vPad)
            layoutParams = LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f).apply {
                if (endMargin > 0) marginEnd = dp(endMargin, density)
            }
            setOnClickListener { onClick() }
        }
    }

    private fun switchTab(index: Int, density: Float) {
        currentTab = index
        homeTabView.visibility = if (index == 0) View.VISIBLE else View.GONE
        catalogTabView.visibility = if (index == 1) View.VISIBLE else View.GONE
        settingsTabView.visibility = if (index == 2) View.VISIBLE else View.GONE

        val navButtons = listOf(navHomeBtn, navCatalogBtn, navSettingsBtn)
        navButtons.forEachIndexed { idx, btn ->
            val selected = idx == index
            btn.background = if (selected) {
                UiTheme.rounded(UiTheme.ACCENT_SUBTLE, UiTheme.ACCENT, 8f, density)
            } else {
                UiTheme.rounded(Color.TRANSPARENT, Color.TRANSPARENT, 8f, density)
            }
            btn.setTextColor(if (selected) UiTheme.ACCENT else UiTheme.TEXT_SECONDARY)
        }
    }

    // ==================== HELPERS ====================
    private fun createCard(density: Float): LinearLayout {
        return LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(14, density), dp(14, density), dp(14, density), dp(14, density))
            background = UiTheme.rounded(UiTheme.BG_SURFACE, UiTheme.BORDER, 10f, density)
            layoutParams = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT,
                LinearLayout.LayoutParams.WRAP_CONTENT
            ).apply { bottomMargin = dp(12, density) }
        }
    }

    @Suppress("UNUSED_PARAMETER")
    private fun createSectionTitle(text: String, density: Float): TextView {
        return TextView(this).apply {
            this.text = text
            textSize = 11.5f
            letterSpacing = 0.06f
            setTypeface(null, Typeface.BOLD)
            setTextColor(UiTheme.TEXT_SECONDARY)
        }
    }

    private fun createActionButton(
        label: String,
        fillColor: Int,
        pressedColor: Int,
        borderColor: Int,
        textColor: Int,
        density: Float,
        minHeightDp: Int = 44
    ): TextView {
        return TextView(this).apply {
            text = label
            textSize = 14f
            setTypeface(null, Typeface.BOLD)
            setTextColor(textColor)
            gravity = Gravity.CENTER
            minHeight = dp(minHeightDp, density)
            setPadding(dp(14, density), dp(11, density), dp(14, density), dp(11, density))
            background = UiTheme.interactiveButtonBg(fillColor, pressedColor, borderColor, 8f, density)
            layoutParams = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT,
                LinearLayout.LayoutParams.WRAP_CONTENT
            ).apply { topMargin = dp(10, density) }
        }
    }

    private fun createContactButton(
        label: String,
        density: Float,
        endMargin: Int = 0,
        onClick: () -> Unit
    ): TextView {
        return TextView(this).apply {
            text = label
            textSize = 13.5f
            setTypeface(null, Typeface.BOLD)
            setTextColor(UiTheme.TEXT_PRIMARY)
            gravity = Gravity.CENTER
            minHeight = dp(44, density)
            setPadding(dp(10, density), dp(10, density), dp(10, density), dp(10, density))
            background = UiTheme.interactiveButtonBg(UiTheme.BG_ELEVATED, UiTheme.BORDER, UiTheme.BORDER, 8f, density)
            layoutParams = LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f).apply {
                topMargin = dp(10, density)
                if (endMargin > 0) marginEnd = dp(endMargin, density)
            }
            setOnClickListener { onClick() }
        }
    }

    private fun openExternalLink(url: String) {
        runCatching {
            startActivity(Intent(Intent.ACTION_VIEW, Uri.parse(url)))
        }.onFailure {
            statusMessageText.text = "Không tìm thấy ứng dụng để mở liên kết."
        }
    }

    private fun openGmailCompose() {
        val gmailIntent = Intent(Intent.ACTION_SENDTO).apply {
            data = Uri.parse("mailto:")
            setPackage("com.google.android.gm")
            putExtra(Intent.EXTRA_EMAIL, arrayOf(CONTACT_EMAIL))
            putExtra(Intent.EXTRA_SUBJECT, "Góp ý GenshinBot v1.1")
        }
        runCatching {
            startActivity(gmailIntent)
        }.onFailure {
            val fallbackIntent = Intent(Intent.ACTION_SENDTO).apply {
                data = Uri.parse("mailto:$CONTACT_EMAIL")
                putExtra(Intent.EXTRA_SUBJECT, "Góp ý GenshinBot v1.1")
            }
            runCatching {
                startActivity(fallbackIntent)
            }.onFailure {
                statusMessageText.text = "Không tìm thấy ứng dụng email."
            }
        }
    }

    private fun dp(value: Int, density: Float): Int = UiTheme.dp(value, density)

    private fun isLandscape(): Boolean =
        resources.configuration.orientation == android.content.res.Configuration.ORIENTATION_LANDSCAPE

    // Màn ngang rất thấp: giảm lề trên/dưới để nội dung và danh sách có thêm chỗ.
    private fun pageVPad(density: Float): Int = dp(if (isLandscape()) 12 else 24, density)

    override fun onResume() {
        super.onResume()
        val density = resources.displayMetrics.density
        val overlayOk = hasOverlayPermission()
        val accOk = isAccessibilityEnabled()
        val capOk = ScreenCaptureService.instance != null

        styleStatusPill(overlayBadge, if (overlayOk) "Menu nổi: Bật" else "Menu nổi: Tắt", overlayOk, density)
        styleStatusPill(accBadge, if (accOk) "Trợ năng: Bật" else "Trợ năng: Tắt", accOk, density)
        styleStatusPill(captureBadge, if (capOk) "Đôi mắt: Bật" else "Đôi mắt: Tắt", capOk, density)

        if (::sessionSummaryText.isInitialized) {
            sessionSummaryText.text = LiveSessionStatsHolder.snapshot.formatCompactSummary()
        }
        refreshAssetsSummary()
    }

    private fun styleStatusPill(view: TextView, label: String, ok: Boolean, density: Float) {
        view.text = label
        view.setTextColor(if (ok) UiTheme.SUCCESS_TEXT else UiTheme.DANGER_TEXT)
        view.background = UiTheme.rounded(
            if (ok) UiTheme.SUCCESS_BG else UiTheme.DANGER_BG,
            if (ok) UiTheme.SUCCESS_BORDER else UiTheme.DANGER_BORDER,
            8f,
            density
        )
    }

    override fun onSaveInstanceState(outState: Bundle) {
        super.onSaveInstanceState(outState)
        outState.putInt(STATE_TAB, currentTab)
        outState.putInt(STATE_FILTER, catalogFilter)
        if (::modeGroup.isInitialized) {
            val selectedMode = (findViewById<RadioButton>(modeGroup.checkedRadioButtonId)?.tag as? MacroMode)?.name
            if (selectedMode != null) {
                outState.putString(STATE_MODE_NAME, selectedMode)
            }
        }
    }

    override fun onTrimMemory(level: Int) {
        super.onTrimMemory(level)
        if (level >= TRIM_MEMORY_BACKGROUND) {
            CatalogRepository.clearIconCache()
        }
    }

    override fun onDestroy() {
        uiHandler.removeCallbacksAndMessages(null)
        iconExecutor.shutdownNow()
        super.onDestroy()
    }

    private fun refreshAssetsSummary() {
        val prefs = getSharedPreferences(PREFS_ASSETS, MODE_PRIVATE)
        val mats = SafePrefs.getStringSetSafe(prefs, KEY_MATERIAL_IMAGES).size
        val trees = SafePrefs.getStringSetSafe(prefs, KEY_TREE_IMAGES).size
        catalogSummaryText.text = "Danh mục: $materialCatalogCount nguyên liệu • $woodCatalogCount gỗ"
        assetsSummaryText.text = "Ảnh đã chọn: $mats nguyên liệu • $trees cây"
    }

    private fun evaluatePreflight(requiresBurst: Boolean): PreflightReport {
        return PreflightChecker.evaluate(
            PreflightInput(
                hasOverlayPermission = hasOverlayPermission(),
                hasAccessibilityService = isAccessibilityEnabled(),
                hasScreenCapture = ScreenCaptureService.instance != null,
                isIgnoringBatteryOptimizations = isIgnoringBatteryOptimizations(),
                buttonCoords = ButtonCoordsStore.getAll(this),
                requiresBurstDetection = requiresBurst
            )
        )
    }

    private fun runPreflightSelfCheck(density: Float) {
        val report = evaluatePreflight(requiresBurst = true)
        statusMessageText.text = report.summaryLine()
        statusMessageText.setTextColor(
            when {
                !report.canStart -> UiTheme.DANGER_TEXT
                report.hasWarnings -> UiTheme.WARN_TEXT
                else -> UiTheme.SUCCESS_TEXT
            }
        )

        val box = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setBackgroundColor(UiTheme.BG_SURFACE)
            setPadding(dp(18, density), dp(16, density), dp(18, density), dp(12, density))
        }
        box.addView(TextView(this).apply {
            text = "Kiểm tra trước khi chạy"
            textSize = 16f
            setTypeface(null, Typeface.BOLD)
            setTextColor(UiTheme.TEXT_PRIMARY)
            setPadding(0, 0, 0, dp(8, density))
        })
        box.addView(TextView(this).apply {
            text = report.formatDetail()
            textSize = 13f
            setTextColor(UiTheme.TEXT_SECONDARY)
        })

        val dialogScroll = ScrollView(this).apply {
            setBackgroundColor(UiTheme.BG_SURFACE)
            addView(box)
        }
        val builder = AlertDialog.Builder(this)
            .setView(dialogScroll)
            .setPositiveButton("Đóng", null)
        if (!isIgnoringBatteryOptimizations()) {
            builder.setNeutralButton("Cài đặt pin") { _, _ ->
                openBatteryOptimizationSettings()
            }
        }
        builder.show()
    }

    private fun exportConfigJsonToClipboard() {
        val json = BotConfigBackup.exportJson(BotConfigBackup.captureFromContext(this))
        val ok = runCatching {
            val cm = getSystemService(CLIPBOARD_SERVICE) as ClipboardManager
            cm.setPrimaryClip(ClipData.newPlainText("GenshinBot Config JSON", json))
            true
        }.getOrDefault(false)
        val msg = if (ok) {
            "Đã sao chép JSON cấu hình (nút + combo + mẫu Q + Lặp chạm + bảo vệ)."
        } else {
            "Không thể sao chép vào bộ nhớ tạm."
        }
        statusMessageText.text = msg
        Toast.makeText(this, msg, Toast.LENGTH_SHORT).show()
    }

    private fun showImportConfigDialog(density: Float) {
        val box = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setBackgroundColor(UiTheme.BG_SURFACE)
            setPadding(dp(16, density), dp(16, density), dp(16, density), dp(8, density))
        }
        box.addView(TextView(this).apply {
            text = "Khôi phục cấu hình từ JSON"
            textSize = 16f
            setTypeface(null, Typeface.BOLD)
            setTextColor(UiTheme.TEXT_PRIMARY)
            setPadding(0, 0, 0, dp(6, density))
        })
        box.addView(TextView(this).apply {
            text = "Dán chuỗi JSON đã sao lưu vào ô dưới đây:"
            textSize = 12.5f
            setTextColor(UiTheme.TEXT_SECONDARY)
            setPadding(0, 0, 0, dp(8, density))
        })

        val clipText = runCatching {
            val cm = getSystemService(CLIPBOARD_SERVICE) as ClipboardManager
            cm.primaryClip?.getItemAt(0)?.coerceToText(this)?.toString()?.trim().orEmpty()
        }.getOrDefault("")

        val input = EditText(this).apply {
            hint = "{ \"schemaVersion\": 1, \"buttons\": ... }"
            setHintTextColor(UiTheme.TEXT_MUTED)
            setTextColor(UiTheme.TEXT_PRIMARY)
            textSize = 12f
            typeface = Typeface.MONOSPACE
            minLines = 5
            maxLines = 9
            gravity = Gravity.TOP or Gravity.START
            setPadding(dp(10, density), dp(8, density), dp(10, density), dp(8, density))
            background = UiTheme.rounded(UiTheme.BG_ROOT, UiTheme.BORDER, 8f, density)
            if (clipText.startsWith("{") && clipText.endsWith("}")) {
                setText(clipText)
            }
        }
        box.addView(input)

        val dialogScroll = ScrollView(this).apply {
            setBackgroundColor(UiTheme.BG_SURFACE)
            addView(box)
        }

        AlertDialog.Builder(this)
            .setView(dialogScroll)
            .setPositiveButton("Khôi phục") { _, _ ->
                when (val result = BotConfigBackup.importJson(input.text?.toString().orEmpty())) {
                    is ConfigImportResult.Failure -> {
                        statusMessageText.text = result.errorMessage
                        statusMessageText.setTextColor(UiTheme.DANGER_TEXT)
                        Toast.makeText(this, result.errorMessage, Toast.LENGTH_LONG).show()
                    }
                    is ConfigImportResult.Success -> {
                        BotConfigBackup.applyToContext(this, result.snapshot)
                        runCatching {
                            startService(
                                Intent(this, FloatingOverlayService::class.java).apply {
                                    action = FloatingOverlayService.ACTION_RELOAD_CONFIG
                                }
                            )
                        }
                        val warnText = if (result.warnings.isEmpty()) {
                            "Đã khôi phục toàn bộ cấu hình thành công."
                        } else {
                            "Đã khôi phục (${result.warnings.joinToString("; ")})."
                        }
                        statusMessageText.text = warnText
                        statusMessageText.setTextColor(UiTheme.SUCCESS_TEXT)
                        Toast.makeText(this, warnText, Toast.LENGTH_LONG).show()
                    }
                }
            }
            .setNegativeButton("Hủy", null)
            .show()
    }

    private fun openBatteryOptimizationSettings() {
        val intent = Intent(Settings.ACTION_IGNORE_BATTERY_OPTIMIZATION_SETTINGS)
        runCatching { startActivity(intent) }
            .onFailure {
                runCatching { startActivity(Intent(Settings.ACTION_SETTINGS)) }
            }
    }

    private fun isIgnoringBatteryOptimizations(): Boolean {
        val pm = getSystemService(POWER_SERVICE) as? PowerManager ?: return true
        return runCatching { pm.isIgnoringBatteryOptimizations(packageName) }.getOrDefault(false)
    }

    private fun hasOverlayPermission(): Boolean {
        return Settings.canDrawOverlays(this)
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
        private const val STATE_TAB = "state_tab"
        private const val STATE_FILTER = "state_filter"
        private const val STATE_MODE_NAME = "state_mode_name"

        private const val LINK_DISCORD = "https://discord.gg/usagdva9"
        private const val LINK_FACEBOOK = "https://www.facebook.com/share/19y54EsyEA/"
        private const val LINK_TIKTOK = "https://www.tiktok.com/@dainne1412"
        private const val CONTACT_EMAIL = "dainnn1412@gmail.com"
    }
}
