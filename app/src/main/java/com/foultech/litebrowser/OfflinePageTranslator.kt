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
        onComplete: (Result<Int>) -> Unit,
        onDiagnostics: (String) -> Unit = {}
    ) {
        val overallStart = android.os.SystemClock.elapsedRealtime()
        val modelStart = overallStart
        val conditions = DownloadConditions.Builder().requireWifi().build()
        translator.downloadModelIfNeeded(conditions)
            .addOnSuccessListener {
                val modelMs = android.os.SystemClock.elapsedRealtime() - modelStart
                extractAndTranslate(webView, onProgress, onComplete, onDiagnostics, overallStart, modelMs)
            }
            .addOnFailureListener { error ->
                val elapsed = android.os.SystemClock.elapsedRealtime() - overallStart
                onDiagnostics("LAPORAN DIAGNOSTIK TERJEMAHAN\\nModel: gagal\\nWaktu sebelum gagal: ${elapsed} ms")
                onComplete(Result.failure(error))
            }
    }

    private fun extractAndTranslate(
        webView: WebView,
        onProgress: (Int, Int) -> Unit,
        onComplete: (Result<Int>) -> Unit,
        onDiagnostics: (String) -> Unit,
        overallStart: Long,
        modelMs: Long
    ) {
        val extractionStart = android.os.SystemClock.elapsedRealtime()
        val extractionScript = """
            (function() {
              const excluded = 'SCRIPT,STYLE,NOSCRIPT,TEXTAREA,INPUT,SELECT,OPTION,PRE,CODE,SVG,CANVAS';
              const nodes = [];
              const visitedDocuments = new Set();
              let totalChars = 0;

              function collectFromDocument(doc) {
                if (!doc || visitedDocuments.has(doc) || nodes.length >= 900 || totalChars >= 60000) return;
                visitedDocuments.add(doc);

                try {
                  const walker = doc.createTreeWalker(doc.body || doc.documentElement, NodeFilter.SHOW_TEXT);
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

                  // Same-origin iframe documents can be inspected. Cross-origin
                  // frames are intentionally skipped by the browser security policy.
                  const frames = doc.querySelectorAll('iframe');
                  for (const frame of frames) {
                    if (nodes.length >= 900 || totalChars >= 60000) break;
                    try {
                      if (frame.contentDocument) collectFromDocument(frame.contentDocument);
                    } catch (_) {
                      // Ignore inaccessible cross-origin frames.
                    }
                  }
                } catch (_) {
                  // A frame may navigate or become inaccessible during extraction.
                }
              }

              collectFromDocument(document);
              window.__liteBrowserTranslationNodes = nodes;
              window.__liteBrowserTranslationOriginals = nodes.map(n => n.nodeValue);
              return JSON.stringify(nodes.map(n => n.nodeValue));
            })();
        """.trimIndent()

        webView.evaluateJavascript(extractionScript) { raw ->
            try {
                val encoded = JSONTokener(raw ?: "null").nextValue() as? String
                    ?: throw IllegalStateException("Halaman tidak mengembalikan teks yang bisa diterjemahkan.")
                val extractionMs = android.os.SystemClock.elapsedRealtime() - extractionStart
                val sourceTexts = JSONArray(encoded)
                val count = sourceTexts.length()
                if (count == 0) {
                    val totalMs = android.os.SystemClock.elapsedRealtime() - overallStart
                    onDiagnostics("LAPORAN DIAGNOSTIK TERJEMAHAN\\nTeks ditemukan: 0\\nModel: ${modelMs} ms\\nEkstraksi: ${extractionMs} ms\\nTotal: ${totalMs} ms")
                    onComplete(Result.success(0))
                    return@evaluateJavascript
                }

                val cacheStart = android.os.SystemClock.elapsedRealtime()
                val originals = ArrayList<String>(count)
                val translated = arrayOfNulls<String>(count)
                val uncached = ArrayList<Int>()
                for (index in 0 until count) {
                    val source = sourceTexts.getString(index)
                    originals.add(source)
                    val cached = cache[source]
                    if (cached != null) translated[index] = cached else uncached.add(index)
                }

                val cacheMs = android.os.SystemClock.elapsedRealtime() - cacheStart
                val cacheHits = count - uncached.size
                val batches = ArrayList<List<Int>>()
                var buildCursor = 0
                while (buildCursor < uncached.size) {
                    val indices = ArrayList<Int>(maxBatchNodes)
                    var batchChars = 0
                    while (buildCursor < uncached.size && indices.size < maxBatchNodes) {
                        val candidate = uncached[buildCursor]
                        val candidateLength = originals[candidate].length
                        val addedLength = candidateLength + if (indices.isEmpty()) 0 else separator.length
                        if (indices.isNotEmpty() && batchChars + addedLength > maxBatchChars) break
                        indices.add(candidate)
                        batchChars += addedLength
                        buildCursor++
                        if (batchChars >= maxBatchChars) break
                    }
                    batches.add(indices)
                }

                val batchDurations = arrayOfNulls<Long>(batches.size)
                var nextBatchIndex = 0
                var inFlight = 0
                var completedBatches = 0
                var completedTexts = 0
                var failed = false

                fun finishTranslation() {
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
                    val applyStart = android.os.SystemClock.elapsedRealtime()
                    webView.evaluateJavascript(applyScript) {
                        val applyMs = android.os.SystemClock.elapsedRealtime() - applyStart
                        val totalMs = android.os.SystemClock.elapsedRealtime() - overallStart
                        val report = buildString {
                            appendLine("LAPORAN DIAGNOSTIK TERJEMAHAN")
                            appendLine("Mode penerjemahan: 3 batch paralel")
                            appendLine("Teks halaman: $count")
                            appendLine("Cache terpakai: $cacheHits")
                            appendLine("Teks perlu diterjemahkan: ${uncached.size}")
                            appendLine("Jumlah batch: ${batches.size}")
                            appendLine("Waktu persiapan model: ${modelMs} ms")
                            appendLine("Waktu ekstraksi teks: ${extractionMs} ms")
                            appendLine("Waktu pemeriksaan cache: ${cacheMs} ms")
                            appendLine("Waktu memasukkan hasil: ${applyMs} ms")
                            appendLine("Waktu total: ${totalMs} ms")
                            appendLine("")
                            appendLine("DURASI SETIAP BATCH")
                            batchDurations.forEachIndexed { index, duration ->
                                appendLine("Batch ${index + 1}: ${duration ?: 0L} ms")
                            }
                        }
                        onDiagnostics(report)
                        onComplete(Result.success(count))
                    }
                }

                fun launchMoreBatches() {
                    if (failed) return
                    if (completedBatches == batches.size) {
                        finishTranslation()
                        return
                    }
                    while (inFlight < 3 && nextBatchIndex < batches.size) {
                        val batchIndex = nextBatchIndex++
                        val indices = batches[batchIndex]
                        inFlight++
                        val batchText = indices.joinToString(separator) { originals[it] }
                        val batchStart = android.os.SystemClock.elapsedRealtime()

                        fun completeBatch(durationMs: Long) {
                            if (failed) return
                            batchDurations[batchIndex] = durationMs
                            inFlight--
                            completedBatches++
                            completedTexts += indices.size
                            trimCache()
                            onProgress(cacheHits + completedTexts, count)
                            launchMoreBatches()
                        }

                        translator.translate(batchText)
                            .addOnSuccessListener { batchResult ->
                                val batchMs = android.os.SystemClock.elapsedRealtime() - batchStart
                                val pieces = batchResult.split(separator)
                                if (pieces.size == indices.size) {
                                    indices.forEachIndexed { position, sourceIndex ->
                                        val result = preserveBoundaryWhitespace(originals[sourceIndex], pieces[position])
                                        translated[sourceIndex] = result
                                        cache[originals[sourceIndex]] = result
                                    }
                                    completeBatch(batchMs)
                                } else {
                                    // Safe fallback for unusual model output that changes the separator.
                                    translateIndividually(indices, originals, translated) {
                                        completeBatch(android.os.SystemClock.elapsedRealtime() - batchStart)
                                    }
                                }
                            }
                            .addOnFailureListener { error ->
                                if (failed) return@addOnFailureListener
                                failed = true
                                val failedBatchMs = android.os.SystemClock.elapsedRealtime() - batchStart
                                batchDurations[batchIndex] = failedBatchMs
                                val totalMs = android.os.SystemClock.elapsedRealtime() - overallStart
                                onDiagnostics("LAPORAN DIAGNOSTIK TERJEMAHAN\\nMode: 3 batch paralel\\nGagal pada batch ${batchIndex + 1}\\nDurasi batch gagal: ${failedBatchMs} ms\\nTotal sebelum gagal: ${totalMs} ms")
                                onComplete(Result.failure(error))
                            }
                    }
                }

                if (batches.isEmpty()) finishTranslation() else launchMoreBatches()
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
                    val preserved = preserveBoundaryWhitespace(originals[index], result)
                    translated[index] = preserved
                    cache[originals[index]] = preserved
                    next()
                }
                .addOnFailureListener { next() }
        }
        next()
    }

    /**
     * ML Kit may omit whitespace at the edges of a translated text node.
     * Keep the exact leading/trailing whitespace from the source node so
     * adjacent inline elements (for example, bold labels) remain separated.
     */
    private fun preserveBoundaryWhitespace(source: String, translatedText: String): String {
        val leading = source.takeWhile { it.isWhitespace() }
        val trailing = source.takeLastWhile { it.isWhitespace() }
        return leading + translatedText.trim() + trailing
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
