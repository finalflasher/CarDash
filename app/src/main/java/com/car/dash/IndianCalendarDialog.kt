package com.car.dash

import android.app.Dialog
import android.content.Context
import android.graphics.Color
import android.graphics.drawable.ColorDrawable
import android.graphics.drawable.GradientDrawable
import android.text.TextUtils
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.view.Window
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import java.text.SimpleDateFormat
import java.util.Calendar
import java.util.Locale

data class IndianHoliday(val day: Int, val name: String, val isNational: Boolean = false)

/**
 * Apple-style Frosted Glass Interactive Calendar Panel with Indian Holidays & Festivals (2025-2027).
 * Left pane: navigable month grid with marked holiday dots.
 * Right pane: clean side list of all holidays & festivals for the selected month.
 */
object IndianCalendarDialog {

    // Map of "YYYY-MM" -> List<IndianHoliday>
    private val holidaysByMonth: Map<String, List<IndianHoliday>> = mapOf(
        // 2025
        "2025-01" to listOf(IndianHoliday(1, "New Year's Day"), IndianHoliday(13, "Lohri"), IndianHoliday(14, "Makar Sankranti / Pongal"), IndianHoliday(26, "Republic Day", true)),
        "2025-02" to listOf(IndianHoliday(2, "Basant Panchami"), IndianHoliday(26, "Maha Shivratri")),
        "2025-03" to listOf(IndianHoliday(13, "Holika Dahan"), IndianHoliday(14, "Holi", true), IndianHoliday(30, "Gudi Padwa / Ugadi"), IndianHoliday(31, "Eid-ul-Fitr", true)),
        "2025-04" to listOf(IndianHoliday(6, "Ram Navami"), IndianHoliday(10, "Mahavir Jayanti"), IndianHoliday(13, "Baisakhi"), IndianHoliday(14, "Ambedkar Jayanti"), IndianHoliday(18, "Good Friday")),
        "2025-05" to listOf(IndianHoliday(12, "Buddha Purnima")),
        "2025-06" to listOf(IndianHoliday(7, "Eid-ul-Adha (Bakrid)")),
        "2025-07" to listOf(IndianHoliday(6, "Muharram")),
        "2025-08" to listOf(IndianHoliday(9, "Raksha Bandhan"), IndianHoliday(15, "Independence Day", true), IndianHoliday(16, "Janmashtami"), IndianHoliday(27, "Ganesh Chaturthi")),
        "2025-09" to listOf(IndianHoliday(5, "Onam / Milad-un-Nabi"), IndianHoliday(22, "Navratri Begins")),
        "2025-10" to listOf(IndianHoliday(2, "Gandhi Jayanti & Dussehra", true), IndianHoliday(10, "Karwa Chauth"), IndianHoliday(18, "Dhanteras"), IndianHoliday(20, "Diwali", true), IndianHoliday(22, "Govardhan Puja"), IndianHoliday(23, "Bhai Dooj"), IndianHoliday(27, "Chhath Puja")),
        "2025-11" to listOf(IndianHoliday(5, "Guru Nanak Jayanti")),
        "2025-12" to listOf(IndianHoliday(25, "Christmas Day", true)),

        // 2026
        "2026-01" to listOf(IndianHoliday(1, "New Year's Day"), IndianHoliday(13, "Lohri"), IndianHoliday(14, "Makar Sankranti / Pongal"), IndianHoliday(23, "Basant Panchami"), IndianHoliday(26, "Republic Day", true)),
        "2026-02" to listOf(IndianHoliday(15, "Maha Shivratri")),
        "2026-03" to listOf(IndianHoliday(3, "Holika Dahan"), IndianHoliday(4, "Holi", true), IndianHoliday(19, "Gudi Padwa / Ugadi"), IndianHoliday(21, "Eid-ul-Fitr", true), IndianHoliday(26, "Ram Navami"), IndianHoliday(31, "Mahavir Jayanti")),
        "2026-04" to listOf(IndianHoliday(3, "Good Friday"), IndianHoliday(14, "Ambedkar Jayanti / Baisakhi")),
        "2026-05" to listOf(IndianHoliday(1, "Buddha Purnima"), IndianHoliday(27, "Eid-ul-Adha (Bakrid)")),
        "2026-06" to listOf(IndianHoliday(26, "Muharram")),
        "2026-07" to listOf(IndianHoliday(29, "Guru Purnima")),
        "2026-08" to listOf(IndianHoliday(15, "Independence Day", true), IndianHoliday(26, "Onam / Milad-un-Nabi"), IndianHoliday(28, "Raksha Bandhan")),
        "2026-09" to listOf(IndianHoliday(4, "Janmashtami"), IndianHoliday(14, "Ganesh Chaturthi")),
        "2026-10" to listOf(IndianHoliday(2, "Gandhi Jayanti", true), IndianHoliday(11, "Navratri Begins"), IndianHoliday(20, "Dussehra", true), IndianHoliday(29, "Karwa Chauth")),
        "2026-11" to listOf(IndianHoliday(6, "Dhanteras"), IndianHoliday(8, "Diwali", true), IndianHoliday(9, "Govardhan Puja"), IndianHoliday(11, "Bhai Dooj"), IndianHoliday(15, "Chhath Puja"), IndianHoliday(24, "Guru Nanak Jayanti")),
        "2026-12" to listOf(IndianHoliday(25, "Christmas Day", true)),

        // 2027
        "2027-01" to listOf(IndianHoliday(1, "New Year's Day"), IndianHoliday(13, "Lohri"), IndianHoliday(14, "Makar Sankranti / Pongal"), IndianHoliday(26, "Republic Day", true)),
        "2027-02" to listOf(IndianHoliday(11, "Basant Panchami")),
        "2027-03" to listOf(IndianHoliday(6, "Maha Shivratri"), IndianHoliday(10, "Eid-ul-Fitr", true), IndianHoliday(21, "Holika Dahan"), IndianHoliday(22, "Holi", true), IndianHoliday(26, "Good Friday")),
        "2027-04" to listOf(IndianHoliday(8, "Gudi Padwa / Ugadi"), IndianHoliday(14, "Ambedkar Jayanti / Baisakhi"), IndianHoliday(15, "Ram Navami"), IndianHoliday(19, "Mahavir Jayanti")),
        "2027-05" to listOf(IndianHoliday(17, "Eid-ul-Adha (Bakrid)"), IndianHoliday(20, "Buddha Purnima")),
        "2027-06" to listOf(IndianHoliday(16, "Muharram")),
        "2027-08" to listOf(IndianHoliday(15, "Independence Day", true), IndianHoliday(17, "Raksha Bandhan"), IndianHoliday(25, "Janmashtami")),
        "2027-09" to listOf(IndianHoliday(4, "Ganesh Chaturthi"), IndianHoliday(13, "Onam")),
        "2027-10" to listOf(IndianHoliday(2, "Gandhi Jayanti", true), IndianHoliday(9, "Dussehra", true), IndianHoliday(18, "Karwa Chauth"), IndianHoliday(27, "Dhanteras"), IndianHoliday(29, "Diwali", true), IndianHoliday(30, "Govardhan Puja"), IndianHoliday(31, "Bhai Dooj")),
        "2027-11" to listOf(IndianHoliday(4, "Chhath Puja"), IndianHoliday(14, "Guru Nanak Jayanti")),
        "2027-12" to listOf(IndianHoliday(25, "Christmas Day", true))
    )

