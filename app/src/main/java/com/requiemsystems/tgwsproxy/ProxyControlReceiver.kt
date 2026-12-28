package com.requiemsystems.tgwsproxy

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import androidx.core.content.ContextCompat
import com.requiemsystems.tgwsproxy.core.ProxyLogger
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.launch

internal enum class ControlCommand {
    START,
    STOP,
    TOGGLE,
    RESTART
}

internal fun resolveControlCommand(action: String?): ControlCommand? = when (action) {
    ProxyService.ACTION_START -> ControlCommand.START
    ProxyService.ACTION_STOP -> ControlCommand.STOP
    ProxyService.ACTION_TOGGLE -> ControlCommand.TOGGLE
    ProxyService.ACTION_RESTART -> ControlCommand.RESTART
    else -> null
}

internal fun resolveEffectiveAction(
    command: ControlCommand,
    isRunning: Boolean
): ControlCommand? = when (command) {
    ControlCommand.START -> if (isRunning) null else ControlCommand.START
    ControlCommand.STOP -> if (isRunning) ControlCommand.STOP else null
    ControlCommand.TOGGLE -> if (isRunning) ControlCommand.STOP else ControlCommand.START
    ControlCommand.RESTART -> if (isRunning) ControlCommand.RESTART else ControlCommand.START
}

/**
 * Handles external automation Broadcast Intents from MacroDroid, Tasker, Automate, or adb:
 * - com.requiemsystems.tgwsproxy.START
 * - com.requiemsystems.tgwsproxy.STOP
 * - com.requiemsystems.tgwsproxy.TOGGLE
 * - com.requiemsystems.tgwsproxy.RESTART
 */
class ProxyControlReceiver : BroadcastReceiver() {

    override fun onReceive(context: Context, intent: Intent) {
        val action = intent.action
        val command = resolveControlCommand(action) ?: return
        val effective = resolveEffectiveAction(command, ProxyService.isRunning.value) ?: return

        val pendingResult = goAsync()
        val appContext = context.applicationContext

        CoroutineScope(SupervisorJob() + Dispatchers.IO).launch {
            try {
                when (effective) {
                    ControlCommand.START -> {
                        ProxyLogger.info(
                            "Запуск прокси по внешнему Intent ($action)",
                            essential = true
                        )
                        ProxyController.startFromSavedSettings(
                            context = appContext,
                            showInvalidPortToast = false
                        )
                    }
                    ControlCommand.STOP -> {
                        ProxyLogger.info(
                            "Остановка прокси по внешнему Intent ($action)",
                            essential = true
                        )
                        ProxyController.stop(appContext)
                    }
                    ControlCommand.RESTART -> {
                        ProxyLogger.info(
                            "Перезапуск прокси по внешнему Intent ($action)",
                            essential = true
                        )
                        ContextCompat.startForegroundService(
                            appContext,
                            Intent(appContext, ProxyService::class.java).apply {
                                this.action = ProxyService.ACTION_RESTART
                            }
                        )
                        ProxyTileService.requestSync(appContext)
                    }
                    ControlCommand.TOGGLE -> Unit
                }
            } catch (e: Exception) {
                ProxyLogger.warn(
                    "Не удалось выполнить внешний Intent ($action): ${e.message ?: e.javaClass.simpleName}. " +
                        "Отключите оптимизацию батареи для фонового запуска."
                )
            } finally {
                pendingResult.finish()
            }
        }
    }
}
