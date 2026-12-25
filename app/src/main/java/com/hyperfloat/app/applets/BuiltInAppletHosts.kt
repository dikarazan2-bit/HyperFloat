package com.hyperfloat.app.applets

import android.annotation.SuppressLint
import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.graphics.Color
import android.text.Editable
import android.text.TextWatcher
import android.view.Gravity
import android.view.View
import android.view.inputmethod.EditorInfo
import android.webkit.WebChromeClient
import android.webkit.WebView
import android.webkit.WebViewClient
import android.widget.EditText
import android.widget.GridLayout
import android.widget.LinearLayout
import android.widget.TextView
import android.widget.Toast
import com.hyperfloat.app.model.AppletType
import com.hyperfloat.app.overlay.HyperFloatingWindow
import com.hyperfloat.app.overlay.createGlassDrawable
import com.hyperfloat.app.overlay.dp
import com.hyperfloat.app.overlay.dpInt
import kotlin.math.floor

object BuiltInAppletFactory {
    fun create(context: Context, type: AppletType, darkTheme: Boolean): HyperFloatingWindow.WindowContentHost {
        return when (type) {
            AppletType.BROWSER -> BrowserAppletHost(context, darkTheme)
            AppletType.NOTES -> NotesAppletHost(context, darkTheme)
            AppletType.CALCULATOR -> CalculatorAppletHost(context, darkTheme)
        }
    }
}

/**
 * Built-in Hyper Browser applet — real live WebView running inside the HyperOS Floating Window
 * with zero Shizuku setup required!
 */
@SuppressLint("SetJavaScriptEnabled")
class BrowserAppletHost(
    private val context: Context,
    darkTheme: Boolean
) : HyperFloatingWindow.WindowContentHost {

    private val root = LinearLayout(context).apply {
        orientation = LinearLayout.VERTICAL
        setBackgroundColor(if (darkTheme) Color.parseColor("#16181E") else Color.WHITE)
    }

    private val webView = WebView(context).apply {
        settings.javaScriptEnabled = true
        settings.domStorageEnabled = true
        settings.useWideViewPort = true
        settings.loadWithOverviewMode = true
        webChromeClient = WebChromeClient()
    }

    override val view: View get() = root
    override val supportsBackKey: Boolean get() = true

    init {
        val bar = LinearLayout(context).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding(context.dpInt(8f), context.dpInt(4f), context.dpInt(8f), context.dpInt(6f))
            setBackgroundColor(if (darkTheme) Color.parseColor("#1D2028") else Color.parseColor("#EFF2F7"))
        }

        val urlInput = EditText(context).apply {
            setText("https://www.google.com")
            hint = "Ketik URL atau cari..."
            textSize = 12f
            setSingleLine(true)
            imeOptions = EditorInfo.IME_ACTION_GO
            setTextColor(if (darkTheme) Color.WHITE else Color.parseColor("#1A1D24"))
            setHintTextColor(if (darkTheme) Color.parseColor("#8E95A4") else Color.parseColor("#7D8594"))
            background = createGlassDrawable(
                if (darkTheme) Color.argb(42, 255, 255, 255) else Color.WHITE,
                0,
                0,
                context.dp(12f)
            )
            setPadding(context.dpInt(10f), context.dpInt(6f), context.dpInt(10f), context.dpInt(6f))
            layoutParams = LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f)
        }

        val navigate: (String) -> Unit = { raw ->
            val trimmed = raw.trim()
            val finalUrl = when {
                trimmed.startsWith("http://") || trimmed.startsWith("https://") -> trimmed
                trimmed.contains(".") && !trimmed.contains(" ") -> "https://$trimmed"
                else -> "https://www.google.com/search?q=${android.net.Uri.encode(trimmed)}"
            }
            webView.loadUrl(finalUrl)
        }

        urlInput.setOnEditorActionListener { _, actionId, _ ->
            if (actionId == EditorInfo.IME_ACTION_GO || actionId == EditorInfo.IME_ACTION_DONE) {
                navigate(urlInput.text.toString())
                true
            } else {
                false
            }
        }

        val backBtn = createMiniNavBtn("‹", darkTheme) { if (webView.canGoBack()) webView.goBack() }
        val goBtn = createMiniNavBtn("→", darkTheme) { navigate(urlInput.text.toString()) }

        webView.webViewClient = object : WebViewClient() {
            override fun onPageFinished(view: WebView?, url: String?) {
                if (!url.isNullOrBlank()) urlInput.setText(url)
            }
        }

        bar.addView(backBtn)
        bar.addView(urlInput)
        bar.addView(goBtn)

        root.addView(bar)
        root.addView(
            webView,
            LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, 0, 1f)
        )
        webView.loadUrl("https://www.google.com")
    }

    private fun createMiniNavBtn(symbol: String, dark: Boolean, onClick: () -> Unit): TextView {
        return TextView(context).apply {
            text = symbol
            textSize = 15f
            gravity = Gravity.CENTER
            setTextColor(if (dark) Color.WHITE else Color.parseColor("#1D2129"))
            layoutParams = LinearLayout.LayoutParams(context.dpInt(28f), context.dpInt(28f))
            setOnClickListener { onClick() }
        }
    }

    override fun onBackPressed() {
        if (webView.canGoBack()) webView.goBack()
    }

    override fun onDestroy() {
        runCatching { webView.destroy() }
    }
}

