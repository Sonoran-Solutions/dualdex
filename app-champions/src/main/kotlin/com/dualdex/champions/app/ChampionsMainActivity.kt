package com.dualdex.champions.app

import android.app.Activity
import android.os.Bundle
import android.view.View
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import com.dualdex.core.calc.CalcBridgeResult
import com.dualdex.core.calc.QuickJsCalcBridge
import java.io.IOException
import kotlin.concurrent.thread

/** Offline shell: proves the native calculator works and shows the bundled third-party notices. */
class ChampionsMainActivity : Activity() {

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        val padding = (16 * resources.displayMetrics.density).toInt()
        val calculatorStatus = bodyText().apply {
            setText(R.string.calculator_checking)
            accessibilityLiveRegion = View.ACCESSIBILITY_LIVE_REGION_POLITE
        }
        val notices = bodyText().apply { setTextIsSelectable(true) }
        val content = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(padding, padding, padding, padding)
            addView(heading(R.string.calculator_heading))
            addView(calculatorStatus)
            addView(heading(R.string.notices_heading).apply { setPadding(0, padding, 0, 0) })
            addView(notices)
        }
        setContentView(ScrollView(this).apply { addView(content) })

        // Evaluating the calculator bundle is too slow for the main thread.
        thread(name = "champions-startup") {
            val noticesText = readAsset(NOTICES_ASSET)
            val status = when (val result = runSampleCalculation()) {
                is CalcBridgeResult.Success -> getString(R.string.calculator_ready, result.description)
                is CalcBridgeResult.Failure -> getString(R.string.calculator_unavailable, result.reason)
            }
            runOnUiThread {
                notices.text = noticesText ?: getString(R.string.notices_unavailable)
                calculatorStatus.text = status
            }
        }
    }

    private fun runSampleCalculation(): CalcBridgeResult {
        val bundle = readAsset(QuickJsCalcBridge.BUNDLE_ASSET)
            ?: return CalcBridgeResult.Failure("Calculator bundle is missing")
        if (!QuickJsCalcBridge.initialize(bundle) && QuickJsCalcBridge.isAvailable) {
            return CalcBridgeResult.Failure("Calculator did not start")
        }
        // Also reports an unavailable native library.
        return QuickJsCalcBridge.calculate(SAMPLE_REQUEST)
    }

    private fun readAsset(name: String): String? =
        try {
            assets.open(name).bufferedReader().use { it.readText() }
        } catch (_: IOException) {
            null
        }

    private fun heading(textRes: Int) = TextView(this).apply {
        setText(textRes)
        setTextAppearance(android.R.style.TextAppearance_Material_Title)
        isAccessibilityHeading = true
    }

    private fun bodyText() = TextView(this).apply {
        setTextAppearance(android.R.style.TextAppearance_Material_Body1)
    }

    internal companion object {
        const val NOTICES_ASSET = "THIRD_PARTY_NOTICES.md"
        const val SAMPLE_REQUEST =
            """{"gen":3,"attacker":{"species":"Pikachu","level":50},"defender":{"species":"Squirtle","level":50},"move":{"name":"Thunderbolt"}}"""
    }
}
