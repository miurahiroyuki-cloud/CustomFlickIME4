package com.custom.flickime

import android.app.Activity
import android.app.AlertDialog
import android.content.Context
import android.content.Intent
import android.graphics.Color
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.os.Build
import android.os.Bundle
import android.os.VibrationEffect
import android.os.Vibrator
import android.os.VibratorManager
import android.provider.Settings
import android.view.Gravity
import android.view.inputmethod.InputMethodManager
import android.widget.Button
import android.widget.EditText
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.SeekBar
import android.widget.TextView
import android.widget.Toast
import java.util.Locale

class MainActivity : Activity() {

    private lateinit var statusBadge: TextView
    private lateinit var testInput: EditText
    private lateinit var dictListContainer: LinearLayout
    private lateinit var dictStatsLabel: TextView

    private lateinit var labelFlickDist: TextView
    private lateinit var labelLongPress: TextView
    private lateinit var labelVibration: TextView

    private val prefs by lazy {
        getSharedPreferences("custom_flick_ime_prefs", Context.MODE_PRIVATE)
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)

        val rootScroll = ScrollView(this).apply {
            setBackgroundColor(Color.parseColor("#0F172A"))
            isFillViewport = true
        }

        val container = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(18), dp(24), dp(18), dp(36))
        }

        val title = TextView(this).apply {
            text = "カスタムフリックIME v6"
            textSize = 23f
            setTypeface(null, Typeface.BOLD)
            setTextColor(Color.WHITE)
        }
        val subtitle = TextView(this).apply {
            text = "拡張日本語辞書＋動詞・形容詞自動活用変換・マイ辞書一括登録対応"
            textSize = 12.5f
            setTextColor(Color.parseColor("#38BDF8"))
            setPadding(0, dp(4), 0, dp(16))
        }
        container.addView(title)
        container.addView(subtitle)

        val statusCard = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            background = roundBg("#1E293B", "#334155", 14)
            setPadding(dp(16), dp(14), dp(16), dp(14))
        }
        statusBadge = TextView(this).apply {
            textSize = 14f
            setTypeface(null, Typeface.BOLD)
        }
        val statusDesc = TextView(this).apply {
            text = "下の①→②の順に押してキーボードを有効化・選択すると、下のテスト欄や他のアプリですぐに使えます。"
            textSize = 12.5f
            setTextColor(Color.parseColor("#CBD5E1"))
            setPadding(0, dp(6), 0, 0)
        }
        statusCard.addView(statusBadge)
        statusCard.addView(statusDesc)
        container.addView(statusCard, marginParams(0, 0, 0, 14))

        val btnEnable = Button(this).apply {
            text = "① 画面キーボードを有効にする（設定を開く）"
            textSize = 14f
            isAllCaps = false
            setTypeface(null, Typeface.BOLD)
            setTextColor(Color.parseColor("#0F172A"))
            background = roundBg("#38BDF8", null, 12)
            setPadding(dp(16), dp(13), dp(16), dp(13))
            setOnClickListener {
                startActivity(Intent(Settings.ACTION_INPUT_METHOD_SETTINGS))
            }
        }
        container.addView(btnEnable, marginParams(0, 0, 0, 10))

        val btnPick = Button(this).apply {
            text = "② キーボードを切り替える（IME選択）"
            textSize = 14f
            isAllCaps = false
            setTypeface(null, Typeface.BOLD)
            setTextColor(Color.WHITE)
            background = roundBg("#10B981", null, 12)
            setPadding(dp(16), dp(13), dp(16), dp(13))
            setOnClickListener {
                val imm = getSystemService(Context.INPUT_METHOD_SERVICE) as InputMethodManager
                imm.showInputMethodPicker()
            }
        }
        container.addView(btnPick, marginParams(0, 0, 0, 18))

        val testLabel = TextView(this).apply {
            text = "動作確認用テスト入力欄（例：「きょうはいいてんきですね」→「変換」）"
            textSize = 13f
            setTypeface(null, Typeface.BOLD)
            setTextColor(Color.parseColor("#38BDF8"))
            setPadding(0, 0, 0, dp(6))
        }
        testInput = EditText(this).apply {
            hint = "ここをタップして漢字変換テスト..."
            textSize = 17f
            minLines = 3
            gravity = Gravity.TOP or Gravity.START
            setTextColor(Color.WHITE)
            setHintTextColor(Color.parseColor("#64748B"))
            background = roundBg("#1E293B", "#38BDF8", 12)
            setPadding(dp(14), dp(12), dp(14), dp(12))
        }
        container.addView(testLabel)
        container.addView(testInput, marginParams(0, 0, 0, 20))

        val tuneCard = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            background = roundBg("#1E293B", "#334155", 14)
            setPadding(dp(16), dp(14), dp(16), dp(14))
        }
        val tuneTitle = TextView(this).apply {
            text = "操作感度・長押し時間・振動の微調整"
            textSize = 15f
            setTypeface(null, Typeface.BOLD)
            setTextColor(Color.WHITE)
            setPadding(0, 0, 0, dp(10))
        }
        tuneCard.addView(tuneTitle)

        val initFlick = prefs.getFloat("flick_thresh_dp", 24f).toInt().coerceIn(14, 38)
        labelFlickDist = TextView(this).apply {
            textSize = 12.5f
            setTextColor(Color.parseColor("#E2E8F0"))
            text = formatFlickLabel(initFlick)
        }
        val seekFlick = SeekBar(this).apply {
            max = 24
            progress = initFlick - 14
            setOnSeekBarChangeListener(object : SeekBar.OnSeekBarChangeListener {
                override fun onProgressChanged(sb: SeekBar?, p: Int, fromUser: Boolean) {
                    val v = 14 + p
                    labelFlickDist.text = formatFlickLabel(v)
                    prefs.edit().putFloat("flick_thresh_dp", v.toFloat()).apply()
                }
                override fun onStartTrackingTouch(sb: SeekBar?) {}
                override fun onStopTrackingTouch(sb: SeekBar?) {}
            })
        }
        tuneCard.addView(labelFlickDist)
        tuneCard.addView(seekFlick, marginParams(0, 4, 0, 12))

        val initLongMs = prefs.getLong("long_press_ms", 300L).toInt().coerceIn(200, 500)
        labelLongPress = TextView(this).apply {
            textSize = 12.5f
            setTextColor(Color.parseColor("#E2E8F0"))
            text = formatLongPressLabel(initLongMs)
        }
        val seekLong = SeekBar(this).apply {
            max = 30
            progress = (initLongMs - 200) / 10
            setOnSeekBarChangeListener(object : SeekBar.OnSeekBarChangeListener {
                override fun onProgressChanged(sb: SeekBar?, p: Int, fromUser: Boolean) {
                    val ms = 200 + p * 10
                    labelLongPress.text = formatLongPressLabel(ms)
                    prefs.edit().putLong("long_press_ms", ms.toLong()).apply()
                }
                override fun onStartTrackingTouch(sb: SeekBar?) {}
                override fun onStopTrackingTouch(sb: SeekBar?) {}
            })
        }
        tuneCard.addView(labelLongPress)
        tuneCard.addView(seekLong, marginParams(0, 4, 0, 12))

        val initVibMs = prefs.getInt("vibration_ms", 18).coerceIn(0, 45)
        labelVibration = TextView(this).apply {
            textSize = 12.5f
            setTextColor(Color.parseColor("#E2E8F0"))
            text = formatVibLabel(initVibMs)
        }
        val seekVib = SeekBar(this).apply {
            max = 45
            progress = initVibMs
            setOnSeekBarChangeListener(object : SeekBar.OnSeekBarChangeListener {
                override fun onProgressChanged(sb: SeekBar?, p: Int, fromUser: Boolean) {
                    labelVibration.text = formatVibLabel(p)
                    prefs.edit().putInt("vibration_ms", p).apply()
                    if (fromUser && p > 0) {
                        previewVibration(p)
                    }
                }
                override fun onStartTrackingTouch(sb: SeekBar?) {}
                override fun onStopTrackingTouch(sb: SeekBar?) {}
            })
        }
        tuneCard.addView(labelVibration)
        tuneCard.addView(seekVib, marginParams(0, 4, 0, 12))

        val btnResetTune = Button(this).apply {
            text = "感度を標準値にリセット"
            textSize = 12.5f
            isAllCaps = false
            setTextColor(Color.parseColor("#CBD5E1"))
            background = roundBg("#0F172A", "#475569", 10)
            setPadding(dp(12), dp(8), dp(12), dp(8))
            setOnClickListener {
                seekFlick.progress = 24 - 14
                seekLong.progress = (300 - 200) / 10
                seekVib.progress = 18
                prefs.edit()
                    .putFloat("flick_thresh_dp", 24f)
                    .putLong("long_press_ms", 300L)
                    .putInt("vibration_ms", 18)
                    .apply()
                Toast.makeText(this@MainActivity, "標準値にリセットしました", Toast.LENGTH_SHORT).show()
            }
        }
        tuneCard.addView(btnResetTune)
        container.addView(tuneCard, marginParams(0, 0, 0, 20))

        val dictCard = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            background = roundBg("#1E293B", "#334155", 14)
            setPadding(dp(16), dp(14), dp(16), dp(14))
        }
        val dictTitle = TextView(this).apply {
            text = "ユーザー単語登録（マイ辞書）＆変換学習"
            textSize = 15f
            setTypeface(null, Typeface.BOLD)
            setTextColor(Color.WHITE)
        }
        val dictCount = KanaKanjiConverter.getDictionaryEntryCount()
        dictStatsLabel = TextView(this).apply {
            text = "内蔵辞書（活用自動展開含む）：${dictCount}語を収録済み"
            textSize = 12f
            setTypeface(null, Typeface.BOLD)
            setTextColor(Color.parseColor("#34D399"))
            setPadding(0, dp(4), 0, dp(4))
        }
        val dictDesc = TextView(this).apply {
            text = "よく使う人名・住所・専門用語を登録すると変換候補の最上位に出ます。「まとめて一括登録」から複数行を貼り付けることもできます。"
            textSize = 12f
            setTextColor(Color.parseColor("#94A3B8"))
            setPadding(0, 0, 0, dp(10))
        }
        dictCard.addView(dictTitle)
        dictCard.addView(dictStatsLabel)
        dictCard.addView(dictDesc)

        val inputReading = EditText(this).apply {
            hint = "よみ（ひらがな例：じゅうしょ）"
            textSize = 14f
            isSingleLine = true
            setTextColor(Color.WHITE)
            setHintTextColor(Color.parseColor("#64748B"))
            background = roundBg("#0F172A", "#475569", 10)
            setPadding(dp(12), dp(10), dp(12), dp(10))
        }
        val inputWord = EditText(this).apply {
            hint = "登録する単語（例：茨城県古河市…）"
            textSize = 14f
            isSingleLine = true
            setTextColor(Color.WHITE)
            setHintTextColor(Color.parseColor("#64748B"))
            background = roundBg("#0F172A", "#475569", 10)
            setPadding(dp(12), dp(10), dp(12), dp(10))
        }
        val btnAddWord = Button(this).apply {
            text = "＋ マイ辞書に登録する"
            textSize = 13.5f
            isAllCaps = false
            setTypeface(null, Typeface.BOLD)
            setTextColor(Color.parseColor("#0F172A"))
            background = roundBg("#38BDF8", null, 10)
            setPadding(dp(14), dp(10), dp(14), dp(10))
            setOnClickListener {
                val r = inputReading.text.toString()
                val w = inputWord.text.toString()
                if (KanaKanjiConverter.addUserWord(this@MainActivity, r, w)) {
                    inputReading.setText("")
                    inputWord.setText("")
                    refreshUserDictionaryList()
                    Toast.makeText(this@MainActivity, "「$w」を登録しました", Toast.LENGTH_SHORT).show()
                } else {
                    Toast.makeText(this@MainActivity, "「よみ」と「単語」の両方を入力してください", Toast.LENGTH_SHORT).show()
                }
            }
        }
        val btnBulkImport = Button(this).apply {
            text = "📋 テキスト貼り付けでまとめて一括登録"
            textSize = 13f
            isAllCaps = false
            setTypeface(null, Typeface.BOLD)
            setTextColor(Color.parseColor("#38BDF8"))
            background = roundBg("#0F172A", "#38BDF8", 10)
            setPadding(dp(14), dp(10), dp(14), dp(10))
            setOnClickListener {
                showBulkImportDialog()
            }
        }
        dictCard.addView(inputReading, marginParams(0, 0, 0, 8))
        dictCard.addView(inputWord, marginParams(0, 0, 0, 10))
        dictCard.addView(btnAddWord, marginParams(0, 0, 0, 8))
        dictCard.addView(btnBulkImport, marginParams(0, 0, 0, 12))

        dictListContainer = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
        }
        dictCard.addView(dictListContainer)
        refreshUserDictionaryList()
        container.addView(dictCard, marginParams(0, 0, 0, 20))

        val guideCard = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            background = roundBg("#1E293B", "#334155", 14)
            setPadding(dp(16), dp(14), dp(16), dp(14))
        }
        val guideTitle = TextView(this).apply {
            text = "確定仕様・操作ガイド"
            textSize = 14f
            setTypeface(null, Typeface.BOLD)
            setTextColor(Color.WHITE)
            setPadding(0, 0, 0, dp(8))
        }
        val guideBody = TextView(this).apply {
            text = listOf(
                "・5段統一濁音：あ段↗ / い段←↓ / う段↑← / え段→↓ / お段↓→",
                "・「っ」入力：左右の外周キーから中央文字盤へスワイプ",
                "・かな漢字変換：入力中は「空白」が「変換」に変化＆最上部に候補表示",
                "・最上部「≡」バー：長押し＋上下ドラッグでキーボード高さ調整",
                "・削除一括消去：「削除 ⌫」を0.3秒長押し→左スワイプで連続削除（「戻す」で復元）",
                "・空白/変換スワイプ：指を左右に滑らせてカーソル精密移動",
                "・定型文/クリップ履歴：最上部バー右端の「定型/貼付」からワンタップ貼付",
                "・英字12キー：下（↓）フリックで数字 0〜9 直接入力"
            ).joinToString("\n")
            textSize = 12.5f
            setLineSpacing(dp(4).toFloat(), 1f)
            setTextColor(Color.parseColor("#E2E8F0"))
        }
        guideCard.addView(guideTitle)
        guideCard.addView(guideBody)
        container.addView(guideCard)

        rootScroll.addView(container)
        setContentView(rootScroll)
    }

    private fun showBulkImportDialog() {
        val edit = EditText(this).apply {
            hint = "1行に1語ずつ「よみ スペース 単語」の形式で入力・貼り付け：\n\nたなか 田中太郎\nめーる example@gmail.com\nじゅうしょ 茨城県古河市…"
            minLines = 6
            gravity = Gravity.TOP or Gravity.START
            textSize = 13.5f
            setPadding(dp(14), dp(12), dp(14), dp(12))
        }
        AlertDialog.Builder(this)
            .setTitle("マイ辞書にまとめて一括登録")
            .setMessage("「よみ（ひらがな）」と「単語」をスペースまたはタブで区切って複数行入力してください。")
            .setView(edit)
            .setPositiveButton("一括登録する") { _, _ ->
                val count = KanaKanjiConverter.addBulkUserWords(this, edit.text.toString())
                refreshUserDictionaryList()
                Toast.makeText(this, "${count}件の単語を登録しました", Toast.LENGTH_SHORT).show()
            }
            .setNegativeButton("キャンセル", null)
            .show()
    }

    private fun refreshUserDictionaryList() {
        dictListContainer.removeAllViews()
        val entries = KanaKanjiConverter.getUserWords(this)
        if (entries.isEmpty()) {
            val emptyMsg = TextView(this).apply {
                text = "登録済みの単語はまだありません"
                textSize = 12f
                setTextColor(Color.parseColor("#64748B"))
            }
            dictListContainer.addView(emptyMsg)
            return
        }
        for ((reading, word) in entries) {
            val row = LinearLayout(this).apply {
                orientation = LinearLayout.HORIZONTAL
                gravity = Gravity.CENTER_VERTICAL
                background = roundBg("#0F172A", "#334155", 8)
                setPadding(dp(10), dp(8), dp(10), dp(8))
            }
            val tv = TextView(this).apply {
                text = "【$reading】 → $word"
                textSize = 13f
                setTextColor(Color.WHITE)
                layoutParams = LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f)
            }
            val delBtn = Button(this).apply {
                text = "削除"
                textSize = 11.5f
                isAllCaps = false
                setTextColor(Color.parseColor("#F87171"))
                background = roundBg("#1E293B", "#475569", 6)
                setPadding(dp(10), dp(4), dp(10), dp(4))
                setOnClickListener {
                    KanaKanjiConverter.removeUserWord(this@MainActivity, reading, word)
                    refreshUserDictionaryList()
                }
            }
            row.addView(tv)
            row.addView(delBtn)
            dictListContainer.addView(row, marginParams(0, 0, 0, 6))
        }
    }

    private fun formatFlickLabel(dpVal: Int): String {
        val tag = when {
            dpVal <= 18 -> "敏感・軽い"
            dpVal >= 30 -> "深め・誤爆防止"
            else -> "標準"
        }
        return "フリック反応距離：${dpVal}dp（$tag）"
    }

    private fun formatLongPressLabel(ms: Int): String {
        val sec = String.format(Locale.US, "%.2f", ms / 1000.0)
        return "長押し判定時間：${sec}秒（一括削除・高さ調整）"
    }

    private fun formatVibLabel(ms: Int): String {
        return if (ms == 0) "タッチ振動の強さ：OFF（0ms）" else "タッチ振動の強さ：${ms}ms"
    }

    private fun previewVibration(ms: Int) {
        val vib = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
            (getSystemService(Context.VIBRATOR_MANAGER_SERVICE) as? VibratorManager)?.defaultVibrator
        } else {
            @Suppress("DEPRECATION")
            getSystemService(Context.VIBRATOR_SERVICE) as? Vibrator
        }
        if (vib != null && vib.hasVibrator()) {
            vib.vibrate(VibrationEffect.createOneShot(ms.toLong(), VibrationEffect.DEFAULT_AMPLITUDE))
        }
    }

    override fun onResume() {
        super.onResume()
        updateImeStatus()
    }

    private fun updateImeStatus() {
        val imm = getSystemService(Context.INPUT_METHOD_SERVICE) as InputMethodManager
        val isEnabled = imm.enabledInputMethodList.any { it.packageName == packageName }
        if (isEnabled) {
            statusBadge.text = "● ステータス：有効化済み（すぐ使えます）"
            statusBadge.setTextColor(Color.parseColor("#34D399"))
        } else {
            statusBadge.text = "▲ ステータス：未有効（下の①を押して有効にしてください）"
            statusBadge.setTextColor(Color.parseColor("#FBBF24"))
        }
    }

    private fun dp(v: Int): Int = (v * resources.displayMetrics.density).toInt()

    private fun roundBg(fillHex: String, strokeHex: String?, radiusDp: Int): GradientDrawable {
        return GradientDrawable().apply {
            setColor(Color.parseColor(fillHex))
            cornerRadius = dp(radiusDp).toFloat()
            if (strokeHex != null) {
                setStroke(dp(1), Color.parseColor(strokeHex))
            }
        }
    }

    private fun marginParams(l: Int, t: Int, r: Int, b: Int): LinearLayout.LayoutParams {
        return LinearLayout.LayoutParams(
            LinearLayout.LayoutParams.MATCH_PARENT,
            LinearLayout.LayoutParams.WRAP_CONTENT
        ).apply {
            setMargins(dp(l), dp(t), dp(r), dp(b))
        }
    }
}