/**
 * Built-in Hyper Notes applet — instant floating notepad with auto-persistence.
 */
class NotesAppletHost(
    private val context: Context,
    darkTheme: Boolean
) : HyperFloatingWindow.WindowContentHost {

    private val prefs = context.getSharedPreferences("hyperfloat_notes", Context.MODE_PRIVATE)
    private val root = LinearLayout(context).apply {
        orientation = LinearLayout.VERTICAL
        setBackgroundColor(if (darkTheme) Color.parseColor("#1A1B1F") else Color.parseColor("#FFFDF5"))
        setPadding(context.dpInt(14f), context.dpInt(10f), context.dpInt(14f), context.dpInt(10f))
    }

    override val view: View get() = root

    init {
        val header = LinearLayout(context).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
        }
        val title = TextView(context).apply {
            text = "Hyper Notes"
            textSize = 15f
            paint.isFakeBoldText = true
            setTextColor(Color.parseColor("#FF9F0A"))
            layoutParams = LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f)
        }
        val editor = EditText(context).apply {
            setText(prefs.getString("quick_note", "") ?: "")
            hint = "Tulis catatan cepat sambil buka aplikasi lain..."
            textSize = 13.5f
            gravity = Gravity.TOP or Gravity.START
            background = null
            setTextColor(if (darkTheme) Color.parseColor("#F2F4F8") else Color.parseColor("#1E2025"))
            setHintTextColor(if (darkTheme) Color.parseColor("#7A808D") else Color.parseColor("#9BA0AA"))
            layoutParams = LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, 0, 1f).apply {
                topMargin = context.dpInt(8f)
            }
            addTextChangedListener(object : TextWatcher {
                override fun beforeTextChanged(s: CharSequence?, start: Int, count: Int, after: Int) = Unit
                override fun onTextChanged(s: CharSequence?, start: Int, before: Int, count: Int) = Unit
                override fun afterTextChanged(s: Editable?) {
                    prefs.edit().putString("quick_note", s?.toString() ?: "").apply()
                }
            })
        }

        val copyBtn = TextView(context).apply {
            text = "Salin"
            textSize = 11.5f
            setTextColor(Color.parseColor("#0D84FF"))
            setPadding(context.dpInt(10f), context.dpInt(4f), context.dpInt(10f), context.dpInt(4f))
            setOnClickListener {
                val cm = context.getSystemService(Context.CLIPBOARD_SERVICE) as? ClipboardManager
                cm?.setPrimaryClip(ClipData.newPlainText("HyperNote", editor.text.toString()))
                Toast.makeText(context, "Catatan disalin", Toast.LENGTH_SHORT).show()
            }
        }

        val clearBtn = TextView(context).apply {
            text = "Hapus"
            textSize = 11.5f
            setTextColor(Color.parseColor("#FF453A"))
            setPadding(context.dpInt(8f), context.dpInt(4f), context.dpInt(4f), context.dpInt(4f))
            setOnClickListener { editor.setText("") }
        }

        header.addView(title)
        header.addView(copyBtn)
        header.addView(clearBtn)

        root.addView(header)
        root.addView(editor)
    }
}

/**
 * Built-in HyperOS Calculator applet — authentic Xiaomi HyperOS calculator grid.
 */
