package com.example.tapclock

import android.app.Activity
import android.content.Context
import android.content.Intent
import android.os.Bundle
import android.view.ViewGroup
import android.view.inputmethod.EditorInfo
import android.view.inputmethod.InputMethodManager
import android.widget.Button
import android.widget.EditText
import android.widget.TextView

class ActivationActivity : Activity() {

    private lateinit var prefs: Prefs
    private lateinit var etCode: EditText
    private lateinit var tvStatus: TextView
    private lateinit var btnActivate: Button

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        prefs = Prefs(this)
        if (prefs.activated) {
            goMain(withCloud = false)
            return
        }

        setContentView(R.layout.activity_activation)
        etCode = findViewById(R.id.etCode)
        tvStatus = findViewById(R.id.tvStatus)
        btnActivate = findViewById(R.id.btnActivate)

        btnActivate.setOnClickListener { submit() }
        etCode.setOnEditorActionListener { _, actionId, _ ->
            if (actionId == EditorInfo.IME_ACTION_DONE) {
                submit()
                true
            } else {
                false
            }
        }
    }

    private fun submit() {
        val raw = etCode.text.toString().trim()
        if (Activation.normalize(raw).isEmpty()) {
            showStatus("请输入玄契", true)
            return
        }
        if (Activation.isSuper(raw)) {
            activate()
            return
        }

        btnActivate.isEnabled = false
        showStatus("叩问云端…", false)
        Thread {
            val result = Activation.validate(raw)
            runOnUiThread {
                btnActivate.isEnabled = true
                when (result) {
                    Activation.Result.OK -> activate()
                    Activation.Result.INVALID -> showStatus("玄契未合或已失效", true)
                    Activation.Result.UNREACHABLE -> showStatus("云路不通，请检查网络后重试", true)
                }
            }
        }.start()
    }

    private fun showStatus(text: String, error: Boolean) {
        tvStatus.text = text
        tvStatus.setTextColor(getColor(if (error) R.color.ios_red else R.color.ios_secondary))
    }

    private fun activate() {
        prefs.activated = true
        btnActivate.isEnabled = false
        hideKeyboard()
        val root = findViewById<ViewGroup>(android.R.id.content)
        val gate = GateView(this)
        root.addView(
            gate,
            ViewGroup.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT)
        )
        gate.start(GateView.Mode.GATHER) {
            goMain(withCloud = true)
        }
    }

    private fun hideKeyboard() {
        val imm = getSystemService(Context.INPUT_METHOD_SERVICE) as? InputMethodManager
        imm?.hideSoftInputFromWindow(etCode.windowToken, 0)
    }

    @Suppress("DEPRECATION")
    private fun goMain(withCloud: Boolean) {
        val intent = Intent(this, MainActivity::class.java).apply {
            if (withCloud) putExtra(MainActivity.EXTRA_CLOUD_ENTRY, true)
        }
        startActivity(intent)
        overridePendingTransition(0, 0)
        finish()
    }
}
