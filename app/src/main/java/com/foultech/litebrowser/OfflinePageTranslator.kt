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
 * Translates visible page text nodes from English to Indonesian on-device.
 * The original DOM text nodes are retained so the page can be restored.
 */
class OfflinePageTranslator {
    private val translator: Translator = Translation.getClient(
        TranslatorOptions.Builder()
            .setSourceLanguage(TranslateLanguage.ENGLISH)
            .setTargetLanguage(TranslateLanguage.INDONESIAN)
            .build()
    )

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
            .addOnFailureListener { error ->
                onComplete(Result.failure(error))
            }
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
              while ((node = walker.nextNode()) && nodes.length < 500 && totalChars < 40000) {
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

                val translated = arrayOfNulls<String>(count)
                fun translateNext(index: Int) {
                    if (index >= count) {
                        val translatedJson = JSONArray().apply {
                            translated.forEach { put(it ?: "") }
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
                        webView.evaluateJavascript(applyScript) {
                            onComplete(Result.success(count))
                        }
                        return
                    }

                    translator.translate(sourceTexts.getString(index))
                        .addOnSuccessListener { result ->
                            translated[index] = result
                            onProgress(index + 1, count)
                            translateNext(index + 1)
                        }
                        .addOnFailureListener { error ->
                            onComplete(Result.failure(error))
                        }
                }
                translateNext(0)
            } catch (error: Exception) {
                onComplete(Result.failure(error))
            }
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
        webView.evaluateJavascript(script) { result ->
            onComplete(result == "true")
        }
    }

    fun close() {
        translator.close()
    }
}
