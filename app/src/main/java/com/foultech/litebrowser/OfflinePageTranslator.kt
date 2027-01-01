package com.foultech.litebrowser

import android.webkit.WebView
import com.google.mlkit.common.model.DownloadConditions
import com.google.mlkit.nl.translate.Translation
import com.google.mlkit.nl.translate.TranslateLanguage
import com.google.mlkit.nl.translate.Translator
import com.google.mlkit.nl.translate.TranslatorOptions
import org.json.JSONArray
import org.json.JSONTokener
import java.text.Normalizer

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
              const visitedShadowRoots = new Set();
              let totalChars = 0;
              let shadowRootCount = 0;
              let shadowTextNodeCount = 0;
              let shadowVisibleTextNodeCount = 0;
              let shadowExcludedTextNodeCount = 0;
              let shadowHiddenTextNodeCount = 0;
              let shadowShortTextNodeCount = 0;
              let iframeCount = 0;
              let accessibleIframeCount = 0;
              let inaccessibleIframeCount = 0;
              const iframeDetails = [];

              function inspectShadowRoot(root) {
                if (!root || visitedShadowRoots.has(root)) return;
                visitedShadowRoots.add(root);
                shadowRootCount++;
                try {
                  const walker = root.ownerDocument.createTreeWalker(root, NodeFilter.SHOW_TEXT);
                  let node;
                  while ((node = walker.nextNode())) {
                    shadowTextNodeCount++;
                    const parent = node.parentElement;
                    if (!parent || parent.closest(excluded) || parent.isContentEditable) {
                      shadowExcludedTextNodeCount++;
                      continue;
                    }
                    if (!parent.getClientRects().length) {
                      shadowHiddenTextNodeCount++;
                      continue;
                    }
                    if ((node.nodeValue || '').trim().length < 2) {
                      shadowShortTextNodeCount++;
                      continue;
                    }
                    shadowVisibleTextNodeCount++;
                  }
                  const elements = root.querySelectorAll('*');
                  for (const element of elements) {
                    if (element.shadowRoot) inspectShadowRoot(element.shadowRoot);
                  }
                } catch (_) {
                  // Ignore roots that become unavailable during inspection.
                }
              }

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
                  const elements = doc.querySelectorAll('*');
                  for (const element of elements) {
                    if (element.shadowRoot) inspectShadowRoot(element.shadowRoot);
                  }

                  const frames = doc.querySelectorAll('iframe');
                  iframeCount += frames.length;
                  for (const frame of frames) {
                    try {
                      const frameDoc = frame.contentDocument;
                      if (frameDoc && frameDoc.documentElement) {
                        accessibleIframeCount++;
                        iframeDetails.push({
                          accessible: true,
                          url: frameDoc.location.href.slice(0, 180)
                        });
                        collectFromDocument(frameDoc);
                      } else {
                        inaccessibleIframeCount++;
                        iframeDetails.push({
                          accessible: false,
                          url: (frame.getAttribute('src') || '(src kosong)').slice(0, 180)
                        });
                      }
                    } catch (_) {
                      inaccessibleIframeCount++;
                      iframeDetails.push({
                        accessible: false,
                        url: (frame.getAttribute('src') || '(tidak dapat dibaca)').slice(0, 180)
                      });
                    }
                    if (nodes.length >= 900 || totalChars >= 60000) break;
                  }
                } catch (_) {
                  // A frame may navigate or become inaccessible during extraction.
                }
              }

              collectFromDocument(document);

              // Locate distinctive fragments from the two reported untranslated quotes.
              // This scans accessible text nodes without changing page content.
              const normalizeForSearch = value => {
                try { return Array.from(value.normalize('NFKD')).filter(ch => { const cp = ch.codePointAt(0); return cp < 0x300 || cp > 0x36f; }).join('').toLowerCase(); }
                catch (_) { return value.toLowerCase(); }
              };
              const targets = [
                { label: "Kalimat yang dilaporkan", fragment: "I'm being terrible." },
                { label: "Lanjutan kalimat", fragment: "Do-hyun would be so disappointed" }
              ].map(target => ({ ...target, normalizedFragment: normalizeForSearch(target.fragment) }));
              const targetChecks = targets.map(target => ({
                label: target.label,
                fragment: target.fragment,
                foundInPage: false,
                includedInExtraction: false,
                extractedIndex: -1,
                sourceText: "",
                containingElements: "",
                exclusionReason: "tidak ditemukan"
              }));
              const scannedRoots = new Set();
              function scanRoot(root) {
                if (!root || scannedRoots.has(root)) return;
                scannedRoots.add(root);
                try {
                  const doc = root.nodeType === 9 ? root : root.ownerDocument;
                  const walker = doc.createTreeWalker(root, NodeFilter.SHOW_TEXT);
                  const allText = [];
                  let node;
                  while ((node = walker.nextNode())) {
                    allText.push({ node: node, value: node.nodeValue || "" });
                  }

                  // Search concatenated text and map the match back to every
                  // text node it spans, including sentences split by inline tags.
                  const joined = allText.map(item => item.value).join("");
                  const normalizedJoined = normalizeForSearch(joined);
                  targetChecks.forEach(check => {
                    if (check.foundInPage) return;
                    const matchIndex = normalizedJoined.indexOf(check.normalizedFragment);
                    if (matchIndex < 0) return;
                    check.foundInPage = true;
                    check.sourceText = joined.slice(Math.max(0, matchIndex - 60), matchIndex + check.fragment.length + 120);
                    let offset = 0;
                    const overlapping = [];
                    for (const item of allText) {
                      const normalizedValue = normalizeForSearch(item.value);
                      const start = offset;
                      const end = start + normalizedValue.length;
                      if (end > matchIndex && start < matchIndex + check.normalizedFragment.length) {
                        const parent = item.node.parentElement;
                        const extractedIndex = nodes.indexOf(item.node);
                        let reason = "masuk ekstraksi";
                        if (extractedIndex < 0) {
                          if (!parent) reason = "tanpa elemen induk";
                          else if (parent.closest(excluded)) reason = "elemen dikecualikan: " + parent.closest(excluded).tagName;
                          else if (parent.isContentEditable) reason = "contenteditable";
                          else if (!parent.getClientRects().length) reason = "tersembunyi/tidak memiliki area tampilan";
                          else if (item.value.trim().length < 2) reason = "node terlalu pendek";
                          else reason = "tidak masuk daftar ekstraksi (perlu pemeriksaan lanjutan)";
                        }
                        overlapping.push({
                          index: extractedIndex,
                          tag: parent ? parent.tagName.toLowerCase() : "(tanpa parent)",
                          className: parent && typeof parent.className === "string" ? parent.className.slice(0, 100) : "",
                          reason: reason
                        });
                      }
                      offset = end;
                    }
                    check.includedInExtraction = overlapping.length > 0 && overlapping.every(item => item.index >= 0);
                    check.extractedIndex = overlapping.length === 1 ? overlapping[0].index : -1;
                    check.containingElements = overlapping.map(item =>
                      item.tag + (item.className ? "." + item.className.replace(/\\s+/g, ".") : "")
                    ).join(" | ").slice(0, 300);
                    check.exclusionReason = overlapping.map(item => item.reason).filter((value, index, array) => array.indexOf(value) === index).join("; ");
                  });

                  const elements = root.querySelectorAll ? root.querySelectorAll("*") : [];
                  for (const element of elements) {
                    if (element.shadowRoot) scanRoot(element.shadowRoot);
                    if (element.tagName === "IFRAME") {
                      try { if (element.contentDocument) scanRoot(element.contentDocument); } catch (_) {}
                    }
                  }
                } catch (_) {}
              }
              scanRoot(document);
              window.__liteBrowserTranslationNodes = nodes;
              window.__liteBrowserTranslationOriginals = nodes.map(n => n.nodeValue);
              return JSON.stringify({
                texts: nodes.map(n => n.nodeValue),
                targetChecks: targetChecks,
                shadowRootCount: shadowRootCount,
                shadowTextNodeCount: shadowTextNodeCount,
                shadowVisibleTextNodeCount: shadowVisibleTextNodeCount,
                shadowExcludedTextNodeCount: shadowExcludedTextNodeCount,
                shadowHiddenTextNodeCount: shadowHiddenTextNodeCount,
                shadowShortTextNodeCount: shadowShortTextNodeCount,
                extractionLimitReached: nodes.length >= 900 || totalChars >= 60000,
                iframeCount: iframeCount,
                accessibleIframeCount: accessibleIframeCount,
                inaccessibleIframeCount: inaccessibleIframeCount,
                iframeDetails: iframeDetails.slice(0, 12)
              });
            })();
        """.trimIndent()

        webView.evaluateJavascript(extractionScript) { raw ->
            try {
                val encoded = JSONTokener(raw ?: "null").nextValue() as? String
                    ?: throw IllegalStateException("Halaman tidak mengembalikan teks yang bisa diterjemahkan.")
                val extractionMs = android.os.SystemClock.elapsedRealtime() - extractionStart
                val extractionData = org.json.JSONObject(encoded)
                val sourceTexts = extractionData.getJSONArray("texts")
                val count = sourceTexts.length()
                val shadowRootCount = extractionData.optInt("shadowRootCount")
                val shadowTextNodeCount = extractionData.optInt("shadowTextNodeCount")
                val shadowVisibleTextNodeCount = extractionData.optInt("shadowVisibleTextNodeCount")
                val shadowExcludedTextNodeCount = extractionData.optInt("shadowExcludedTextNodeCount")
                val shadowHiddenTextNodeCount = extractionData.optInt("shadowHiddenTextNodeCount")
                val shadowShortTextNodeCount = extractionData.optInt("shadowShortTextNodeCount")
                val extractionLimitReached = extractionData.optBoolean("extractionLimitReached")
                val targetChecks = extractionData.optJSONArray("targetChecks") ?: JSONArray()
                val iframeCount = extractionData.optInt("iframeCount")
                val accessibleIframeCount = extractionData.optInt("accessibleIframeCount")
                val inaccessibleIframeCount = extractionData.optInt("inaccessibleIframeCount")
                val iframeDetails = extractionData.optJSONArray("iframeDetails") ?: JSONArray()
                if (count == 0) {
                    val totalMs = android.os.SystemClock.elapsedRealtime() - overallStart
                    onDiagnostics(buildString {
                        appendLine("LAPORAN DIAGNOSTIK TERJEMAHAN")
                        appendLine("Teks utama ditemukan: 0")
                        appendLine("Open Shadow Root ditemukan: $shadowRootCount")
                        appendLine("Node teks di Shadow DOM: $shadowTextNodeCount")
                        appendLine("Node Shadow DOM yang terlihat dan layak diterjemahkan: $shadowVisibleTextNodeCount")
                        appendLine("Node Shadow DOM dikecualikan: $shadowExcludedTextNodeCount")
                        appendLine("Node Shadow DOM tersembunyi: $shadowHiddenTextNodeCount")
                        appendLine("Node Shadow DOM terlalu pendek: $shadowShortTextNodeCount")
                        appendLine("Batas ekstraksi tercapai: $extractionLimitReached")
                        appendLine("Waktu persiapan model: ${modelMs} ms")
                        appendLine("Waktu ekstraksi: ${extractionMs} ms")
                        appendLine("Waktu total: ${totalMs} ms")
                    })
                    onComplete(Result.success(0))
                    return@evaluateJavascript
                }

                val cacheStart = android.os.SystemClock.elapsedRealtime()
                val originals = ArrayList<String>(count)
                val translationInputs = ArrayList<String>(count)
                val translated = arrayOfNulls<String>(count)
                val uncached = ArrayList<Int>()
                for (index in 0 until count) {
                    val source = sourceTexts.getString(index)
                    originals.add(source)
                    val normalized = normalizeMathematicalAlphanumeric(source)
                    translationInputs.add(normalized)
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
                            appendLine("Teks halaman yang diekstrak: $count")
                            appendLine("Open Shadow Root ditemukan: $shadowRootCount")
                            appendLine("Node teks di Shadow DOM: $shadowTextNodeCount")
                            appendLine("Node Shadow DOM yang terlihat dan layak diterjemahkan: $shadowVisibleTextNodeCount")
                            appendLine("Node Shadow DOM dikecualikan: $shadowExcludedTextNodeCount")
                            appendLine("Node Shadow DOM tersembunyi: $shadowHiddenTextNodeCount")
                            appendLine("Node Shadow DOM terlalu pendek: $shadowShortTextNodeCount")
                            appendLine("Batas ekstraksi tercapai: $extractionLimitReached")
                            appendLine("Jumlah iframe: $iframeCount")
                            appendLine("Iframe dapat diakses: $accessibleIframeCount")
                            appendLine("Iframe tidak dapat diakses: $inaccessibleIframeCount")
                            for (frameIndex in 0 until iframeDetails.length()) {
                                val frame = iframeDetails.optJSONObject(frameIndex) ?: continue
                                appendLine("Iframe ${frameIndex + 1}: ${if (frame.optBoolean("accessible")) "dapat diakses" else "terbatas"}")
                                appendLine("Sumber: ${frame.optString("url")}")
                            }
                            appendLine("Cache terpakai: $cacheHits")
                            appendLine("Teks perlu diterjemahkan: ${uncached.size}")
                            appendLine("Jumlah batch: ${batches.size}")
                            appendLine("Waktu persiapan model: ${modelMs} ms")
                            appendLine("Waktu ekstraksi teks: ${extractionMs} ms")
                            appendLine("Waktu pemeriksaan cache: ${cacheMs} ms")
                            appendLine("Waktu memasukkan hasil: ${applyMs} ms")
                            appendLine("Waktu total: ${totalMs} ms")
                            appendLine("")
                            appendLine("PEMERIKSAAN KUTIPAN")
                            for (targetIndex in 0 until targetChecks.length()) {
                                val target = targetChecks.optJSONObject(targetIndex) ?: continue
                                val extractedIndex = target.optInt("extractedIndex", -1)
                                val foundInPage = target.optBoolean("foundInPage")
                                val included = target.optBoolean("includedInExtraction")
                                appendLine(target.optString("label"))
                                appendLine("Ditemukan di halaman: $foundInPage")
                                appendLine("Masuk ekstraksi: $included")
                                appendLine("Elemen HTML: ${target.optString("containingElements", "(tidak diketahui)")}")
                                appendLine("Alasan tidak masuk: ${target.optString("exclusionReason", "(tidak diketahui)")}")
                                if (extractedIndex >= 0 && extractedIndex < translated.size) {
                                    appendLine("Hasil terjemahan: ${translated[extractedIndex] ?: "(kosong)"}")
                                } else {
                                    appendLine("Hasil terjemahan: tidak tersedia")
                                }
                            }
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
                        val batchText = indices.joinToString(separator) { translationInputs[it] }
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
                                        val styledResult = preserveMathematicalItalicStyle(originals[sourceIndex], pieces[position])
                                        val result = preserveBoundaryWhitespace(originals[sourceIndex], styledResult)
                                        translated[sourceIndex] = result
                                        cache[originals[sourceIndex]] = result
                                    }
                                    completeBatch(batchMs)
                                } else {
                                    // Safe fallback for unusual model output that changes the separator.
                                    translateIndividually(indices, originals, translationInputs, translated) {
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
        translationInputs: List<String>,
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
            translator.translate(translationInputs[index])
                .addOnSuccessListener { result ->
                    val styledResult = preserveMathematicalItalicStyle(originals[index], result)
                    val preserved = preserveBoundaryWhitespace(originals[index], styledResult)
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
    /**
     * Convert Unicode Mathematical Alphanumeric Symbols (for example 𝑌, 𝑜, 𝑢)
     * to ordinary letters before translation. The original DOM node is retained,
     * so its HTML styling (including italic) remains unchanged.
     */
    private fun normalizeMathematicalAlphanumeric(text: String): String {
        val result = StringBuilder(text.length)
        text.codePoints().forEach { codePoint ->
            if (codePoint == 0x210E) {
                result.append('h')
            } else if (codePoint in 0x1D400..0x1D7FF) {
                val symbol = String(Character.toChars(codePoint))
                val decomposed = Normalizer.normalize(symbol, Normalizer.Form.NFKD)
                decomposed.codePoints()
                    .filter { cp ->
                        val type = Character.getType(cp)
                        type != Character.NON_SPACING_MARK.toInt() &&
                            type != Character.COMBINING_SPACING_MARK.toInt() &&
                            type != Character.ENCLOSING_MARK.toInt()
                    }
                    .forEach { cp -> result.appendCodePoint(cp) }
            } else {
                result.appendCodePoint(codePoint)
            }
        }
        return result.toString()
    }

    /**
     * If the source uses Mathematical Italic Unicode letters, render the translated
     * Latin letters in the same style so the visual emphasis is not lost.
     */
    private fun preserveMathematicalItalicStyle(source: String, translatedText: String): String {
        val hasMathematicalItalic = source.codePoints().anyMatch { codePoint ->
            codePoint in 0x1D434..0x1D467 || codePoint == 0x210E
        }
        if (!hasMathematicalItalic) return translatedText

        val result = StringBuilder(translatedText.length)
        translatedText.codePoints().forEach { codePoint ->
            when (codePoint) {
                in 0x41..0x5A -> result.appendCodePoint(0x1D434 + (codePoint - 0x41))
                in 0x61..0x67 -> result.appendCodePoint(0x1D44E + (codePoint - 0x61))
                0x68 -> result.appendCodePoint(0x210E)
                in 0x69..0x7A -> result.appendCodePoint(0x1D44E + (codePoint - 0x61))
                else -> result.appendCodePoint(codePoint)
            }
        }
        return result.toString()
    }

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
