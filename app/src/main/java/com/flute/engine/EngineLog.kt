package com.flute.engine

import android.util.Log
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

/** On-screen debug log. Engine writes, UI observes. */
object EngineLog {
    private val _lines = MutableStateFlow<List<String>>(emptyList())
    val lines: StateFlow<List<String>> = _lines
    private val fmt = SimpleDateFormat("HH:mm:ss.SSS", Locale.US)

    @Synchronized
    fun log(tag: String, msg: String) {
        val line = "${fmt.format(Date())} [$tag] $msg"
        Log.d("DhunEngine", line)
        _lines.value = (_lines.value + line).takeLast(400)
    }

    @Synchronized
    fun clear() { _lines.value = emptyList() }

    fun dump(): String = _lines.value.joinToString("\n")
}
