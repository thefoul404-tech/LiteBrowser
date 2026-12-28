package com.foultech.litebrowser

import android.webkit.WebView
import com.google.mlkit.common.model.DownloadConditions
import com.google.mlkit.nl.translate.Translation
import com.google.mlkit.nl.translate.TranslateLanguage
import com.google.mlkit.nl.translate.Translator
import com.google.mlkit.nl.translate.TranslatorOptions
import org.json.JSONArray
import org.json.JSONTokener

/**
 * Translates visible page text in small batches and reuses translations
 * already seen during this browser session.
 */
class OfflinePageTranslator {
    private val translator: Translator = Translation.getClient(
        TranslatorOptions.Builder()
            .setSourceLanguage(TranslateLanguage.ENGLISH)
            .setTargetLanguage(TranslateLanguage.INDONESIAN)
            .build()
    )
    private val cache = LinkedHashMap<String, String>(256, 0.75f, true)
    private val maxCacheEntries = 1200
    // Use larger, character-bounded batches to reduce ML Kit call overhead.
    private val maxBatchNodes = 32
    private val maxBatchChars = 3500
    private val separator = "\n⟪LITEBROWSER_SEGMENT⟫\n"

    fun translate(
        webView: WebView,
        onProgress: (Int, Int) -> Unit,
        onComplete: (Result<Int>) -> Unit
    ) {
        val conditions = DownloadConditions.Builder().requireWifi().build()
        translator.downloadModelIfNeeded(conditions)
            .addOnSuccessListener {
                extractAndTranslate(webView, onProgress, onComplete)
            }
            .addOnFailureListener { error -> onComplete(Result.failure(error)) }
    }

    private fun extractAndTranslate(
        webView: WebView,
        onProgress: (Int, Int) -> Unit,
        onComplete: (Result<Int>) -> Unit
    ) {
        val extractionScript = """
            (function() {
              const excluded = 'SCRIPT,STYLE,NOSCRIPT,TEXTAREA,INPUT,SELECT,OPTION,PRE,CODE,SVG,CANVAS';
              const walker = document.createTreeWalker(document.body || document.documentElement, NodeFilter.SHOW_TEXT);
              const nodes = [];
              let totalChars = 0;
              let node;
              while ((node = walker.nextNode()) && nodes.length < 900 && totalChars < 60000) {
                const parent = node.parentElement;
                if (!parent || parent.closest(excluded) || parent.isContentEditable) continue;
                if (!parent.getClientRects().length) continue;
                const value = node.nodeValue || '';
                if (value.trim().length < 2) continue;
                nodes.push(node);
                totalChars += value.length;
              }
              window.__liteBrowserTranslationNodes = nodes;
              window.__liteBrowserTranslationOriginals = nodes.map(n => n.nodeValue);
              return JSON.stringify(nodes.map(n => n.nodeValue));
            })();
        """.trimIndent()

        webView.evaluateJavascript(extractionScript) { raw ->
            try {
                val encoded = JSONTokener(raw ?: "null").nextValue() as? String
                    ?: throw IllegalStateException("Halaman tidak mengembalikan teks yang bisa diterjemahkan.")
                val sourceTexts = JSONArray(encoded)
                val count = sourceTexts.length()
                if (count == 0) {
                    onComplete(Result.success(0))
                    return@evaluateJavascript
                }

                val originals = ArrayList<String>(count)
                val translated = arrayOfNulls<String>(count)
                val uncached = ArrayList<Int>()
                for (index in 0 until count) {
                    val source = sourceTexts.getString(index)
                    originals.add(source)
                    val cached = cache[source]
                    if (cached != null) translated[index] = cached else uncached.add(index)
                }

                var cursor = 0
                fun translateNextBatch() {
                    if (cursor >= uncached.size) {
                        val translatedJson = JSONArray().apply {
                            translated.forEachIndexed { index, value -> put(value ?: originals[index]) }
                        }.toString()
                        val applyScript = """
                            (function(values) {
                              const nodes = window.__liteBrowserTranslationNodes || [];
                              for (let i = 0; i < Math.min(nodes.length, values.length); i++) {
                                if (nodes[i] && nodes[i].isConnected) nodes[i].nodeValue = values[i];
                              }
                              window.__liteBrowserPageTranslated = true;
                              return true;
                            })($translatedJson);
                        """.trimIndent()
                        webView.evaluateJavascript(applyScript) { onComplete(Result.success(count)) }
                        return
                    }

                    val indices = ArrayList<Int>(maxBatchNodes)
                    var batchChars = 0
                    while (cursor < uncached.size && indices.size < maxBatchNodes) {
                        val candidate = uncached[cursor]
                        val candidateLength = originals[candidate].length
                        val addedLength = candidateLength + if (indices.isEmpty()) 0 else separator.length
                        if (indices.isNotEmpty() && batchChars + addedLength > maxBatchChars) break
                        indices.add(candidate)
                        batchChars += addedLength
                        cursor++
                        // A single unusually long text node is translated on its own.
                        if (batchChars >= maxBatchChars) break
                    }
                    val batchText = indices.joinToString(separator) { originals[it] }
                    translator.translate(batchText)
                        .addOnSuccessListener { batchResult ->
                            val pieces = batchResult.split(separator)
                            if (pieces.size == indices.size) {
                                indices.forEachIndexed { position, sourceIndex ->
                                    val result = pieces[position]
                                    translated[sourceIndex] = result
                                    cache[originals[sourceIndex]] = result
                                }
                            } else {
                                // Safe fallback for unusual model output that changes the separator.
                                translateIndividually(indices, originals, translated) {
                                    trimCache()
                                    onProgress(count - uncached.size + cursor, count)
                                    translateNextBatch()
                                }
                                return@addOnSuccessListener
                            }
                            trimCache()
                            onProgress(count - uncached.size + cursor, count)
                            translateNextBatch()
                        }
                        .addOnFailureListener { error -> onComplete(Result.failure(error)) }
                }

                translateNextBatch()
            } catch (error: Exception) {
                onComplete(Result.failure(error))
            }
        }
    }

    private fun translateIndividually(
        indices: List<Int>,
        originals: List<String>,
        translated: Array<String?>,
        onComplete: () -> Unit
    ) {
        var position = 0
        fun next() {
            if (position >= indices.size) {
                onComplete()
                return
            }
            val index = indices[position++]
            translator.translate(originals[index])
                .addOnSuccessListener { result ->
                    translated[index] = result
                    cache[originals[index]] = result
                    next()
                }
                .addOnFailureListener { next() }
        }
        next()
    }

    private fun trimCache() {
        while (cache.size > maxCacheEntries) {
            val iterator = cache.entries.iterator()
            if (iterator.hasNext()) {
                iterator.next()
                iterator.remove()
            } else break
        }
    }

    fun restore(webView: WebView, onComplete: (Boolean) -> Unit) {
        val script = """
            (function() {
              const nodes = window.__liteBrowserTranslationNodes || [];
              const originals = window.__liteBrowserTranslationOriginals || [];
              let restored = false;
              for (let i = 0; i < Math.min(nodes.length, originals.length); i++) {
                if (nodes[i] && nodes[i].isConnected) {
                  nodes[i].nodeValue = originals[i];
                  restored = true;
                }
              }
              window.__liteBrowserTranslationNodes = null;
              window.__liteBrowserTranslationOriginals = null;
              window.__liteBrowserPageTranslated = false;
              return restored;
            })();
        """.trimIndent()
        webView.evaluateJavascript(script) { result -> onComplete(result == "true") }
    }

    fun close() {
        translator.close()
        cache.clear()
    }
}
