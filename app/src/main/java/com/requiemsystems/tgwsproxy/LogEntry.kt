package com.requiemsystems.tgwsproxy

import androidx.compose.runtime.Immutable

@Immutable
data class LogEntry(
    val key: String,
    val timestamp: String,
    val message: String,
    val count: Int = 1,
    val isError: Boolean = false,
    val priority: Int = 4,
    val isEssential: Boolean = false,
    val dcBadge: String? = null,
    val routeBadge: String? = null
)
