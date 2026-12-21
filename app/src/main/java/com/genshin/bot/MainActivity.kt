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
import android.text.Editable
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
import android.widget.ProgressBar
import android.widget.RadioButton
import android.widget.RadioGroup
import android.widget.ScrollView
import android.widget.TextView
import androidx.activity.result.contract.ActivityResultContracts
import androidx.appcompat.app.AlertDialog
import androidx.appcompat.app.AppCompatActivity
import java.util.concurrent.Executors

class MainActivity : AppCompatActivity() {

    private lateinit var overlayBadge: TextView
    private lateinit var accBadge: TextView
    private lateinit var statusMessageText: TextView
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
    private var catalogFilter = 0 // 0 = Hôm nay, 1 = Nguyên liệu, 2 = Gỗ
    private var catalogSearchQuery = ""

    private var pickingForTree = false
    private var woodCatalogCount = 0
    private var materialCatalogCount = 0
    private var currentTab = 0 // 0 = Trang chủ, 1 = Tra cứu, 2 = Cài đặt
    private val uiHandler = Handler(Looper.getMainLooper())
    private val iconExecutor = Executors.newFixedThreadPool(3)

    // Bảng màu Teyvat Night
    private val colorBg = Color.parseColor("#0B1120")
    private val colorCard = Color.parseColor("#131C31")
    private val colorCardBorder = Color.parseColor("#24324A")
    private val colorNavBg = Color.parseColor("#0F172A")
    private val colorGold = Color.parseColor("#E6C687")
    private val colorBlue = Color.parseColor("#60A5FA")
    private val colorTextPrimary = Color.parseColor("#F1F5F9")
    private val colorTextMuted = Color.parseColor("#94A3B8")
    private val colorSuccessBg = Color.parseColor("#143326")
    private val colorSuccessText = Color.parseColor("#6EE7B7")
    private val colorWarnBg = Color.parseColor("#3B1B22")
    private val colorWarnText = Color.parseColor("#FDA4AF")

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
        supportRequestWindowFeature(Window.FEATURE_NO_TITLE)
        window.statusBarColor = colorBg
        window.navigationBarColor = colorNavBg

        woodCatalogCount = CatalogRepository.getWoods(this).size
        materialCatalogCount = CatalogRepository.getMaterials(this).size

        val density = resources.displayMetrics.density
        val rootFrame = FrameLayout(this).apply {
            setBackgroundColor(colorBg)
        }

        val mainLayout = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            layoutParams = FrameLayout.LayoutParams(
                FrameLayout.LayoutParams.MATCH_PARENT,
                FrameLayout.LayoutParams.MATCH_PARENT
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
        rootFrame.addView(mainLayout)

        val loaderOverlay = buildLoaderOverlay(density)
        rootFrame.addView(loaderOverlay)

        switchTab(0, density)
        applyCatalogFilter(0, density)
        setContentView(rootFrame)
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
            setPadding(dp(20, density), dp(28, density), dp(20, density), dp(24, density))
        }