class CalculatorAppletHost(
    private val context: Context,
    darkTheme: Boolean
) : HyperFloatingWindow.WindowContentHost {

    private var currentInput = "0"
    private var previousValue: Double? = null
    private var pendingOp: String? = null
    private var resetNext = false

    private val expressionView = TextView(context).apply {
        text = ""
        textSize = 13f
        gravity = Gravity.END
        setTextColor(if (darkTheme) Color.parseColor("#8E95A4") else Color.parseColor("#6E7685"))
    }

    private val resultView = TextView(context).apply {
        text = "0"
        textSize = 32f
        paint.isFakeBoldText = true
        gravity = Gravity.END
        maxLines = 1
        setTextColor(if (darkTheme) Color.WHITE else Color.parseColor("#16181E"))
    }

    private val root = LinearLayout(context).apply {
        orientation = LinearLayout.VERTICAL
        setBackgroundColor(if (darkTheme) Color.parseColor("#14161B") else Color.parseColor("#F6F7FA"))
        setPadding(context.dpInt(12f), context.dpInt(8f), context.dpInt(12f), context.dpInt(10f))
    }

    override val view: View get() = root

    init {
        val displayBox = LinearLayout(context).apply {
            orientation = LinearLayout.VERTICAL
            gravity = Gravity.BOTTOM or Gravity.END
            layoutParams = LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, 0, 0.34f)
            setPadding(context.dpInt(4f), 0, context.dpInt(4f), context.dpInt(10f))
        }
        displayBox.addView(expressionView)
        displayBox.addView(resultView)
        root.addView(displayBox)

        val rows = listOf(
            listOf("AC", "⌫", "%", "÷"),
            listOf("7", "8", "9", "×"),
            listOf("4", "5", "6", "−"),
            listOf("1", "2", "3", "+"),
            listOf("00", "0", ".", "=")
        )

        val grid = GridLayout(context).apply {
            rowCount = 5
            columnCount = 4
            layoutParams = LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, 0, 0.66f)
        }

        val numBg = if (darkTheme) Color.parseColor("#252831") else Color.WHITE
        val numFg = if (darkTheme) Color.WHITE else Color.parseColor("#1A1D24")
        val opBg = if (darkTheme) Color.parseColor("#2E3340") else Color.parseColor("#E6ECF5")
        val opFg = Color.parseColor("#FF7A00") // Iconic Xiaomi Calculator Orange!
        val eqBg = Color.parseColor("#FF7A00")

        val margin = context.dpInt(4f)
        rows.forEachIndexed { rIdx, row ->
            row.forEachIndexed { cIdx, key ->
                val isEq = key == "="
                val isOp = key in setOf("AC", "⌫", "%", "÷", "×", "−", "+")
                val btn = TextView(context).apply {
                    text = key
                    textSize = if (isOp || isEq) 17f else 18f
                    paint.isFakeBoldText = isOp || isEq
                    gravity = Gravity.CENTER
                    setTextColor(when {
                        isEq -> Color.WHITE
                        isOp -> opFg
                        else -> numFg
                    })
                    background = createGlassDrawable(
                        when {
                            isEq -> eqBg
                            isOp -> opBg
                            else -> numBg
                        },
                        0,
                        0,
                        context.dp(16f)
                    )
                    layoutParams = GridLayout.LayoutParams(
                        GridLayout.spec(rIdx, 1f),
                        GridLayout.spec(cIdx, 1f)
                    ).apply {
                        width = 0
                        height = 0
                        setMargins(margin, margin, margin, margin)
                    }
                    setOnClickListener { handleKey(key) }
                }
                grid.addView(btn)
            }
        }
        root.addView(grid)
    }

    private fun handleKey(key: String) {
        when (key) {
            "AC" -> {
                currentInput = "0"
                previousValue = null
                pendingOp = null
                resetNext = false
                expressionView.text = ""
            }
            "⌫" -> {
                currentInput = if (currentInput.length <= 1) "0" else currentInput.dropLast(1)
            }
            "%" -> {
                val v = currentInput.toDoubleOrNull() ?: 0.0
                currentInput = formatNum(v / 100.0)
            }
            "÷", "×", "−", "+" -> {
                computePending()
                previousValue = currentInput.toDoubleOrNull() ?: 0.0
                pendingOp = key
                expressionView.text = "${formatNum(previousValue!!)} $key"
                resetNext = true
            }
            "=" -> {
                val prev = previousValue
                val op = pendingOp
                if (prev != null && op != null) {
                    expressionView.text = "${formatNum(prev)} $op $currentInput ="
                    computePending()
                    pendingOp = null
                    previousValue = null
                    resetNext = true
                }
            }
            "." -> {
                if (resetNext) {
                    currentInput = "0."
                    resetNext = false
                } else if (!currentInput.contains(".")) {
                    currentInput += "."
                }
            }
            else -> {
                if (resetNext || currentInput == "0") {
                    currentInput = if (key == "00") "0" else key
                    resetNext = false
                } else if (currentInput.length < 12) {
                    currentInput += key
                }
            }
        }
        resultView.text = currentInput
    }

    private fun computePending() {
        val prev = previousValue ?: return
        val op = pendingOp ?: return
        val curr = currentInput.toDoubleOrNull() ?: return
        val res = when (op) {
            "+" -> prev + curr
            "−" -> prev - curr
            "×" -> prev * curr
            "÷" -> if (curr == 0.0) Double.NaN else prev / curr
            else -> curr
        }
        currentInput = if (res.isNaN() || res.isInfinite()) "Error" else formatNum(res)
    }

    private fun formatNum(value: Double): String {
        return if (floor(value) == value && value in -1e12..1e12) {
            value.toLong().toString()
        } else {
            String.format("%.6f", value).trimEnd('0').trimEnd('.')
        }
    }
}
