// SPDX-License-Identifier: GPL-3.0-only
package helium314.keyboard.latin.utils

import org.json.JSONArray
import java.net.HttpURLConnection
import java.net.URL
import java.net.URLEncoder

internal fun translateWithGoogle(text: String, src: String, dst: String): String? {
    return try {
        val encodedText = URLEncoder.encode(text, "UTF-8")
        val urlStr = "https://translate.googleapis.com/translate_a/single?client=gtx&sl=$src&tl=$dst&dt=t&q=$encodedText"
        val conn = (URL(urlStr).openConnection() as HttpURLConnection).apply {
            requestMethod = "GET"
            connectTimeout = 4000
            readTimeout = 4000
            setRequestProperty("User-Agent", "Mozilla/5.0")
        }
        try {
            if (conn.responseCode != HttpURLConnection.HTTP_OK) return null
            val response = conn.inputStream.bufferedReader().use { it.readText() }
            val sentences = JSONArray(response).getJSONArray(0)
            buildString {
                for (index in 0 until sentences.length()) {
                    append(sentences.getJSONArray(index).getString(0))
                }
            }
        } finally {
            conn.disconnect()
        }
    } catch (e: Exception) {
        null
    }
}
