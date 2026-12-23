// SPDX-License-Identifier: GPL-3.0-only
package helium314.keyboard.settings.updater

import android.net.Uri
import android.text.Spanned
import android.widget.TextView
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.toArgb
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.viewinterop.AndroidView
import helium314.keyboard.compat.locale
import helium314.keyboard.latin.utils.translateWithGoogle
import io.noties.markwon.AbstractMarkwonPlugin
import io.noties.markwon.LinkResolverDef
import io.noties.markwon.Markwon
import io.noties.markwon.MarkwonConfiguration
import io.noties.markwon.ext.strikethrough.StrikethroughPlugin
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import org.commonmark.node.AbstractVisitor
import org.commonmark.node.Text

@Composable
internal fun ReleaseNotes(markdown: String, modifier: Modifier = Modifier) {
    val context = LocalContext.current
    val locale = LocalConfiguration.current.locale()
    val language = if (locale.language == "zh") {
        if (locale.script == "Hant" || locale.country in setOf("TW", "HK", "MO")) "zh-TW" else "zh-CN"
    } else {
        locale.language
    }
    val textColor = MaterialTheme.colorScheme.onSurface.toArgb()
    val linkColor = MaterialTheme.colorScheme.primary.toArgb()
    val markwon = remember(context) {
        Markwon.builder(context)
            .usePlugin(StrikethroughPlugin.create())
            .usePlugin(object : AbstractMarkwonPlugin() {
                override fun configureConfiguration(builder: MarkwonConfiguration.Builder) {
                    val resolver = LinkResolverDef()
                    builder.linkResolver { view, link ->
                        if (Uri.parse(link).scheme in setOf("https", "http")) {
                            resolver.resolve(view, link)
                        }
                    }
                }
            })
            .build()
    }
    val original = remember(markwon, markdown) { markwon.render(markwon.parse(markdown)) }
    var translated by remember(markwon, markdown, language) { mutableStateOf<Spanned?>(null) }

    LaunchedEffect(markwon, markdown, language) {
        if (language.isBlank() || language == "und") return@LaunchedEffect
        val document = markwon.parse(markdown)
        val nodes = mutableListOf<Text>()
        document.accept(object : AbstractVisitor() {
            override fun visit(text: Text) {
                if (text.literal.any(Char::isLetter)) nodes.add(text)
            }
        })
        if (nodes.isEmpty()) return@LaunchedEffect

        val translations = withTimeoutOrNull(10_000) {
            withContext(Dispatchers.IO.limitedParallelism(4)) {
                nodes.map { it.literal.trim() }.distinct().map { source ->
                    async {
                        val translation = if (source.length <= 1500) {
                            translateWithGoogle(source, "auto", language)
                        } else {
                            null
                        }
                        source to translation
                    }
                }.awaitAll().toMap()
            }
        } ?: return@LaunchedEffect

        nodes.forEach { node ->
            val source = node.literal.trim()
            val translation = translations[source]?.trim()
            if (!translation.isNullOrEmpty() && translation != source) {
                val start = node.literal.indexOf(source)
                if (start >= 0) {
                    node.literal = node.literal.replaceRange(start, start + source.length, translation)
                }
            }
        }
        translated = markwon.render(document)
    }

    AndroidView(
        modifier = modifier,
        factory = { TextView(it).apply { textSize = 14f } },
        update = {
            it.setTextColor(textColor)
            it.setLinkTextColor(linkColor)
            markwon.setParsedMarkdown(it, translated ?: original)
        }
    )
}
