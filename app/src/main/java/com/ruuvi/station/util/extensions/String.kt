package com.ruuvi.station.util.extensions

import com.google.common.reflect.TypeToken
import com.google.gson.Gson
import com.google.gson.JsonSyntaxException

private val FORBIDDEN_CHARS = arrayOf('"', '*', '/', ':', '<', '>', '?', '\\', '|')

fun String.toBooleanExtra(): Boolean {
    return this.toBoolean() || this == "1"
}

fun String.prepareFilename(replaceWith: String = ""): String {
    return this
        .map { ch -> if (FORBIDDEN_CHARS.any { ch == it } ) "_" else ch }
        .joinToString(separator = replaceWith)
}

fun String.loadList(): List<String> {
    val listType = object : TypeToken<List<String>>() {}.type
    return if (this.isEmpty() || this == "null") {
        emptyList()
    } else {
        try {
            Gson().fromJson(this, listType)
        } catch (exception: JsonSyntaxException) {
            emptyList()
        }
    }
}