    private fun getHolidaysForMonth(year: Int, monthZeroBased: Int): List<IndianHoliday> {
        val key = String.format(Locale.US, "%04d-%02d", year, monthZeroBased + 1)
        holidaysByMonth[key]?.let { return it }
        // Fixed-date national fallback for any other year
        return when (monthZeroBased) {
            0 -> listOf(IndianHoliday(1, "New Year's Day"), IndianHoliday(14, "Makar Sankranti"), IndianHoliday(26, "Republic Day", true))
            3 -> listOf(IndianHoliday(14, "Ambedkar Jayanti"))
            7 -> listOf(IndianHoliday(15, "Independence Day", true))
            9 -> listOf(IndianHoliday(2, "Gandhi Jayanti", true))
            11 -> listOf(IndianHoliday(25, "Christmas Day", true))
            else -> emptyList()
        }
    }

    fun show(ctx: Context) {
        val dlg = Dialog(ctx)
        dlg.requestWindowFeature(Window.FEATURE_NO_TITLE)
        dlg.window?.setBackgroundDrawable(ColorDrawable(Color.TRANSPARENT))
        AppConfig.styleDialogWindow(dlg.window)

        val p = AppConfig.getPalette(ctx)
        val tfBold = AppConfig.getTypeface(ctx, extraBold = true)
        val tfReg = AppConfig.getTypeface(ctx, extraBold = false)

        val today = Calendar.getInstance()
        val displayCal = Calendar.getInstance().apply { set(Calendar.DAY_OF_MONTH, 1) }

        val root = LinearLayout(ctx).apply {
            orientation = LinearLayout.HORIZONTAL
            background = GradientDrawable(
                GradientDrawable.Orientation.TOP_BOTTOM,
                if (p.isDark) intArrayOf(0xF5252A34.toInt(), 0xF51A1E26.toInt())
                else intArrayOf(0xF8FFFFFF.toInt(), 0xF5EEF2F8.toInt())
            ).apply {
                cornerRadius = AppConfig.dp(ctx, 24, false).toFloat()
            }
            val pad = AppConfig.dp(ctx, 18, false)
            setPadding(pad, pad, pad, pad)
        }

        // Left Pane: Header + Calendar Grid
        val leftPane = LinearLayout(ctx).apply { orientation = LinearLayout.VERTICAL }
        val headerRow = LinearLayout(ctx).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
        }
        val monthTitle = TextView(ctx).apply {
            textSize = AppConfig.sp(ctx, 16f)
            typeface = tfBold
            setTextColor(p.textPrimary)
        }
        fun navPill(label: String, onTap: () -> Unit): TextView = TextView(ctx).apply {
            text = label
            gravity = Gravity.CENTER
            textSize = AppConfig.sp(ctx, 14f)
            typeface = tfBold
            setTextColor(p.textPrimary)
            background = AppConfig.roundedBg(ctx, if (p.isDark) 0x28FFFFFF else 0x160F172A, 999)
            setPadding(AppConfig.dp(ctx, 12, false), AppConfig.dp(ctx, 6, false), AppConfig.dp(ctx, 12, false), AppConfig.dp(ctx, 6, false))
            setOnClickListener { onTap() }
        }

