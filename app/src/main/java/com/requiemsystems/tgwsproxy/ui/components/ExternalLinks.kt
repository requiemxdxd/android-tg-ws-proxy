package com.requiemsystems.tgwsproxy.ui.components

import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.net.Uri
import android.widget.Toast
import com.requiemsystems.tgwsproxy.R

object ExternalLinks {

    private val telegramPackages = listOf(
        "org.telegram.messenger",
        "org.telegram.messenger.web",
        "com.radolyn.ayugram",
        "com.exteragram.messenger",
        "org.telegram.plus",
        "ir.ilmili.telegraph",
        "org.telegram.BifToGram",
        "tw.nekomimi.nekogram",
        "xyz.nextalone.nagram",
        "uz.unnarsx.cherrygram",
        "org.telegram.mdgram",
        "org.forkclient.messenger.beta",
        "app.nicegram",
        "top.qwq2333.nullgram",
        "com.iMe.android",
        "ru.dahl.messenger",
        "com.scriptsaz.litegram",
        "org.thunderdog.challegram"
    )

    fun openUrl(context: Context, url: String) {
        val intent = Intent(Intent.ACTION_VIEW, Uri.parse(url)).apply {
            addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        }
        runCatching { context.startActivity(intent) }
    }

    fun openTelegramLink(context: Context, tgUri: String, fallbackHttpsUri: String) {
        val tgIntent = Intent(Intent.ACTION_VIEW, Uri.parse(tgUri)).apply {
            addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        }
        try {
            context.startActivity(tgIntent)
        } catch (_: Exception) {
            val httpsIntent = Intent(Intent.ACTION_VIEW, Uri.parse(fallbackHttpsUri)).apply {
                addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            }
            try {
                context.startActivity(httpsIntent)
            } catch (_: Exception) {
                Toast.makeText(context, context.getString(R.string.telegram_not_found), Toast.LENGTH_SHORT).show()
            }
        }
    }

    fun applyToTelegramPackages(context: Context, tgUri: String, fallbackHttpsUri: String) {
        val pm = context.packageManager
        val availablePackages = telegramPackages.filter { pkg ->
            try {
                pm.getPackageInfo(pkg, 0)
                true
            } catch (_: PackageManager.NameNotFoundException) {
                false
            }
        }

        if (availablePackages.isEmpty()) {
            openTelegramLink(context, tgUri, fallbackHttpsUri)
            return
        }

        val targetedIntents = availablePackages.map { pkg ->
            Intent(Intent.ACTION_VIEW, Uri.parse(tgUri)).apply {
                setPackage(pkg)
            }
        }

        if (targetedIntents.size == 1) {
            val intent = targetedIntents.first().apply {
                addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            }
            try {
                context.startActivity(intent)
            } catch (_: Exception) {
                openTelegramLink(context, tgUri, fallbackHttpsUri)
            }
        } else {
            val chooserIntent = Intent.createChooser(
                targetedIntents.first(),
                context.getString(R.string.apply_in_telegram)
            ).apply {
                putExtra(Intent.EXTRA_INITIAL_INTENTS, targetedIntents.drop(1).toTypedArray())
                addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            }
            try {
                context.startActivity(chooserIntent)
            } catch (_: Exception) {
                openTelegramLink(context, tgUri, fallbackHttpsUri)
            }
        }
    }
}
