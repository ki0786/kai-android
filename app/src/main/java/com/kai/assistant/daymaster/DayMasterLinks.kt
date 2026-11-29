package com.kai.assistant.daymaster

import android.content.Context
import android.content.Intent
import android.net.Uri

/** Opens call, WhatsApp, share, or print for Day Master shop pages. Does not send money. */
object DayMasterLinks {
    fun phoneDigits(raw: String): String = raw.filter { it.isDigit() }

    fun dial(context: Context, phone: String): Boolean {
        val digits = phoneDigits(phone)
        if (digits.isBlank()) return false
        return runCatching {
            context.startActivity(
                Intent(Intent.ACTION_DIAL, Uri.parse("tel:$digits"))
                    .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK),
            )
            true
        }.getOrDefault(false)
    }

    fun whatsApp(context: Context, phone: String, message: String = ""): Boolean {
        val digits = phoneDigits(phone)
        if (digits.isBlank()) return false
        val uri = if (message.isBlank()) {
            "https://wa.me/$digits"
        } else {
            "https://wa.me/$digits?text=${Uri.encode(message)}"
        }
        return runCatching {
            context.startActivity(
                Intent(Intent.ACTION_VIEW, Uri.parse(uri)).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK),
            )
            true
        }.getOrDefault(false)
    }

    fun shareText(context: Context, title: String, body: String): Boolean {
        if (body.isBlank()) return false
        return runCatching {
            context.startActivity(
                Intent.createChooser(
                    Intent(Intent.ACTION_SEND)
                        .setType("text/plain")
                        .putExtra(Intent.EXTRA_SUBJECT, title)
                        .putExtra(Intent.EXTRA_TEXT, body),
                    title,
                ).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK),
            )
            true
        }.getOrDefault(false)
    }

    /** Hands the bill text to the system share sheet so the owner can print or send it. */
    fun printOrShare(context: Context, title: String, body: String): Boolean =
        shareText(context, title, body)
}