        val gridContainer = LinearLayout(ctx).apply { orientation = LinearLayout.VERTICAL }
        val holidaysListBox = LinearLayout(ctx).apply { orientation = LinearLayout.VERTICAL }
        val holidaysHeader = TextView(ctx).apply {
            text = "Holidays & Festivals"
            textSize = AppConfig.sp(ctx, 13.5f)
            typeface = tfBold
            setTextColor(p.textPrimary)
        }

        fun renderMonth() {
            val year = displayCal.get(Calendar.YEAR)
            val month = displayCal.get(Calendar.MONTH)
            val fmt = SimpleDateFormat("MMMM yyyy", Locale.US)
            monthTitle.text = fmt.format(displayCal.time)

            val monthHolidays = getHolidaysForMonth(year, month)
            val holidayMap = monthHolidays.associateBy { it.day }

            gridContainer.removeAllViews()
            // Weekday header
            val dowRow = LinearLayout(ctx).apply { orientation = LinearLayout.HORIZONTAL }
            listOf("Sun", "Mon", "Tue", "Wed", "Thu", "Fri", "Sat").forEachIndexed { idx, dName ->
                dowRow.addView(TextView(ctx).apply {
                    text = dName
                    gravity = Gravity.CENTER
                    textSize = AppConfig.sp(ctx, 11f)
                    typeface = tfBold
                    setTextColor(if (idx == 0) 0xFFF87171.toInt() else p.textSecondary)
                }, LinearLayout.LayoutParams(0, AppConfig.dp(ctx, 24, false), 1f))
            }
            gridContainer.addView(dowRow)

            val firstDow = displayCal.get(Calendar.DAY_OF_WEEK) - 1 // 0=Sun..6=Sat
            val maxDays = displayCal.getActualMaximum(Calendar.DAY_OF_MONTH)
            var dayNum = 1
            for (week in 0 until 6) {
                if (dayNum > maxDays) break
                val row = LinearLayout(ctx).apply { orientation = LinearLayout.HORIZONTAL }
                for (dow in 0 until 7) {
                    val cell = LinearLayout(ctx).apply {
                        orientation = LinearLayout.VERTICAL
                        gravity = Gravity.CENTER
                        setPadding(0, AppConfig.dp(ctx, 3, false), 0, AppConfig.dp(ctx, 3, false))
                    }
                    if ((week == 0 && dow < firstDow) || dayNum > maxDays) {
                        row.addView(cell, LinearLayout.LayoutParams(0, AppConfig.dp(ctx, 40, false), 1f))
                    } else {
                        val curDay = dayNum
                        val isToday = (year == today.get(Calendar.YEAR) && month == today.get(Calendar.MONTH) && curDay == today.get(Calendar.DAY_OF_MONTH))
                        val hol = holidayMap[curDay]

                        val numTv = TextView(ctx).apply {
                            text = curDay.toString()
                            gravity = Gravity.CENTER
                            textSize = AppConfig.sp(ctx, 13f)
                            typeface = if (isToday || hol != null) tfBold else tfReg
                            setTextColor(
                                when {
                                    isToday -> p.onPrimary
                                    hol != null -> if (hol.isNational) 0xFFF87171.toInt() else 0xFFFBBF24.toInt()
                                    dow == 0 -> 0xFFF87171.toInt()
                                    else -> p.textPrimary
                                }
                            )
                            if (isToday) {
                                background = AppConfig.roundedBg(ctx, p.primary, 999)
                            }
                        }
                        val sz = AppConfig.dp(ctx, 28, false)
                        cell.addView(numTv, LinearLayout.LayoutParams(sz, sz))

                        val dot = View(ctx).apply {
                            visibility = if (hol != null) View.VISIBLE else View.INVISIBLE
                            background = GradientDrawable().apply {
                                shape = GradientDrawable.OVAL
                                setColor(if (hol?.isNational == true) 0xFFEF4444.toInt() else 0xFFF59E0B.toInt())
                            }
                        }
                        val dSz = AppConfig.dp(ctx, 5, false)
                        cell.addView(dot, LinearLayout.LayoutParams(dSz, dSz).apply { topMargin = AppConfig.dp(ctx, 2, false) })
                        row.addView(cell, LinearLayout.LayoutParams(0, AppConfig.dp(ctx, 40, false), 1f))
                        dayNum++
                    }
                }
                gridContainer.addView(row)
            }

            // Right Pane: Side Holiday & Festival List
            holidaysListBox.removeAllViews()
            if (monthHolidays.isEmpty()) {
                holidaysListBox.addView(TextView(ctx).apply {
                    text = "No major holidays this month"
                    textSize = AppConfig.sp(ctx, 12f)
                    typeface = tfReg
                    setTextColor(p.textSecondary)
                    setPadding(0, AppConfig.dp(ctx, 8, false), 0, 0)
                })
            } else {
                val shortMon = SimpleDateFormat("MMM", Locale.US).format(displayCal.time)
                monthHolidays.forEach { h ->
                    val itemRow = LinearLayout(ctx).apply {
                        orientation = LinearLayout.HORIZONTAL
                        gravity = Gravity.CENTER_VERTICAL
                        background = AppConfig.roundedBg(ctx, if (p.isDark) 0x1AFFFFFF else 0x100F172A, 14)
                        val ph = AppConfig.dp(ctx, 10, false)
                        val pv = AppConfig.dp(ctx, 7, false)
                        setPadding(ph, pv, ph, pv)
                    }
                    val dateBadge = TextView(ctx).apply {
                        text = "${h.day} $shortMon"
                        textSize = AppConfig.sp(ctx, 11f)
                        typeface = tfBold
                        setTextColor(if (h.isNational) 0xFFF87171.toInt() else 0xFFFBBF24.toInt())
                    }
                    val nameTv = TextView(ctx).apply {
                        text = h.name
                        textSize = AppConfig.sp(ctx, 12.5f)
                        typeface = tfBold
                        setTextColor(p.textPrimary)
                        maxLines = 2
                        ellipsize = TextUtils.TruncateAt.END
                    }
                    itemRow.addView(dateBadge, LinearLayout.LayoutParams(AppConfig.dp(ctx, 50, false), -2).apply { marginEnd = AppConfig.dp(ctx, 8, false) })
                    itemRow.addView(nameTv, LinearLayout.LayoutParams(0, -2, 1f))
                    holidaysListBox.addView(itemRow, LinearLayout.LayoutParams(-1, -2).apply { bottomMargin = AppConfig.dp(ctx, 6, false) })
                }
            }
        }

