package com.tkplay.mobile.data

import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import java.util.Locale

/** Interface language: English is the base, Turkish is the second one. Screens follow a change at once. */
object Lang {
    var turkish by mutableStateOf(false)
        private set

    /** [setting] is "en", "tr" or "auto" (the phone's language). */
    fun apply(setting: String) {
        turkish = when (setting) { "tr" -> true; "en" -> false; else -> Locale.getDefault().language == "tr" }
    }
}

fun tx(en: String, tr: String) = if (Lang.turkish) tr else en

/** 65% in English, %65 in Turkish. */
fun percent(n: Int) = tx("$n%", "%$n")
