@file:androidx.compose.runtime.NoLiveLiterals

package com.strictrecords.app

import android.app.Activity
import android.app.AlertDialog
import android.graphics.BitmapFactory
import android.graphics.Color
import android.graphics.drawable.GradientDrawable
import android.os.Bundle
import android.util.TypedValue
import android.view.Gravity
import android.view.ViewGroup
import android.widget.HorizontalScrollView
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import java.io.File
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import java.util.TimeZone

/**
 * Full-screen secondary page for Health Eye Capture Gallery.
 * Displays actual locally stored screenshots with source & date/status filters,
 * downsampled thumbnails, and read-only full-resolution inspection.
 */
class HealthEyeGalleryActivity : Activity() {

    private var selectedSource = "ALL" // ALL, MI_FITNESS, SWEATCOIN, HYDRATION
    private var selectedScope = "TODAY" // TODAY, HISTORY, PENDING, UPLOADED
    private lateinit var gridContainer: LinearLayout
    private lateinit var headerSubtitleTv: TextView
    private lateinit var sourceChipRow: LinearLayout
    private lateinit var scopeChipRow: LinearLayout

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        val root = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setBackgroundColor(Color.parseColor("#07180E"))
            layoutParams = ViewGroup.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.MATCH_PARENT
            )
        }

        val todayIso = SimpleDateFormat("yyyy-MM-dd", Locale.US).apply {
            timeZone = TimeZone.getDefault()
        }.format(Date())

        root.addView(
            StrictRecordsDesignSystem.srPageHeader(
                context = this,
                title = "Health Eye Gallery",
                subtitle = "Today's collection: $todayIso",
                onBack = { finish() }
            )
        )

        headerSubtitleTv = TextView(this).apply {
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 12f)
            setTextColor(Color.parseColor("#91A99A"))
            setPadding(dp(16), dp(6), dp(16), dp(4))
        }
        root.addView(headerSubtitleTv)

        sourceChipRow = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            setPadding(dp(14), dp(4), dp(14), dp(4))
        }
        root.addView(HorizontalScrollView(this).apply {
            isHorizontalScrollBarEnabled = false
            addView(sourceChipRow)
        })

        scopeChipRow = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            setPadding(dp(14), dp(2), dp(14), dp(8))
        }
        root.addView(HorizontalScrollView(this).apply {
            isHorizontalScrollBarEnabled = false
            addView(scopeChipRow)
        })

        val scroll = ScrollView(this).apply {
            layoutParams = LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                0,
                1f
            )
        }
        gridContainer = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(14), dp(6), dp(14), dp(24))
        }
        scroll.addView(gridContainer)
        root.addView(scroll)

        setContentView(root)
        renderFilters()
        renderGallery()
    }

    private fun renderFilters() {
        sourceChipRow.removeAllViews()
        listOf(
            "ALL" to "All",
            "MI_FITNESS" to "Mi Fitness",
            "SWEATCOIN" to "Sweatcoin",
            "HYDRATION" to "Hydration"
        ).forEach { (key, label) ->
            sourceChipRow.addView(makeChip(label, selectedSource == key) {
                selectedSource = key
                renderFilters()
                renderGallery()
            })
        }

        scopeChipRow.removeAllViews()
        listOf(
            "TODAY" to "Today",
            "HISTORY" to "Previous Dates",
            "PENDING" to "Upload Pending",
            "UPLOADED" to "Uploaded"
        ).forEach { (key, label) ->
            scopeChipRow.addView(makeChip(label, selectedScope == key) {
                selectedScope = key
                renderFilters()
                renderGallery()
            })
        }
    }

    private fun makeChip(label: String, selected: Boolean, onClick: () -> Unit): TextView {
        return TextView(this).apply {
            text = label
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 12f)
            typeface = EverydayTropicalTheme.sansBold(this@HealthEyeGalleryActivity)
            setTextColor(Color.parseColor(if (selected) "#07180E" else "#E4EDE4"))
            setPadding(dp(12), dp(6), dp(12), dp(6))
            background = GradientDrawable().apply {
                cornerRadius = dp(99).toFloat()
                setColor(Color.parseColor(if (selected) "#82C77D" else "#0F291C"))
                setStroke(dp(1), Color.parseColor(if (selected) "#B5E7A0" else "#214B2F"))
            }
            layoutParams = LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT,
                ViewGroup.LayoutParams.WRAP_CONTENT
            ).apply { rightMargin = dp(8) }
            setOnClickListener { onClick() }
        }
    }

    private fun renderGallery() {
        gridContainer.removeAllViews()
        val todayIso = SimpleDateFormat("yyyy-MM-dd", Locale.US).apply {
            timeZone = TimeZone.getDefault()
        }.format(Date())

        val allItems = runCatching {
            HealthCaptureUploadManager.getAllCaptures(this)
        }.getOrDefault(emptyList())

        val filtered = allItems.filter { item ->
            val srcMatch = when (selectedSource) {
                "MI_FITNESS" -> item.sourceApp.equals("MI_FITNESS", ignoreCase = true)
                "SWEATCOIN" -> item.sourceApp.equals("SWEATCOIN", ignoreCase = true)
                "HYDRATION" -> item.sourceApp.equals("HYDRATION", ignoreCase = true)
                else -> true
            }
            val isToday = item.isCapturedOnDate(todayIso)
            val isPending = !item.status.equals("UPLOADED", ignoreCase = true) &&
                !item.status.equals("SYNCED", ignoreCase = true) &&
                !item.status.equals("ANALYZED", ignoreCase = true)
            val scopeMatch = when (selectedScope) {
                "TODAY" -> isToday
                "HISTORY" -> !isToday
                "PENDING" -> isPending
                "UPLOADED" -> !isPending
                else -> true
            }
            srcMatch && scopeMatch
        }

        val todayTotal = allItems.count { it.isCapturedOnDate(todayIso) }
        headerSubtitleTv.text = "Captured today: $todayTotal  ·  Total stored: ${allItems.size}  ·  Showing: ${filtered.size}"

        if (filtered.isEmpty()) {
            gridContainer.addView(TextView(this).apply {
                text = if (selectedScope == "TODAY") {
                    "No screenshots captured today."
                } else {
                    "No screenshots match the selected filters."
                }
                setTextSize(TypedValue.COMPLEX_UNIT_SP, 14f)
                setTextColor(Color.parseColor("#91A99A"))
                gravity = Gravity.CENTER
                setPadding(dp(16), dp(36), dp(16), dp(36))
            })
            return
        }

        // 2-column responsive thumbnail grid
        filtered.chunked(2).forEach { pair ->
            val row = LinearLayout(this).apply {
                orientation = LinearLayout.HORIZONTAL
                layoutParams = LinearLayout.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT,
                    ViewGroup.LayoutParams.WRAP_CONTENT
                ).apply { bottomMargin = dp(10) }
            }
            pair.forEachIndexed { idx, item ->
                row.addView(buildThumbnailCard(item).apply {
                    layoutParams = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f).apply {
                        if (idx == 0 && pair.size > 1) rightMargin = dp(8)
                    }
                })
            }
            if (pair.size == 1) {
                row.addView(LinearLayout(this).apply {
                    layoutParams = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f)
                })
            }
            gridContainer.addView(row)
        }
    }

    private fun buildThumbnailCard(item: HealthCaptureUploadManager.CaptureItem): LinearLayout {
        val card = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            val pad = dp(10)
            setPadding(pad, pad, pad, pad)
            background = GradientDrawable().apply {
                cornerRadius = dp(14).toFloat()
                setColor(Color.parseColor("#0F291C"))
                setStroke(dp(1), Color.parseColor("#214B2F"))
            }
        }

        val file = File(item.filePath)
        if (file.isFile && file.length() > 0L) {
            val bmp = decodeThumbnail(file, 320, 320)
            if (bmp != null) {
                card.addView(ImageView(this).apply {
                    setImageBitmap(bmp)
                    scaleType = ImageView.ScaleType.CENTER_CROP
                    layoutParams = LinearLayout.LayoutParams(
                        ViewGroup.LayoutParams.MATCH_PARENT,
                        dp(132)
                    ).apply { bottomMargin = dp(8) }
                })
            } else {
                addUnavailablePlaceholder(card)
            }
        } else {
            addUnavailablePlaceholder(card)
        }

        card.addView(TextView(this).apply {
            text = "${item.sourceApp} · ${item.captureDateDisplay}"
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 12f)
            typeface = EverydayTropicalTheme.sansBold(this@HealthEyeGalleryActivity)
            setTextColor(Color.parseColor("#E4EDE4"))
        })
        card.addView(TextView(this).apply {
            val timeStr = SimpleDateFormat("hh:mm a", Locale.US).apply {
                timeZone = TimeZone.getDefault()
            }.format(Date(item.capturedAtMs))
            text = "$timeStr · ${item.status}"
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 11f)
            setTextColor(Color.parseColor("#91A99A"))
            setPadding(0, dp(2), 0, 0)
        })

        card.setOnClickListener { openFullPreview(item) }
        return card
    }

    private fun addUnavailablePlaceholder(parent: LinearLayout) {
        parent.addView(TextView(this).apply {
            text = "File unavailable — reconciliation required"
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 11.5f)
            setTextColor(Color.parseColor("#D9B56D"))
            gravity = Gravity.CENTER
            setPadding(dp(8), dp(24), dp(8), dp(24))
            background = GradientDrawable().apply {
                cornerRadius = dp(10).toFloat()
                setColor(Color.parseColor("#092014"))
            }
            layoutParams = LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                dp(132)
            ).apply { bottomMargin = dp(8) }
        })
    }

    private fun openFullPreview(item: HealthCaptureUploadManager.CaptureItem) {
        val box = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            val pad = dp(14)
            setPadding(pad, pad, pad, pad)
            setBackgroundColor(Color.parseColor("#092014"))
        }
        val file = File(item.filePath)
        if (file.isFile && file.length() > 0L) {
            val bmp = decodeThumbnail(file, 1080, 1920)
            if (bmp != null) {
                box.addView(ImageView(this).apply {
                    setImageBitmap(bmp)
                    adjustViewBounds = true
                    scaleType = ImageView.ScaleType.FIT_CENTER
                    layoutParams = LinearLayout.LayoutParams(
                        ViewGroup.LayoutParams.MATCH_PARENT,
                        dp(320)
                    ).apply { bottomMargin = dp(10) }
                })
            } else {
                addUnavailablePlaceholder(box)
            }
        } else {
            addUnavailablePlaceholder(box)
        }

        val captureTs = SimpleDateFormat("yyyy-MM-dd hh:mm:ss a z", Locale.US).apply {
            timeZone = TimeZone.getDefault()
        }.format(Date(item.capturedAtMs))

        box.addView(TextView(this).apply {
            text = "Filename: ${file.name}\n" +
                "Evidence ID: ${item.id}\n" +
                "Source: ${item.sourceApp}\n" +
                "Captured: $captureTs\n" +
                "Collection Date: ${item.captureDateDisplay}\n" +
                "SHA-256: ${item.sha256.ifBlank { "—" }}\n" +
                "Upload/Analysis Status: ${item.status}\n" +
                "Backend Receipt: ${item.evidenceId.ifBlank { "Pending acknowledgement" }}"
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 11.5f)
            setTextColor(Color.parseColor("#E4EDE4"))
        })

        AlertDialog.Builder(this)
            .setTitle("Evidence Preview")
            .setView(ScrollView(this).apply { addView(box) })
            .setPositiveButton("Close", null)
            .show()
    }

    private fun decodeThumbnail(file: File, reqW: Int, reqH: Int) = runCatching {
        val opts = BitmapFactory.Options().apply { inJustDecodeBounds = true }
        BitmapFactory.decodeFile(file.absolutePath, opts)
        var sample = 1
        while (opts.outHeight / sample > reqH && opts.outWidth / sample > reqW) {
            sample *= 2
        }
        BitmapFactory.decodeFile(
            file.absolutePath,
            BitmapFactory.Options().apply { inSampleSize = sample }
        )
    }.getOrNull()

    private fun dp(v: Int): Int =
        TypedValue.applyDimension(TypedValue.COMPLEX_UNIT_DIP, v.toFloat(), resources.displayMetrics).toInt()
}