        val btnPrev = navPill("‹") {
            displayCal.add(Calendar.MONTH, -1)
            renderMonth()
        }
        val btnToday = navPill("Today") {
            displayCal.set(today.get(Calendar.YEAR), today.get(Calendar.MONTH), 1)
            renderMonth()
        }
        val btnNext = navPill("›") {
            displayCal.add(Calendar.MONTH, 1)
            renderMonth()
        }

        headerRow.addView(monthTitle, LinearLayout.LayoutParams(0, -2, 1f))
        headerRow.addView(btnPrev, LinearLayout.LayoutParams(-2, -2).apply { marginEnd = AppConfig.dp(ctx, 6, false) })
        headerRow.addView(btnToday, LinearLayout.LayoutParams(-2, -2).apply { marginEnd = AppConfig.dp(ctx, 6, false) })
        headerRow.addView(btnNext, LinearLayout.LayoutParams(-2, -2))

        leftPane.addView(headerRow, LinearLayout.LayoutParams(-1, -2).apply { bottomMargin = AppConfig.dp(ctx, 12, false) })
        leftPane.addView(gridContainer, LinearLayout.LayoutParams(-1, -2))

        // Vertical subtle divider
        val div = View(ctx).apply {
            setBackgroundColor(if (p.isDark) 0x1EFFFFFF else 0x180F172A)
        }

