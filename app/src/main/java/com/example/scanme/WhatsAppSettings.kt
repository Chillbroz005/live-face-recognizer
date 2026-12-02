package com.example.scanme

import android.content.Context
import android.graphics.Color
import android.view.View
import android.widget.LinearLayout
import android.widget.ScrollView
import androidx.core.content.ContextCompat
import com.google.android.material.button.MaterialButton
import androidx.appcompat.app.AlertDialog

internal fun showWhatsAppSettings(context: Context) {
    val waHelper = WhatsAppAlertHelper(context)
    val foreground = ContextCompat.getColor(context, R.color.text_primary)
    val secondary = ContextCompat.getColor(context, R.color.text_secondary)
    val container = LinearLayout(context).apply {
        orientation = LinearLayout.VERTICAL
        val padding = (20 * resources.displayMetrics.density).toInt()
        setPadding(padding, padding, padding, padding)
        setBackgroundColor(ContextCompat.getColor(context, R.color.background))
    }
    val section = LinearLayout(context).apply { orientation = LinearLayout.VERTICAL }
    val waSwitch = android.widget.Switch(context).apply {
        text = "Enable WhatsApp Alerts"
        setTextColor(foreground)
        isChecked = waHelper.isWhatsAppAlertsEnabled
        setPadding(0, 8, 0, 12)
    }
    container.addView(waSwitch)
    val configure = MaterialButton(context).apply {
        text = "Configure"
        setOnClickListener {
            val expanded = section.visibility == View.VISIBLE
            section.visibility = if (expanded) View.GONE else View.VISIBLE
            text = if (expanded) "Configure" else "Hide configuration"
        }
    }
    container.addView(configure)
    container.addView(section)

    val apiKeyInput = android.widget.EditText(context).apply {
        hint = "CallMeBot API Key (optional if pre-configured)"
        setHintTextColor(secondary)
        setTextColor(foreground)
        setText(waHelper.callMeBotApiKey)
        addTextChangedListener(object : android.text.TextWatcher {
            override fun beforeTextChanged(s: CharSequence?, start: Int, count: Int, after: Int) {}
            override fun onTextChanged(s: CharSequence?, start: Int, before: Int, count: Int) {}
            override fun afterTextChanged(s: android.text.Editable?) {
                waHelper.callMeBotApiKey = s?.toString() ?: ""
            }
        })
    }
    section.addView(apiKeyInput)

    val greenInstanceInput = android.widget.EditText(context).apply {
        hint = "Green API Instance ID (e.g. 710722796355)"
        setHintTextColor(secondary)
        setTextColor(foreground)
        setText(waHelper.greenApiInstance)
        addTextChangedListener(object : android.text.TextWatcher {
            override fun beforeTextChanged(s: CharSequence?, start: Int, count: Int, after: Int) {}
            override fun onTextChanged(s: CharSequence?, start: Int, before: Int, count: Int) {}
            override fun afterTextChanged(s: android.text.Editable?) {
                waHelper.greenApiInstance = s?.toString() ?: ""
            }
        })
    }
    section.addView(greenInstanceInput)

    val greenTokenInput = android.widget.EditText(context).apply {
        hint = "Green API Token (apiTokenInstance)"
        setHintTextColor(secondary)
        setTextColor(foreground)
        setText(waHelper.greenApiToken)
        addTextChangedListener(object : android.text.TextWatcher {
            override fun beforeTextChanged(s: CharSequence?, start: Int, count: Int, after: Int) {}
            override fun onTextChanged(s: CharSequence?, start: Int, before: Int, count: Int) {}
            override fun afterTextChanged(s: android.text.Editable?) {
                waHelper.greenApiToken = s?.toString() ?: ""
            }
        })
    }
    section.addView(greenTokenInput)

    val btnTestWa = android.widget.Button(context).apply {
        text = "Send Test WhatsApp Alert"
        setTextColor(foreground)
        setBackgroundColor(Color.parseColor("#0284C7"))
        setOnClickListener {
            text = "Sending..."
            isEnabled = false
            waHelper.sendTestAlert { _, msg ->
                text = "Send Test WhatsApp Alert"
                isEnabled = true
                android.app.AlertDialog.Builder(context)
                    .setTitle("WhatsApp Test Result")
                    .setMessage(msg)
                    .setPositiveButton("OK", null)
                    .show()
            }
        }
    }
    section.addView(btnTestWa)

    val recipientsTitle = android.widget.TextView(context).apply {
        text = "WhatsApp Recipients"
        setTextColor(foreground)
        textSize = 14f
        setTypeface(null, android.graphics.Typeface.BOLD)
        setPadding(0, 16, 0, 4)
    }
    section.addView(recipientsTitle)

    val counterRow = android.widget.LinearLayout(context).apply {
        orientation = android.widget.LinearLayout.HORIZONTAL
        gravity = android.view.Gravity.CENTER_VERTICAL
        setPadding(0, 8, 0, 8)
    }
    val btnMinus = android.widget.Button(context).apply { text = "-" }
    val tvCount = android.widget.TextView(context).apply {
        setTextColor(foreground)
        textSize = 14f
        setPadding(24, 0, 24, 0)
    }
    val btnPlus = android.widget.Button(context).apply { text = "+" }
    counterRow.addView(btnMinus)
    counterRow.addView(tvCount)
    counterRow.addView(btnPlus)
    section.addView(counterRow)

    val recipientsContainer = android.widget.LinearLayout(context).apply {
        orientation = android.widget.LinearLayout.VERTICAL
    }
    section.addView(recipientsContainer)

    fun renderRecipients() {
        val count = waHelper.getRecipientCount()
        tvCount.text = if (count == 1) "1 Recipient" else "$count Recipients"
        recipientsContainer.removeAllViews()
        for (i in 1..count) {
            val etPhone = android.widget.EditText(context).apply {
                hint = "Recipient $i WhatsApp Number (e.g. +91...)"
                setHintTextColor(secondary)
                setTextColor(foreground)
                inputType = android.text.InputType.TYPE_CLASS_PHONE
                setText(waHelper.getRecipientNumber(i))
                addTextChangedListener(object : android.text.TextWatcher {
                    override fun beforeTextChanged(s: CharSequence?, start: Int, count: Int, after: Int) {}
                    override fun onTextChanged(s: CharSequence?, start: Int, before: Int, count: Int) {}
                    override fun afterTextChanged(s: android.text.Editable?) {
                        waHelper.setRecipientNumber(i, s?.toString() ?: "")
                    }
                })
            }
            val etKey = android.widget.EditText(context).apply {
                hint = "Recipient $i CallMeBot API Key (optional)"
                setHintTextColor(secondary)
                setTextColor(foreground)
                setText(waHelper.getRecipientApiKey(i))
                addTextChangedListener(object : android.text.TextWatcher {
                    override fun beforeTextChanged(s: CharSequence?, start: Int, count: Int, after: Int) {}
                    override fun onTextChanged(s: CharSequence?, start: Int, before: Int, count: Int) {}
                    override fun afterTextChanged(s: android.text.Editable?) {
                        waHelper.setRecipientApiKey(i, s?.toString() ?: "")
                    }
                })
            }
            recipientsContainer.addView(etPhone)
            recipientsContainer.addView(etKey)
        }
    }

    btnMinus.setOnClickListener {
        waHelper.setRecipientCount(waHelper.getRecipientCount() - 1)
        renderRecipients()
    }
    btnPlus.setOnClickListener {
        waHelper.setRecipientCount(waHelper.getRecipientCount() + 1)
        renderRecipients()
    }
    renderRecipients()

    section.visibility = View.GONE
    waSwitch.setOnCheckedChangeListener { _, enabled ->
        waHelper.isWhatsAppAlertsEnabled = enabled
    }
    val scroll = ScrollView(context).apply { addView(container) }
    AlertDialog.Builder(context)
        .setTitle("WhatsApp alerts")
        .setView(scroll)
        .setPositiveButton("Done", null)
        .show()
}