        val headerRow = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            layoutParams = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT,
                LinearLayout.LayoutParams.WRAP_CONTENT
            ).apply { bottomMargin = dp(6, density) }
        }

        val title = TextView(this).apply {
            text = "GenshinBot"
            textSize = 24f
            setTypeface(null, Typeface.BOLD)
            setTextColor(colorGold)
            layoutParams = LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f)
        }
        val versionPill = TextView(this).apply {
            text = "V1.0"
            textSize = 11.5f
            setTypeface(null, Typeface.BOLD)
            setTextColor(colorBlue)
            setPadding(dp(10, density), dp(4, density), dp(10, density), dp(4, density))
            background = makeRoundedBg(colorCard, colorCardBorder, 20f, density)
        }
        headerRow.addView(title)
        headerRow.addView(versionPill)
        content.addView(headerRow)

        val subtitle = TextView(this).apply {
            text = "Trợ lý tự động hóa mượt mà & nhẹ máy"
            textSize = 13f
            setTextColor(colorTextMuted)
            layoutParams = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT,
                LinearLayout.LayoutParams.WRAP_CONTENT
            ).apply { bottomMargin = dp(18, density) }
        }
        content.addView(subtitle)

        val statusCard = createCard(density)
        statusCard.addView(createSectionTitle("TRẠNG THÁI HỆ THỐNG", density))

        val badgeRow = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            layoutParams = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT,
                LinearLayout.LayoutParams.WRAP_CONTENT
            ).apply { topMargin = dp(10, density) }
        }

        overlayBadge = TextView(this).apply {
            textSize = 12f
            setTypeface(null, Typeface.BOLD)
            gravity = Gravity.CENTER
            setPadding(dp(10, density), dp(8, density), dp(10, density), dp(8, density))
            layoutParams = LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f).apply {
                marginEnd = dp(8, density)
            }
            setOnClickListener { switchTab(2, density) }
        }

        accBadge = TextView(this).apply {
            textSize = 12f
            setTypeface(null, Typeface.BOLD)
            gravity = Gravity.CENTER
            setPadding(dp(10, density), dp(8, density), dp(10, density), dp(8, density))
            layoutParams = LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f)
            setOnClickListener { switchTab(2, density) }
        }

        badgeRow.addView(overlayBadge)
        badgeRow.addView(accBadge)
        statusCard.addView(badgeRow)

        statusMessageText = TextView(this).apply {
            text = "Sẵn sàng khởi chạy bong bóng nổi."
            textSize = 12.5f
            setTextColor(colorTextMuted)
            layoutParams = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT,
                LinearLayout.LayoutParams.WRAP_CONTENT
            ).apply { topMargin = dp(10, density) }
        }
        statusCard.addView(statusMessageText)
        content.addView(statusCard)

        val modeCard = createCard(density)
        modeCard.addView(createSectionTitle("CHẾ ĐỘ MẶC ĐỊNH", density))

        modeGroup = RadioGroup(this).apply {
            setPadding(0, dp(8, density), 0, 0)
        }
        val radioTint = ColorStateList(
            arrayOf(intArrayOf(android.R.attr.state_checked), intArrayOf()),
            intArrayOf(colorGold, colorTextMuted)
        )
        MacroMode.entries.forEachIndexed { idx, mode ->
            modeGroup.addView(RadioButton(this).apply {
                id = idx + 1
                text = "[${mode.section.title}] ${mode.label}"
                tag = mode
                textSize = 13.5f
                setTextColor(colorTextPrimary)
                buttonTintList = radioTint
                setPadding(dp(6, density), dp(8, density), dp(6, density), dp(8, density))
            })
        }
        if (MacroMode.entries.isNotEmpty()) modeGroup.check(1)
        modeCard.addView(modeGroup)
        content.addView(modeCard)

        val launchBtn = createStyledButton(
            label = "BẬT BONG BÓNG NỔI",
            bgColor = Color.parseColor("#2563EB"),
            borderColor = colorBlue,
            textColor = Color.WHITE,
            density = density,
            isPrimary = true
        ).apply {
            setOnClickListener {
                if (!hasOverlayPermission()) {
                    statusMessageText.text = "Thiếu quyền Overlay — chuyển sang tab Cài đặt để cấp quyền."
                    statusMessageText.setTextColor(colorWarnText)
                    return@setOnClickListener
                }
                if (!isAccessibilityEnabled()) {
                    statusMessageText.text = "Chưa bật Trợ năng — chuyển sang tab Cài đặt để bật."
                    statusMessageText.setTextColor(colorWarnText)
                    return@setOnClickListener
                }
                val checked = findViewById<RadioButton>(modeGroup.checkedRadioButtonId)
                val selectedMode = (checked?.tag as? MacroMode) ?: MacroMode.DIALOG_SKIP
                val intent = Intent(this@MainActivity, FloatingOverlayService::class.java).apply {
                    putExtra(FloatingOverlayService.EXTRA_MODE, selectedMode.name)
                }
                startService(intent)
                statusMessageText.text = "Đã bật bong bóng nổi (${selectedMode.label}). Vào game để sử dụng."
                statusMessageText.setTextColor(colorSuccessText)
            }
        }
        content.addView(launchBtn)

        scroll.addView(content)
        return scroll
    }

    // ==================== TAB 2: TRA CỨU CATALOG & BÍ CẢNH ====================
    private fun buildCatalogTab(density: Float): LinearLayout {
        val root = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(18, density), dp(26, density), dp(18, density), dp(8, density))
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
            ).apply { bottomMargin = dp(12, density) }
        }

        val title = TextView(this).apply {
            text = "Kho Dữ Liệu"
            textSize = 22f
            setTypeface(null, Typeface.BOLD)
            setTextColor(colorGold)
            layoutParams = LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f)
        }
        catalogCountText = TextView(this).apply {
            textSize = 12f
            setTextColor(colorTextMuted)
        }
        titleRow.addView(title)
        titleRow.addView(catalogCountText)
        root.addView(titleRow)

        // Ô tìm kiếm
        catalogSearchInput = EditText(this).apply {
            hint = "Tìm tên tiếng Việt hoặc English..."
            setHintTextColor(colorTextMuted)
            setTextColor(colorTextPrimary)
            textSize = 13.5f
            isSingleLine = true
            setPadding(dp(14, density), dp(10, density), dp(14, density), dp(10, density))
            background = makeRoundedBg(colorCard, colorCardBorder, 12f, density)
            layoutParams = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT,
                LinearLayout.LayoutParams.WRAP_CONTENT
            ).apply { bottomMargin = dp(10, density) }
            addTextChangedListener(object : TextWatcher {
                override fun beforeTextChanged(s: CharSequence?, start: Int, count: Int, after: Int) {}
                override fun onTextChanged(s: CharSequence?, start: Int, before: Int, count: Int) {
                    catalogSearchQuery = s?.toString()?.trim() ?: ""
                    updateCatalogList()
                }
                override fun afterTextChanged(s: Editable?) {}
            })
        }
        root.addView(catalogSearchInput)

        // Hàng nút lọc 3 mục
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

        // Danh sách hiển thị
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
            textSize = 12.5f
            setTypeface(null, Typeface.BOLD)
            gravity = Gravity.CENTER
            setPadding(dp(8, density), dp(8, density), dp(8, density), dp(8, density))
            layoutParams = LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f).apply {
                if (endMargin > 0) marginEnd = dp(endMargin, density)
            }
            setOnClickListener { onClick() }
        }
    }

    private fun applyCatalogFilter(index: Int, density: Float) {
        catalogFilter = index
        val activeBg = makeRoundedBg(Color.parseColor("#1E293B"), colorGold, 10f, density)
        val inactiveBg = makeRoundedBg(colorCard, colorCardBorder, 10f, density)

        val buttons = listOf(filterTodayBtn, filterMaterialsBtn, filterWoodsBtn)
        buttons.forEachIndexed { idx, btn ->
            val selected = idx == index
            btn.background = if (selected) activeBg else inactiveBg
            btn.setTextColor(if (selected) colorGold else colorTextMuted)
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
            setBackgroundColor(colorCard)
            setPadding(dp(20, density), dp(20, density), dp(20, density), dp(16, density))
        }

        val iconView = ImageView(this).apply {
            layoutParams = LinearLayout.LayoutParams(dp(72, density), dp(72, density)).apply {
                bottomMargin = dp(12, density)
            }
            scaleType = ImageView.ScaleType.FIT_CENTER
            background = makeRoundedBg(Color.parseColor("#0F172A"), colorCardBorder, 14f, density)
            setPadding(dp(8, density), dp(8, density), dp(8, density), dp(8, density))
        }
        CatalogRepository.loadIcon(this, item.iconLocal)?.let { iconView.setImageBitmap(it) }
        box.addView(iconView)

        box.addView(TextView(this).apply {
            text = item.displayName
            textSize = 18f
            setTypeface(null, Typeface.BOLD)
            setTextColor(colorGold)
            gravity = Gravity.CENTER
        })

        if (item.nameVi.isNotBlank() && item.nameEn.isNotBlank() && item.nameVi != item.nameEn) {
            box.addView(TextView(this).apply {
                text = item.nameEn
                textSize = 13f
                setTextColor(colorTextMuted)
                gravity = Gravity.CENTER
                setPadding(0, dp(2, density), 0, dp(10, density))
            })
        }

        val regionsStr = item.regions.joinToString(", ").ifBlank { "Chưa phân vùng" }
        val info = buildString {
            append("Khu vực: $regionsStr\n")
            append("Phân loại: ${formatSubcategory(item.subcategory)}")
            if (item.tags.isNotEmpty()) {
                append("\nTag: ${item.tags.joinToString(", ")}")
            }
        }
        box.addView(TextView(this).apply {
            text = info
            textSize = 13f
            setTextColor(colorTextPrimary)
            layoutParams = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT,
                LinearLayout.LayoutParams.WRAP_CONTENT
            ).apply { topMargin = dp(8, density) }
        })

        AlertDialog.Builder(this)
            .setView(box)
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
                    background = makeRoundedBg(colorCard, colorCardBorder, 12f, density)
                }

                val icon = ImageView(this@MainActivity).apply {
                    layoutParams = LinearLayout.LayoutParams(dp(44, density), dp(44, density)).apply {
                        marginEnd = dp(12, density)
                    }
                    scaleType = ImageView.ScaleType.FIT_CENTER
                    background = makeRoundedBg(Color.parseColor("#0F172A"), colorCardBorder, 10f, density)
                    setPadding(dp(4, density), dp(4, density), dp(4, density), dp(4, density))
                }

                val textCol = LinearLayout(this@MainActivity).apply {
                    orientation = LinearLayout.VERTICAL
                    layoutParams = LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f)
                }

                val titleTv = TextView(this@MainActivity).apply {
                    textSize = 14f
                    setTypeface(null, Typeface.BOLD)
                    setTextColor(colorTextPrimary)
                    maxLines = 1
                }

                val subTv = TextView(this@MainActivity).apply {
                    textSize = 12f
                    setTextColor(colorTextMuted)
                    maxLines = 1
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
            holder.sub.text = if (regionLabel.isNotBlank()) "$regionLabel  •  $subLabel" else subLabel

            holder.icon.tag = item.iconLocal
            holder.icon.setImageDrawable(null)
            if (item.iconLocal.isNotBlank() && !iconExecutor.isShutdown) {
                val path = item.iconLocal
                iconExecutor.execute {
                    val bmp = CatalogRepository.loadIcon(this@MainActivity, path)
                    if (bmp != null) {
                        uiHandler.post {
                            if (holder.icon.tag == path) {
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
            setPadding(dp(20, density), dp(28, density), dp(20, density), dp(24, density))
        }

        val title = TextView(this).apply {
            text = "Cài đặt & Dữ liệu"
            textSize = 22f
            setTypeface(null, Typeface.BOLD)
            setTextColor(colorGold)
            layoutParams = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT,
                LinearLayout.LayoutParams.WRAP_CONTENT
            ).apply { bottomMargin = dp(18, density) }
        }
        content.addView(title)

        val permCard = createCard(density)
        permCard.addView(createSectionTitle("QUYỀN HỆ THỐNG", density))

        permCard.addView(createStyledButton(
            label = "1. Cấp quyền Overlay (Hiển thị nổi)",
            bgColor = Color.parseColor("#1E293B"),
            borderColor = colorCardBorder,
            textColor = colorTextPrimary,
            density = density
        ).apply {
            setOnClickListener {
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.M) {
                    startActivity(
                        Intent(Settings.ACTION_MANAGE_OVERLAY_PERMISSION, Uri.parse("package:$packageName"))
                    )
                }
            }
        })

        permCard.addView(createStyledButton(
            label = "2. Mở cài đặt Trợ năng (Accessibility)",
            bgColor = Color.parseColor("#1E293B"),
            borderColor = colorCardBorder,
            textColor = colorTextPrimary,
            density = density
        ).apply {
            setOnClickListener {
                startActivity(Intent(Settings.ACTION_ACCESSIBILITY_SETTINGS))
            }
        })
        content.addView(permCard)

        val dataCard = createCard(density)
        dataCard.addView(createSectionTitle("DỮ LIỆU & HÌNH ẢNH", density))

        catalogSummaryText = TextView(this).apply {
            textSize = 13f
            setTextColor(colorGold)
            layoutParams = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT,
                LinearLayout.LayoutParams.WRAP_CONTENT
            ).apply { topMargin = dp(8, density) }
        }
        dataCard.addView(catalogSummaryText)

        assetsSummaryText = TextView(this).apply {
            textSize = 12.5f
            setTextColor(colorTextMuted)
            layoutParams = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT,
                LinearLayout.LayoutParams.WRAP_CONTENT
            ).apply {
                topMargin = dp(4, density)
                bottomMargin = dp(8, density)
            }
        }
        dataCard.addView(assetsSummaryText)

        dataCard.addView(createStyledButton(
            label = "+ Thêm ảnh nguyên liệu",
            bgColor = Color.parseColor("#1E293B"),
            borderColor = colorCardBorder,
            textColor = colorTextPrimary,
            density = density
        ).apply {
            setOnClickListener {
                pickingForTree = false
                pickImageLauncher.launch(arrayOf("image/*"))
            }
        })

        dataCard.addView(createStyledButton(
            label = "+ Thêm ảnh cây (chặt gỗ)",
            bgColor = Color.parseColor("#1E293B"),
            borderColor = colorCardBorder,
            textColor = colorTextPrimary,
            density = density
        ).apply {
            setOnClickListener {
                pickingForTree = true
                pickImageLauncher.launch(arrayOf("image/*"))
            }
        })

        dataCard.addView(createStyledButton(
            label = "Xóa danh sách ảnh đã chọn",
            bgColor = Color.parseColor("#2B161B"),
            borderColor = Color.parseColor("#7F1D1D"),
            textColor = colorWarnText,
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
        contactCard.addView(createSectionTitle("GÓP Ý & LIÊN HỆ", density))

        val contactDesc = TextView(this).apply {
            text = "Báo lỗi hoặc đề xuất tính năng mới qua các kênh bên dưới:"
            textSize = 12.5f
            setTextColor(colorTextMuted)
            layoutParams = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT,
                LinearLayout.LayoutParams.WRAP_CONTENT
            ).apply {
                topMargin = dp(6, density)
                bottomMargin = dp(4, density)
            }
        }
        contactCard.addView(contactDesc)

        val row1 = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            layoutParams = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT,
                LinearLayout.LayoutParams.WRAP_CONTENT
            )
        }
        row1.addView(createContactButton("Discord", "#5865F2", density, endMargin = 8) {
            openExternalLink(LINK_DISCORD)
        })
        row1.addView(createContactButton("Facebook", "#1877F2", density) {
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
        row2.addView(createContactButton("TikTok", "#EE1D52", density, endMargin = 8) {
            openExternalLink(LINK_TIKTOK)
        })
        row2.addView(createContactButton("Email", "#D97706", density) {
            openGmailCompose()
        })
        contactCard.addView(row2)

        val versionFooter = TextView(this).apply {
            text = "GenshinBot V1.0"
            textSize = 11.5f
            setTextColor(colorTextMuted)
            gravity = Gravity.CENTER
            layoutParams = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT,
                LinearLayout.LayoutParams.WRAP_CONTENT
            ).apply { topMargin = dp(12, density) }
        }
        contactCard.addView(versionFooter)
        content.addView(contactCard)

        scroll.addView(content)
        return scroll
    }

    // ==================== THANH ĐIỀU HƯỚNG DƯỚI CÙNG ====================
    private fun buildBottomNav(density: Float): LinearLayout {
        val wrapper = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setBackgroundColor(colorNavBg)
        }

        wrapper.addView(View(this).apply {
            setBackgroundColor(colorCardBorder)
            layoutParams = LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, dp(1, density))
        })

        val bar = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            setPadding(dp(12, density), dp(10, density), dp(12, density), dp(12, density))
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
            setPadding(0, dp(10, density), 0, dp(10, density))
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

        val activeBg = makeRoundedBg(Color.parseColor("#1E293B"), colorGold, 12f, density)
        val inactiveBg = makeRoundedBg(Color.TRANSPARENT, Color.TRANSPARENT, 12f, density)

        val navButtons = listOf(navHomeBtn, navCatalogBtn, navSettingsBtn)
        navButtons.forEachIndexed { idx, btn ->
            val selected = idx == index
            btn.background = if (selected) activeBg else inactiveBg
            btn.setTextColor(if (selected) colorGold else colorTextMuted)
        }
    }

    // ==================== HELPER TẠO GIAO DIỆN ====================
    private fun createCard(density: Float): LinearLayout {
        return LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(16, density), dp(16, density), dp(16, density), dp(16, density))
            background = makeRoundedBg(colorCard, colorCardBorder, 16f, density)
            layoutParams = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT,
                LinearLayout.LayoutParams.WRAP_CONTENT
            ).apply { bottomMargin = dp(16, density) }
        }
    }

    private fun createSectionTitle(text: String, density: Float): TextView {
        return TextView(this).apply {
            this.text = text
            textSize = 11.5f
            letterSpacing = 0.08f
            setTypeface(null, Typeface.BOLD)
            setTextColor(colorGold)
        }
    }

    private fun createStyledButton(
        label: String,
        bgColor: Int,
        borderColor: Int,
        textColor: Int,
        density: Float,
        isPrimary: Boolean = false
    ): TextView {
        return TextView(this).apply {
            text = label
            textSize = if (isPrimary) 14.5f else 13.5f
            setTypeface(null, Typeface.BOLD)
            setTextColor(textColor)
            gravity = Gravity.CENTER
            setPadding(dp(14, density), dp(if (isPrimary) 14 else 12, density), dp(14, density), dp(if (isPrimary) 14 else 12, density))
            background = makeRoundedBg(bgColor, borderColor, 12f, density)
            layoutParams = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT,
                LinearLayout.LayoutParams.WRAP_CONTENT
            ).apply { topMargin = dp(10, density) }
        }
    }

    private fun createContactButton(
        label: String,
        accentHex: String,
        density: Float,
        endMargin: Int = 0,
        onClick: () -> Unit
    ): TextView {
        val accent = Color.parseColor(accentHex)
        return TextView(this).apply {
            text = label
            textSize = 13f
            setTypeface(null, Typeface.BOLD)
            setTextColor(colorTextPrimary)
            gravity = Gravity.CENTER
            setPadding(dp(10, density), dp(11, density), dp(10, density), dp(11, density))
            background = makeRoundedBg(Color.parseColor("#1E293B"), accent, 12f, density)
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
            putExtra(Intent.EXTRA_SUBJECT, "Góp ý GenshinBot V1.0")
        }
        runCatching {
            startActivity(gmailIntent)
        }.onFailure {
            val fallbackIntent = Intent(Intent.ACTION_SENDTO).apply {
                data = Uri.parse("mailto:$CONTACT_EMAIL")
                putExtra(Intent.EXTRA_SUBJECT, "Góp ý GenshinBot V1.0")
            }
            runCatching {
                startActivity(fallbackIntent)
            }.onFailure {
                statusMessageText.text = "Không tìm thấy ứng dụng Gmail hoặc Email."
            }
        }
    }

    private fun makeRoundedBg(fillColor: Int, strokeColor: Int, radiusDp: Float, density: Float): GradientDrawable {
        return GradientDrawable().apply {
            cornerRadius = radiusDp * density
            setColor(fillColor)
            if (strokeColor != Color.TRANSPARENT) {
                setStroke(dp(1, density), strokeColor)
            }
        }
    }

    private fun dp(value: Int, density: Float): Int = (value * density).toInt()

    // ==================== LOADER LÚC MỞ APP ====================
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
            setPadding(dp(24, density), dp(24, density), dp(24, density), dp(22, density))
            background = makeRoundedBg(Color.parseColor("#0F172A"), colorCardBorder, 18f, density)
            layoutParams = FrameLayout.LayoutParams(
                dp(300, density),
                FrameLayout.LayoutParams.WRAP_CONTENT,
                Gravity.CENTER
            )
        }

        val loaderTitle = TextView(this).apply {
            text = "GenshinBot Loader"
            textSize = 20f
            setTypeface(null, Typeface.BOLD)
            setTextColor(colorGold)
        }
        card.addView(loaderTitle)

        val loaderSub = TextView(this).apply {
            text = "Khởi tạo hệ thống"
            textSize = 13.5f
            setTextColor(colorTextMuted)
            setPadding(0, dp(4, density), 0, dp(10, density))
        }
        card.addView(loaderSub)

        val accentLine = View(this).apply {
            background = GradientDrawable(
                GradientDrawable.Orientation.LEFT_RIGHT,
                intArrayOf(colorGold, colorBlue)
            ).apply { cornerRadius = 4 * density }
            layoutParams = LinearLayout.LayoutParams(dp(72, density), dp(3, density)).apply {
                bottomMargin = dp(18, density)
            }
        }
        card.addView(accentLine)

        val spinner = ProgressBar(this).apply {
            indeterminateTintList = ColorStateList.valueOf(colorGold)
            layoutParams = LinearLayout.LayoutParams(dp(44, density), dp(44, density)).apply {
                bottomMargin = dp(18, density)
            }
        }
        card.addView(spinner)

        val moduleText = TextView(this).apply {
            text = "Đang tải module... 0%"
            textSize = 12.5f
            setTextColor(colorTextPrimary)
            gravity = Gravity.START
            layoutParams = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT,
                LinearLayout.LayoutParams.WRAP_CONTENT
            ).apply { bottomMargin = dp(8, density) }
        }
        card.addView(moduleText)

        val barHolder = FrameLayout(this).apply {
            layoutParams = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT,
                dp(16, density)
            )
            background = makeRoundedBg(Color.parseColor("#111827"), colorCardBorder, 8f, density)
        }

        val barFill = View(this).apply {
            background = GradientDrawable(
                GradientDrawable.Orientation.LEFT_RIGHT,
                intArrayOf(colorBlue, colorGold)
            ).apply { cornerRadius = 8 * density }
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
        val density = resources.displayMetrics.density
        val overlayOk = hasOverlayPermission()
        val accOk = isAccessibilityEnabled()

        overlayBadge.text = if (overlayOk) "Overlay: Đã cấp" else "Overlay: Chưa cấp"
        overlayBadge.setTextColor(if (overlayOk) colorSuccessText else colorWarnText)
        overlayBadge.background = makeRoundedBg(
            if (overlayOk) colorSuccessBg else colorWarnBg,
            if (overlayOk) colorSuccessText else colorWarnText,
            10f,
            density
        )

        accBadge.text = if (accOk) "Trợ năng: Đã bật" else "Trợ năng: Chưa bật"
        accBadge.setTextColor(if (accOk) colorSuccessText else colorWarnText)
        accBadge.background = makeRoundedBg(
            if (accOk) colorSuccessBg else colorWarnBg,
            if (accOk) colorSuccessText else colorWarnText,
            10f,
            density
        )

        refreshAssetsSummary()
    }

    override fun onDestroy() {
        uiHandler.removeCallbacksAndMessages(null)
        iconExecutor.shutdownNow()
        super.onDestroy()
    }

    private fun refreshAssetsSummary() {
        val prefs = getSharedPreferences(PREFS_ASSETS, MODE_PRIVATE)
        val mats = prefs.getStringSet(KEY_MATERIAL_IMAGES, emptySet())?.size ?: 0
        val trees = prefs.getStringSet(KEY_TREE_IMAGES, emptySet())?.size ?: 0
        catalogSummaryText.text = "Catalog JSON: $materialCatalogCount nguyên liệu  •  $woodCatalogCount loại gỗ"
        assetsSummaryText.text = "Ảnh đã lưu: $mats nguyên liệu  •  $trees cây"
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

        private const val LINK_DISCORD = "https://discord.gg/usagdva9"
        private const val LINK_FACEBOOK = "https://www.facebook.com/share/19y54EsyEA/"
        private const val LINK_TIKTOK = "https://www.tiktok.com/@dainne1412"
        private const val CONTACT_EMAIL = "dainnn1412@gmail.com"
    }
}