        // Right Pane: Holidays & Festivals + Close pill
        val rightPane = LinearLayout(ctx).apply { orientation = LinearLayout.VERTICAL }
        val rightTop = LinearLayout(ctx).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
        }
        val btnClose = navPill("✕") { dlg.dismiss() }
        rightTop.addView(holidaysHeader, LinearLayout.LayoutParams(0, -2, 1f))
        rightTop.addView(btnClose, LinearLayout.LayoutParams(-2, -2))

        val holScroll = ScrollView(ctx).apply {
            isVerticalScrollBarEnabled = false
            addView(holidaysListBox, ViewGroup.LayoutParams(-1, -2))
        }
        rightPane.addView(rightTop, LinearLayout.LayoutParams(-1, -2).apply { bottomMargin = AppConfig.dp(ctx, 10, false) })
        rightPane.addView(holScroll, LinearLayout.LayoutParams(-1, AppConfig.dp(ctx, 250, false)))

        root.addView(leftPane, LinearLayout.LayoutParams(0, -2, 1.25f))
        root.addView(div, LinearLayout.LayoutParams(AppConfig.dp(ctx, 1, false), -1).apply {
            marginStart = AppConfig.dp(ctx, 14, false)
            marginEnd = AppConfig.dp(ctx, 14, false)
        })
        root.addView(rightPane, LinearLayout.LayoutParams(0, -2, 1.0f))

        renderMonth()

        dlg.setContentView(root)
        dlg.show()
        val dm = ctx.resources.displayMetrics
        val targetW = (dm.widthPixels * 0.72f).toInt().coerceAtLeast(AppConfig.dp(ctx, 580, false))
        dlg.window?.setLayout(targetW, ViewGroup.LayoutParams.WRAP_CONTENT)
    }
}
