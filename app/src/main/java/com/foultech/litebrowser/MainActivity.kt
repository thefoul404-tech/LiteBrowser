package com.foultech.litebrowser

import android.Manifest
import android.app.Activity
import android.app.AlertDialog
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.graphics.Color
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.net.Uri
import android.os.Bundle
import android.view.Gravity
import android.view.KeyEvent
import android.view.View
import android.view.inputmethod.EditorInfo
import android.view.inputmethod.InputMethodManager
import android.webkit.WebChromeClient
import android.webkit.WebResourceRequest
import android.webkit.WebView
import android.webkit.WebViewClient
import android.widget.Button
import android.widget.EditText
import android.widget.FrameLayout
import android.widget.LinearLayout
import android.widget.ProgressBar
import android.widget.Toast
import androidx.browser.customtabs.CustomTabsIntent
import androidx.credentials.ClearCredentialStateRequest
import androidx.credentials.CredentialManager
import androidx.credentials.CustomCredential
import androidx.credentials.GetCredentialRequest
import com.google.android.libraries.identity.googleid.GetGoogleIdOption
import com.google.android.libraries.identity.googleid.GoogleIdTokenCredential
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.launch

class MainActivity : Activity() {
    private lateinit var webView: WebView
    private lateinit var addressBar: EditText
    private lateinit var progressBar: ProgressBar
    private lateinit var backButton: Button
    private lateinit var forwardButton: Button
    private lateinit var menuButton: Button
    private var pageTranslated = false
    private var translationInProgress = false
    private var pageTranslationDialog: AlertDialog? = null
    private var pageTranslator: OfflinePageTranslator? = null
    private lateinit var webContainer: FrameLayout
    private var authPopup: WebView? = null
    private val activityScope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
    private val audioPermissionRequest = 732

    private val pageBackground = Color.rgb(247, 248, 250)
    private val accent = Color.rgb(35, 91, 145)
    private val credentialManager by lazy { CredentialManager.create(this) }
    private val profilePrefs by lazy {
        getSharedPreferences("google_profile", Context.MODE_PRIVATE)
    }
    private val browserPrefs by lazy {
        getSharedPreferences("browser_state", Context.MODE_PRIVATE)
    }

    companion object {
        private const val WEB_CLIENT_ID =
            "239542938098-4cj1sbldr8k137g0hdi7kec813id0kuo.apps.googleusercontent.com"
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        window.statusBarColor = pageBackground
        window.navigationBarColor = Color.WHITE
        window.decorView.systemUiVisibility = View.SYSTEM_UI_FLAG_LIGHT_STATUS_BAR or
            View.SYSTEM_UI_FLAG_LIGHT_NAVIGATION_BAR

        val root = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setBackgroundColor(pageBackground)
            setOnApplyWindowInsetsListener { view, insets ->
                view.setPadding(
                    view.paddingLeft,
                    insets.systemWindowInsetTop,
                    view.paddingRight,
                    insets.systemWindowInsetBottom
                )
                insets
            }
        }

        val addressRow = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding(dp(12), dp(10), dp(12), dp(8))
        }

        addressBar = EditText(this).apply {
            hint = "Cari atau masukkan alamat"
            setSingleLine(true)
            textSize = 14f
            setTextColor(Color.rgb(30, 35, 42))
            setHintTextColor(Color.GRAY)
            setPadding(dp(14), 0, dp(10), 0)
            imeOptions = EditorInfo.IME_ACTION_GO
            inputType = android.text.InputType.TYPE_CLASS_TEXT or
                android.text.InputType.TYPE_TEXT_VARIATION_URI
            setBackgroundColor(Color.WHITE)
            setOnEditorActionListener { _, actionId, event ->
                if (actionId == EditorInfo.IME_ACTION_GO ||
                    event?.keyCode == KeyEvent.KEYCODE_ENTER) {
                    navigateFromAddress()
                    true
                } else false
            }
        }
        addressRow.addView(addressBar, LinearLayout.LayoutParams(0, dp(46), 1f))

        val musicButton = makeButton("♫ Musik") { showMusicMenu() }.apply {
            textSize = 13f
            setTextColor(Color.WHITE)
            background = GradientDrawable().apply {
                setColor(accent)
                cornerRadius = dp(10).toFloat()
            }
            setPadding(dp(5), 0, dp(5), 0)
        }
        val musicParams = LinearLayout.LayoutParams(dp(76), dp(46))
        musicParams.marginStart = dp(8)
        addressRow.addView(musicButton, musicParams)

        val profileButton = makeButton("Akun") { showProfileDialog() }.apply {
            textSize = 12f
            setTextColor(accent)
            background = GradientDrawable().apply {
                setColor(Color.WHITE)
                cornerRadius = dp(10).toFloat()
                setStroke(dp(1), Color.rgb(220, 226, 233))
            }
            minWidth = dp(52)
            minimumWidth = dp(52)
            setPadding(dp(4), 0, dp(4), 0)
        }
        val profileParams = LinearLayout.LayoutParams(dp(54), dp(46))
        profileParams.marginStart = dp(6)
        addressRow.addView(profileButton, profileParams)

        menuButton = makeButton("⋮") { showBrowserMenu() }.apply {
            textSize = 23f
            setTextColor(Color.rgb(65, 75, 88))
            background = GradientDrawable().apply {
                setColor(Color.WHITE)
                cornerRadius = dp(10).toFloat()
                setStroke(dp(1), Color.rgb(220, 226, 233))
            }
            minWidth = dp(42)
            minimumWidth = dp(42)
            setPadding(0, 0, 0, 0)
        }
        val menuParams = LinearLayout.LayoutParams(dp(42), dp(46))
        menuParams.marginStart = dp(6)
        addressRow.addView(menuButton, menuParams)
        root.addView(addressRow)

        progressBar = ProgressBar(this, null, android.R.attr.progressBarStyleHorizontal).apply {
            max = 100
            progress = 0
            visibility = View.GONE
        }
        root.addView(progressBar, LinearLayout.LayoutParams(
            LinearLayout.LayoutParams.MATCH_PARENT, dp(3)
        ))

        lateinit var showNavButton: Button
        val navRow = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER
            setPadding(dp(8), 0, dp(8), 0)
        }
        backButton = makeButton("‹") { if (webView.canGoBack()) webView.goBack() }
        forwardButton = makeButton("›") { if (webView.canGoForward()) webView.goForward() }
        val reloadButton = makeButton("↻") { webView.reload() }
        val hideNavButton = makeButton("⌃") {
            navRow.visibility = View.GONE
            showNavButton.visibility = View.VISIBLE
        }
        listOf(backButton, forwardButton, reloadButton).forEach {
            it.textSize = 22f
            it.setTextColor(Color.rgb(90, 100, 112))
            it.background = null
            it.minHeight = dp(40)
            it.minimumHeight = dp(40)
            it.minWidth = 0
            it.setPadding(0, 0, 0, 0)
            navRow.addView(it, LinearLayout.LayoutParams(0, dp(40), 1f))
        }
        hideNavButton.apply {
            textSize = 16f
            setTextColor(Color.GRAY)
            background = null
            minHeight = dp(40)
            minimumHeight = dp(40)
            minWidth = dp(36)
            setPadding(0, 0, 0, 0)
        }
        navRow.addView(hideNavButton, LinearLayout.LayoutParams(dp(36), dp(40)))

        showNavButton = makeButton(">") {
            navRow.visibility = View.VISIBLE
            showNavButton.visibility = View.GONE
        }.apply {
            textSize = 19f
            setTextColor(Color.WHITE)
            background = GradientDrawable().apply {
                shape = GradientDrawable.OVAL
                setColor(accent)
            }
            minHeight = dp(44)
            minimumHeight = dp(44)
            minWidth = dp(44)
            minimumWidth = dp(44)
            setPadding(0, 0, 0, 0)
            elevation = dp(6).toFloat()
            visibility = View.GONE
        }

        webContainer = FrameLayout(this)
        webView = WebView(this).apply {
            setBackgroundColor(Color.WHITE)
            settings.javaScriptEnabled = true
            settings.domStorageEnabled = true
            settings.loadsImagesAutomatically = true
            settings.javaScriptCanOpenWindowsAutomatically = true
            settings.setSupportMultipleWindows(true)
            settings.allowFileAccess = false
            settings.allowContentAccess = false
            settings.mixedContentMode = android.webkit.WebSettings.MIXED_CONTENT_NEVER_ALLOW
            settings.setSupportZoom(true)
            settings.builtInZoomControls = true
            settings.displayZoomControls = false

            webViewClient = object : WebViewClient() {
                override fun shouldOverrideUrlLoading(
                    view: WebView?,
                    request: WebResourceRequest?
                ): Boolean {
                    val uri = request?.url ?: return false
                    if (uri.scheme.equals("https", ignoreCase = true) &&
                        uri.host.equals("accounts.google.com", ignoreCase = true)) {
                        try {
                            openGoogleAuth(uri)
                        } catch (_: Exception) {
                            startActivity(Intent(Intent.ACTION_VIEW, uri))
                        }
                        return true
                    }
                    return false
                }

                override fun onPageStarted(
                    view: WebView?, url: String?, favicon: android.graphics.Bitmap?
                ) {
                    pageTranslated = false
                    addressBar.setText(url.orEmpty())
                    if (!url.isNullOrBlank()) browserPrefs.edit().putString("last_url", url).apply()
                    updateNavigationButtons()
                }

                override fun onPageFinished(view: WebView?, url: String?) {
                    addressBar.setText(url.orEmpty())
                    if (!url.isNullOrBlank()) browserPrefs.edit().putString("last_url", url).apply()
                    updateNavigationButtons()
                }
            }
            webChromeClient = object : WebChromeClient() {
                override fun onProgressChanged(view: WebView?, newProgress: Int) {
                    progressBar.progress = newProgress
                    progressBar.visibility =
                        if (newProgress in 1..99) View.VISIBLE else View.GONE
                }

                override fun onCreateWindow(
                    view: WebView?,
                    isDialog: Boolean,
                    isUserGesture: Boolean,
                    resultMsg: android.os.Message?
                ): Boolean {
                    val message = resultMsg ?: return false
                    if (!isUserGesture) return false

                    authPopup?.let { oldPopup ->
                        webContainer.removeView(oldPopup)
                        oldPopup.destroy()
                    }

                    val popup = WebView(this@MainActivity).apply {
                        settings.javaScriptEnabled = true
                        settings.domStorageEnabled = true
                        settings.javaScriptCanOpenWindowsAutomatically = true
                        settings.setSupportMultipleWindows(true)
                        alpha = 0f
                        isFocusable = false
                        isFocusableInTouchMode = false
                        isClickable = false
                        webViewClient = object : WebViewClient() {
                            override fun shouldOverrideUrlLoading(
                                popupView: WebView?,
                                request: WebResourceRequest?
                            ): Boolean {
                                val uri = request?.url ?: return false
                                if (uri.scheme.equals("https", ignoreCase = true) &&
                                    uri.host.equals("accounts.google.com", ignoreCase = true)) {
                                    openGoogleAuth(uri)
                                    webContainer.post { closeAuthPopup() }
                                    return true
                                }
                                return false
                            }
                        }
                    }
                    authPopup = popup
                    webContainer.addView(popup, FrameLayout.LayoutParams(
                        FrameLayout.LayoutParams.MATCH_PARENT,
                        FrameLayout.LayoutParams.MATCH_PARENT
                    ))

                    val transport = message.obj as? WebView.WebViewTransport ?: run {
                        closeAuthPopup()
                        return false
                    }
                    transport.webView = popup
                    message.sendToTarget()
                    return true
                }

                override fun onCloseWindow(window: WebView?) {
                    if (window === authPopup) closeAuthPopup()
                }
            }
        }
        webContainer.addView(webView, FrameLayout.LayoutParams(
            FrameLayout.LayoutParams.MATCH_PARENT,
            FrameLayout.LayoutParams.MATCH_PARENT
        ))
        val floatingButtonParams = FrameLayout.LayoutParams(dp(44), dp(44)).apply {
            gravity = Gravity.BOTTOM or Gravity.END
            setMargins(0, 0, dp(16), dp(16))
        }
        val navOverlayParams = FrameLayout.LayoutParams(
            FrameLayout.LayoutParams.MATCH_PARENT,
            FrameLayout.LayoutParams.WRAP_CONTENT
        ).apply {
            gravity = Gravity.BOTTOM
        }
        webContainer.addView(navRow, navOverlayParams)
        webContainer.addView(showNavButton, floatingButtonParams)
        root.addView(webContainer, LinearLayout.LayoutParams(
            LinearLayout.LayoutParams.MATCH_PARENT, 0, 1f
        ))

        setContentView(root)
        root.requestApplyInsets()
        if (savedInstanceState != null) {
            webView.restoreState(savedInstanceState)
        } else {
            val lastUrl = browserPrefs.getString("last_url", null)
            webView.loadUrl(lastUrl?.takeIf { it.startsWith("https://") || it.startsWith("http://") }
                ?: "https://www.google.com")
        }
        updateNavigationButtons()
    }

    private fun showMusicMenu() {
        AlertDialog.Builder(this)
            .setTitle("Musik")
            .setItems(arrayOf("Perpustakaan MP3", "Playlist", "Mode putar")) { _, which ->
                when (which) {
                    0 -> openAudioPicker()
                    1 -> showPlaylist()
                    2 -> showPlaybackModeDialog()
                }
            }
            .show()
    }

    private fun showPlaylist() {
        val prefs = getSharedPreferences("audio_playlist", Context.MODE_PRIVATE)
        val raw = prefs.getString("queue_json", null)
        val uris = mutableListOf<Uri>()
        if (!raw.isNullOrBlank()) {
            try {
                val array = org.json.JSONArray(raw)
                for (i in 0 until array.length()) {
                    val value = array.optString(i)
                    if (value.isNotBlank()) uris.add(Uri.parse(value))
                }
            } catch (_: Exception) { }
        } else {
            prefs.getStringSet("queue", emptySet())?.forEach { value ->
                try { uris.add(Uri.parse(value)) } catch (_: Exception) { }
            }
        }
        if (uris.isEmpty()) {
            AlertDialog.Builder(this).setTitle("Playlist")
                .setMessage("Playlist masih kosong. Tambahkan lagu dari Perpustakaan MP3.")
                .setPositiveButton("Buka perpustakaan") { _, _ -> openAudioPicker() }
                .setNegativeButton("Tutup", null).show()
            return
        }
        val names = uris.mapIndexed { index, uri ->
            var name = uri.lastPathSegment?.substringAfterLast('/')?.substringAfterLast(':')
                ?.takeIf { it.isNotBlank() } ?: "Audio " + (index + 1)
            try {
                contentResolver.query(uri, arrayOf(android.provider.MediaStore.Audio.Media.DISPLAY_NAME), null, null, null)?.use { cursor ->
                    if (cursor.moveToFirst()) {
                        val col = cursor.getColumnIndex(android.provider.MediaStore.Audio.Media.DISPLAY_NAME)
                        if (col >= 0) name = cursor.getString(col) ?: name
                    }
                }
            } catch (_: Exception) { }
            name
        }.toTypedArray()
        AlertDialog.Builder(this).setTitle("Playlist (" + uris.size + " lagu)")
            .setItems(names) { _, which ->
                sendAudioCommand(AudioPlaybackService.ACTION_PLAY_URI, uris, which)
                Toast.makeText(this, "Memutar: " + names[which], Toast.LENGTH_SHORT).show()
            }
            .setPositiveButton("Tambah lagu") { _, _ -> openAudioPicker() }
            .setNegativeButton("Tutup", null).show()
    }

    private fun openAudioPicker() {
        val permission = if (android.os.Build.VERSION.SDK_INT >= 33) {
            Manifest.permission.READ_MEDIA_AUDIO
        } else {
            Manifest.permission.READ_EXTERNAL_STORAGE
        }
        if (checkSelfPermission(permission) != PackageManager.PERMISSION_GRANTED) {
            requestPermissions(arrayOf(permission), audioPermissionRequest)
            return
        }
        showMp3Library()
    }

    override fun onRequestPermissionsResult(
        requestCode: Int, permissions: Array<out String>, grantResults: IntArray
    ) {
        super.onRequestPermissionsResult(requestCode, permissions, grantResults)
        if (requestCode == audioPermissionRequest) {
            if (grantResults.isNotEmpty() && grantResults[0] == PackageManager.PERMISSION_GRANTED) {
                showMp3Library()
            } else {
                Toast.makeText(this, "Izin akses audio diperlukan untuk menampilkan file MP3.", Toast.LENGTH_LONG).show()
            }
        }
    }
    private fun showMp3Library() {
        val songs = mutableListOf<Pair<Uri, String>>()
        val collection = android.provider.MediaStore.Audio.Media.EXTERNAL_CONTENT_URI
        val projection = arrayOf(
            android.provider.MediaStore.Audio.Media._ID,
            android.provider.MediaStore.Audio.Media.DISPLAY_NAME
        )
        val selection = "(${android.provider.MediaStore.Audio.Media.MIME_TYPE}=? OR ${android.provider.MediaStore.Audio.Media.DISPLAY_NAME} LIKE ?)"
        val selectionArgs = arrayOf("audio/mpeg", "%.mp3")
        val sortOrder = "${android.provider.MediaStore.Audio.Media.DISPLAY_NAME} COLLATE NOCASE ASC"
        try {
            contentResolver.query(collection, projection, selection, selectionArgs, sortOrder)?.use { cursor ->
                val idColumn = cursor.getColumnIndexOrThrow(android.provider.MediaStore.Audio.Media._ID)
                val nameColumn = cursor.getColumnIndexOrThrow(android.provider.MediaStore.Audio.Media.DISPLAY_NAME)
                while (cursor.moveToNext()) {
                    val id = cursor.getLong(idColumn)
                    val name = cursor.getString(nameColumn) ?: "Audio MP3"
                    songs.add(android.content.ContentUris.withAppendedId(collection, id) to name)
                }
            }
        } catch (error: Exception) {
            Toast.makeText(this, "Tidak dapat membaca daftar MP3: ${error.localizedMessage}", Toast.LENGTH_LONG).show()
            return
        }

        if (songs.isEmpty()) {
            AlertDialog.Builder(this)
                .setTitle("Musik")
                .setMessage("Tidak ditemukan file MP3 di penyimpanan HP.")
                .setPositiveButton("OK", null)
                .show()
            return
        }

        val names = songs.map { it.second }.toTypedArray()
        AlertDialog.Builder(this)
            .setTitle("Perpustakaan MP3 (${songs.size})")
            .setItems(names) { _, which ->
                val allUris = songs.map { it.first }
                sendAudioCommand(AudioPlaybackService.ACTION_PLAY_URI, allUris, which)
                Toast.makeText(this, "Memutar: ${songs[which].second}", Toast.LENGTH_SHORT).show()
            }
            .setPositiveButton("Mode putar") { _, _ ->
                showPlaybackModeDialog()
            }
            .setNeutralButton("Tambah ke playlist") { _, _ ->
                showAddMp3ToPlaylist(songs)
            }
            .setNegativeButton("Tutup", null)
            .show()
    }

    private fun showAddMp3ToPlaylist(songs: List<Pair<Uri, String>>) {
        val selected = BooleanArray(songs.size)
        val names = songs.map { it.second }.toTypedArray()
        AlertDialog.Builder(this)
            .setTitle("Pilih lagu untuk playlist")
            .setMultiChoiceItems(names, selected) { _, which, checked -> selected[which] = checked }
            .setPositiveButton("Tambahkan") { _, _ ->
                val chosen = songs.indices.filter { selected[it] }.map { songs[it].first }
                if (chosen.isNotEmpty()) {
                    sendAudioCommand(AudioPlaybackService.ACTION_ADD_QUEUE, chosen)
                    Toast.makeText(this, "${chosen.size} lagu ditambahkan ke playlist.", Toast.LENGTH_SHORT).show()
                }
            }
            .setNegativeButton("Batal", null)
            .show()
    }

    private fun sendAudioCommand(action: String, uris: List<Uri>, startIndex: Int = 0) {
        if (uris.isEmpty()) return
        val serviceIntent = Intent(this, AudioPlaybackService::class.java).apply {
            this.action = action
            putParcelableArrayListExtra(AudioPlaybackService.EXTRA_URIS, ArrayList(uris))
            if (action == AudioPlaybackService.ACTION_PLAY_URI) {
                putExtra(AudioPlaybackService.EXTRA_INDEX, startIndex)
            }
        }
        try {
            if (android.os.Build.VERSION.SDK_INT >= 26) startForegroundService(serviceIntent)
            else startService(serviceIntent)
        } catch (error: Exception) {
            Toast.makeText(this, "Pemutar musik gagal dijalankan: ${error.localizedMessage}", Toast.LENGTH_LONG).show()
        }
    }

    private fun showPlaybackModeDialog() {
        val prefs = getSharedPreferences("audio_playlist", Context.MODE_PRIVATE)
        val current = prefs.getInt("play_mode", 0).coerceIn(0, 2)
        val modes = arrayOf("Berurutan", "Ulangi satu lagu", "Ulangi semua")
        AlertDialog.Builder(this)
            .setTitle("Mode pemutaran")
            .setSingleChoiceItems(modes, current) { dialog, which ->
                prefs.edit().putInt("play_mode", which).apply()
                val message = when (which) {
                    1 -> "Mode ulangi satu lagu aktif."
                    2 -> "Mode ulangi semua aktif."
                    else -> "Mode berurutan aktif."
                }
                Toast.makeText(this, message, Toast.LENGTH_SHORT).show()
                dialog.dismiss()
            }
            .setNegativeButton("Tutup", null)
            .show()
    }

    private fun showBrowserMenu() {
        val action = when {
            translationInProgress -> arrayOf("Terjemahan sedang berlangsung…")
            pageTranslated -> arrayOf("Kembalikan ke bahasa asli")
            else -> arrayOf("Terjemahkan halaman (Inggris → Indonesia)")
        }
        AlertDialog.Builder(this)
            .setTitle("Menu")
            .setItems(action) { _, _ ->
                when {
                    translationInProgress -> Toast.makeText(
                        this,
                        "Terjemahan masih berjalan. Kamu bisa menunggu; tidak perlu memulai ulang aplikasi.",
                        Toast.LENGTH_LONG
                    ).show()
                    pageTranslated -> restorePageTranslation()
                    else -> translateCurrentPage()
                }
            }
            .show()
    }

    private fun translateCurrentPage() {
        if (translationInProgress) return
        translationInProgress = true
        val dialog = AlertDialog.Builder(this)
            .setTitle("Terjemahkan halaman")
            .setMessage(
                "Menyiapkan model Inggris–Indonesia. Jika baru pertama kali, model sekitar 30 MB akan diunduh melalui Wi-Fi."
            )
            .setNegativeButton("Tutup", null)
            .create()
        pageTranslationDialog = dialog
        dialog.show()

        val translator = pageTranslator ?: OfflinePageTranslator().also {
            pageTranslator = it
        }
        translator.translate(
            webView,
            onProgress = { completed, total ->
                if (dialog.isShowing) {
                    dialog.setMessage("Menerjemahkan bagian teks $completed dari $total…")
                }
            },
            onComplete = { result ->
                translationInProgress = false
                if (dialog.isShowing) dialog.dismiss()
                pageTranslationDialog = null
                result.onSuccess { count ->
                    pageTranslated = count > 0
                    val message = if (count > 0) {
                        "Halaman berhasil diterjemahkan ke bahasa Indonesia."
                    } else {
                        "Tidak ditemukan teks halaman yang dapat diterjemahkan."
                    }
                    Toast.makeText(this, message, Toast.LENGTH_LONG).show()
                }.onFailure { error ->
                    AlertDialog.Builder(this)
                        .setTitle("Terjemahan gagal")
                        .setMessage(
                            "LiteBrowser tidak dapat menerjemahkan halaman. Pastikan internet tersedia saat model pertama kali diunduh melalui Wi-Fi, lalu coba lagi.\\n\\n${error.localizedMessage ?: error.javaClass.simpleName}"
                        )
                        .setPositiveButton("OK", null)
                        .show()
                }
            }
        )
    }

    private fun restorePageTranslation() {
        val translator = pageTranslator
        if (translator == null || !pageTranslated) return
        translator.restore(webView) { restored ->
            pageTranslated = false
            Toast.makeText(
                this,
                if (restored) "Bahasa asli halaman dipulihkan." else "Tidak ada teks asli yang dapat dipulihkan.",
                Toast.LENGTH_LONG
            ).show()
        }
    }
    private fun showProfileDialog() {
        val email = profilePrefs.getString("email", null)
        val name = profilePrefs.getString("name", null)
        val message = if (email.isNullOrBlank()) {
            "Belum ada akun Google yang terhubung ke LiteBrowser."
        } else {
            "Akun terhubung:\n${name.orEmpty()}\n$email\n\n" +
                "Koneksi ini digunakan untuk menampilkan identitas profil di LiteBrowser. " +
                "Ini tidak otomatis membagikan sesi login ke situs web."
        }
        val builder = AlertDialog.Builder(this)
            .setTitle("Profil LiteBrowser")
            .setMessage(message)
            .setPositiveButton(if (email.isNullOrBlank()) "Hubungkan Google" else "Ganti akun") { _, _ ->
                connectGoogleAccount()
            }
            .setNegativeButton("Tutup", null)
        if (!email.isNullOrBlank()) {
            builder.setNeutralButton("Putuskan") { _, _ -> disconnectGoogleAccount() }
        }
        builder.show()
    }

    private fun connectGoogleAccount() {
        val googleIdOption = GetGoogleIdOption.Builder()
            .setFilterByAuthorizedAccounts(false)
            .setServerClientId(WEB_CLIENT_ID)
            .setAutoSelectEnabled(false)
            .build()
        val request = GetCredentialRequest.Builder()
            .addCredentialOption(googleIdOption)
            .build()

        activityScope.launch {
            try {
                val result = credentialManager.getCredential(
                    context = this@MainActivity,
                    request = request
                )
                val credential = result.credential
                if (credential is CustomCredential &&
                    credential.type == GoogleIdTokenCredential.TYPE_GOOGLE_ID_TOKEN_CREDENTIAL) {
                    val googleCredential = GoogleIdTokenCredential.createFrom(credential.data)
                    profilePrefs.edit()
                        .putString("email", googleCredential.id)
                        .putString("name", googleCredential.displayName.orEmpty())
                        .putString("photo", googleCredential.profilePictureUri?.toString().orEmpty())
                        .apply()
                    showConnectedProfile(googleCredential)
                } else {
                    showAccountError("Google tidak mengembalikan kredensial akun yang dikenali.")
                }
            } catch (e: Exception) {
                showAccountError(
                    when (e) {
                        is androidx.credentials.exceptions.GetCredentialCancellationException ->
                            "Pemilihan akun dibatalkan."
                        else -> "Tidak dapat menghubungkan akun Google. Periksa koneksi internet dan konfigurasi OAuth, lalu coba lagi.\n\nDetail: ${e.localizedMessage ?: e.javaClass.simpleName}"
                    }
                )
            }
        }
    }

    private fun showConnectedProfile(credential: GoogleIdTokenCredential) {
        AlertDialog.Builder(this)
            .setTitle("Akun Google terhubung")
            .setMessage(
                "${credential.displayName.orEmpty()}\n${credential.id}\n\n" +
                    "Profil berhasil disimpan di perangkat ini."
            )
            .setPositiveButton("Selesai", null)
            .show()
    }

    private fun disconnectGoogleAccount() {
        profilePrefs.edit().clear().apply()
        activityScope.launch {
            try {
                credentialManager.clearCredentialState(ClearCredentialStateRequest())
            } catch (_: Exception) {
                // Local profile is cleared even if provider state cleanup is unavailable.
            }
            AlertDialog.Builder(this@MainActivity)
                .setTitle("Akun diputuskan")
                .setMessage("Informasi profil lokal LiteBrowser telah dihapus.")
                .setPositiveButton("OK", null)
                .show()
        }
    }

    private fun showAccountError(message: String) {
        if (isFinishing || isDestroyed) return
        AlertDialog.Builder(this)
            .setTitle("Google Sign-In")
            .setMessage(message)
            .setPositiveButton("OK", null)
            .show()
    }

    private fun openGoogleAuth(uri: Uri) {
        try {
            CustomTabsIntent.Builder().build().launchUrl(this, uri)
        } catch (_: Exception) {
            startActivity(Intent(Intent.ACTION_VIEW, uri))
        }
    }

    private fun closeAuthPopup() {
        authPopup?.let { popup ->
            webContainer.removeView(popup)
            popup.stopLoading()
            popup.destroy()
        }
        authPopup = null
    }

    private fun navigateFromAddress() {
        val raw = addressBar.text.toString().trim()
        if (raw.isEmpty()) return
        val target = when {
            raw.contains(" ") ->
                "https://www.google.com/search?q=${Uri.encode(raw)}"
            raw.startsWith("https://", true) || raw.startsWith("http://", true) -> raw
            raw.contains(".") -> "https://$raw"
            else -> "https://www.google.com/search?q=${Uri.encode(raw)}"
        }
        (getSystemService(Context.INPUT_METHOD_SERVICE) as InputMethodManager)
            .hideSoftInputFromWindow(addressBar.windowToken, 0)
        webView.loadUrl(target)
        addressBar.clearFocus()
    }

    private fun makeButton(label: String, action: () -> Unit): Button =
        Button(this).apply {
            text = label
            textSize = 14f
            isAllCaps = false
            typeface = Typeface.DEFAULT_BOLD
            setOnClickListener { action() }
        }

    private fun updateNavigationButtons() {
        if (!::webView.isInitialized) return
        backButton.isEnabled = webView.canGoBack()
        forwardButton.isEnabled = webView.canGoForward()
        backButton.alpha = if (backButton.isEnabled) 1f else 0.4f
        forwardButton.alpha = if (forwardButton.isEnabled) 1f else 0.4f
    }

    override fun onDestroy() {
        if (::webView.isInitialized) {
            webView.url?.let { browserPrefs.edit().putString("last_url", it).apply() }
        }
        activityScope.cancel()
        pageTranslationDialog?.dismiss()
        pageTranslator?.close()
        pageTranslator = null
        closeAuthPopup()
        if (::webView.isInitialized) webView.destroy()
        super.onDestroy()
    }

    override fun onSaveInstanceState(outState: Bundle) {
        super.onSaveInstanceState(outState)
        if (::webView.isInitialized) webView.saveState(outState)
    }

    @Deprecated("Deprecated in Android API")
    override fun onBackPressed() {
        if (::webView.isInitialized && webView.canGoBack()) {
            webView.goBack()
        } else {
            super.onBackPressed()
        }
    }

    private fun dp(value: Int): Int =
        (value * resources.displayMetrics.density).toInt()
}
}{index + 1}"
            try {
                contentResolver.query(uri, arrayOf(android.provider.MediaStore.Audio.Media.DISPLAY_NAME), null, null, null)?.use { cursor ->
                    if (cursor.moveToFirst()) {
                        val col = cursor.getColumnIndex(android.provider.MediaStore.Audio.Media.DISPLAY_NAME)
                        if (col >= 0) name = cursor.getString(col) ?: name
                    }
                }
            } catch (_: Exception) { }
            name
        }.toTypedArray()
        AlertDialog.Builder(this).setTitle("Playlist (${ '
        val permission = if (android.os.Build.VERSION.SDK_INT >= 33) {
            Manifest.permission.READ_MEDIA_AUDIO
        } else {
            Manifest.permission.READ_EXTERNAL_STORAGE
        }
        if (checkSelfPermission(permission) != PackageManager.PERMISSION_GRANTED) {
            requestPermissions(arrayOf(permission), audioPermissionRequest)
            return
        }
        showMp3Library()
    }

    override fun onRequestPermissionsResult(
        requestCode: Int, permissions: Array<out String>, grantResults: IntArray
    ) {
        super.onRequestPermissionsResult(requestCode, permissions, grantResults)
        if (requestCode == audioPermissionRequest) {
            if (grantResults.isNotEmpty() && grantResults[0] == PackageManager.PERMISSION_GRANTED) {
                showMp3Library()
            } else {
                Toast.makeText(this, "Izin akses audio diperlukan untuk menampilkan file MP3.", Toast.LENGTH_LONG).show()
            }
        }
    }

    private fun showMp3Library() {
        val songs = mutableListOf<Pair<Uri, String>>()
        val collection = android.provider.MediaStore.Audio.Media.EXTERNAL_CONTENT_URI
        val projection = arrayOf(
            android.provider.MediaStore.Audio.Media._ID,
            android.provider.MediaStore.Audio.Media.DISPLAY_NAME
        )
        val selection = "(${android.provider.MediaStore.Audio.Media.MIME_TYPE}=? OR ${android.provider.MediaStore.Audio.Media.DISPLAY_NAME} LIKE ?)"
        val selectionArgs = arrayOf("audio/mpeg", "%.mp3")
        val sortOrder = "${android.provider.MediaStore.Audio.Media.DISPLAY_NAME} COLLATE NOCASE ASC"
        try {
            contentResolver.query(collection, projection, selection, selectionArgs, sortOrder)?.use { cursor ->
                val idColumn = cursor.getColumnIndexOrThrow(android.provider.MediaStore.Audio.Media._ID)
                val nameColumn = cursor.getColumnIndexOrThrow(android.provider.MediaStore.Audio.Media.DISPLAY_NAME)
                while (cursor.moveToNext()) {
                    val id = cursor.getLong(idColumn)
                    val name = cursor.getString(nameColumn) ?: "Audio MP3"
                    songs.add(android.content.ContentUris.withAppendedId(collection, id) to name)
                }
            }
        } catch (error: Exception) {
            Toast.makeText(this, "Tidak dapat membaca daftar MP3: ${error.localizedMessage}", Toast.LENGTH_LONG).show()
            return
        }

        if (songs.isEmpty()) {
            AlertDialog.Builder(this)
                .setTitle("Musik")
                .setMessage("Tidak ditemukan file MP3 di penyimpanan HP.")
                .setPositiveButton("OK", null)
                .show()
            return
        }

        val names = songs.map { it.second }.toTypedArray()
        AlertDialog.Builder(this)
            .setTitle("Perpustakaan MP3 (${songs.size})")
            .setItems(names) { _, which ->
                val allUris = songs.map { it.first }
                sendAudioCommand(AudioPlaybackService.ACTION_PLAY_URI, allUris, which)
                Toast.makeText(this, "Memutar: ${songs[which].second}", Toast.LENGTH_SHORT).show()
            }
            .setPositiveButton("Mode putar") { _, _ ->
                showPlaybackModeDialog()
            }
            .setNeutralButton("Tambah ke playlist") { _, _ ->
                showAddMp3ToPlaylist(songs)
            }
            .setNegativeButton("Tutup", null)
            .show()
    }

    private fun showAddMp3ToPlaylist(songs: List<Pair<Uri, String>>) {
        val selected = BooleanArray(songs.size)
        val names = songs.map { it.second }.toTypedArray()
        AlertDialog.Builder(this)
            .setTitle("Pilih lagu untuk playlist")
            .setMultiChoiceItems(names, selected) { _, which, checked -> selected[which] = checked }
            .setPositiveButton("Tambahkan") { _, _ ->
                val chosen = songs.indices.filter { selected[it] }.map { songs[it].first }
                if (chosen.isNotEmpty()) {
                    sendAudioCommand(AudioPlaybackService.ACTION_ADD_QUEUE, chosen)
                    Toast.makeText(this, "${chosen.size} lagu ditambahkan ke playlist.", Toast.LENGTH_SHORT).show()
                }
            }
            .setNegativeButton("Batal", null)
            .show()
    }

    private fun sendAudioCommand(action: String, uris: List<Uri>, startIndex: Int = 0) {
        if (uris.isEmpty()) return
        val serviceIntent = Intent(this, AudioPlaybackService::class.java).apply {
            this.action = action
            putParcelableArrayListExtra(AudioPlaybackService.EXTRA_URIS, ArrayList(uris))
            if (action == AudioPlaybackService.ACTION_PLAY_URI) {
                putExtra(AudioPlaybackService.EXTRA_INDEX, startIndex)
            }
        }
        try {
            if (android.os.Build.VERSION.SDK_INT >= 26) startForegroundService(serviceIntent)
            else startService(serviceIntent)
        } catch (error: Exception) {
            Toast.makeText(this, "Pemutar musik gagal dijalankan: ${error.localizedMessage}", Toast.LENGTH_LONG).show()
        }
    }

    private fun showPlaybackModeDialog() {
        val prefs = getSharedPreferences("audio_playlist", Context.MODE_PRIVATE)
        val current = prefs.getInt("play_mode", 0).coerceIn(0, 2)
        val modes = arrayOf("Berurutan", "Ulangi satu lagu", "Ulangi semua")
        AlertDialog.Builder(this)
            .setTitle("Mode pemutaran")
            .setSingleChoiceItems(modes, current) { dialog, which ->
                prefs.edit().putInt("play_mode", which).apply()
                val message = when (which) {
                    1 -> "Mode ulangi satu lagu aktif."
                    2 -> "Mode ulangi semua aktif."
                    else -> "Mode berurutan aktif."
                }
                Toast.makeText(this, message, Toast.LENGTH_SHORT).show()
                dialog.dismiss()
            }
            .setNegativeButton("Tutup", null)
            .show()
    }

    private fun showBrowserMenu() {
        val action = when {
            translationInProgress -> arrayOf("Terjemahan sedang berlangsung…")
            pageTranslated -> arrayOf("Kembalikan ke bahasa asli")
            else -> arrayOf("Terjemahkan halaman (Inggris → Indonesia)")
        }
        AlertDialog.Builder(this)
            .setTitle("Menu")
            .setItems(action) { _, _ ->
                when {
                    translationInProgress -> Toast.makeText(
                        this,
                        "Terjemahan masih berjalan. Kamu bisa menunggu; tidak perlu memulai ulang aplikasi.",
                        Toast.LENGTH_LONG
                    ).show()
                    pageTranslated -> restorePageTranslation()
                    else -> translateCurrentPage()
                }
            }
            .show()
    }

    private fun translateCurrentPage() {
        if (translationInProgress) return
        translationInProgress = true
        val dialog = AlertDialog.Builder(this)
            .setTitle("Terjemahkan halaman")
            .setMessage(
                "Menyiapkan model Inggris–Indonesia. Jika baru pertama kali, model sekitar 30 MB akan diunduh melalui Wi-Fi."
            )
            .setNegativeButton("Tutup", null)
            .create()
        pageTranslationDialog = dialog
        dialog.show()

        val translator = pageTranslator ?: OfflinePageTranslator().also {
            pageTranslator = it
        }
        translator.translate(
            webView,
            onProgress = { completed, total ->
                if (dialog.isShowing) {
                    dialog.setMessage("Menerjemahkan bagian teks $completed dari $total…")
                }
            },
            onComplete = { result ->
                translationInProgress = false
                if (dialog.isShowing) dialog.dismiss()
                pageTranslationDialog = null
                result.onSuccess { count ->
                    pageTranslated = count > 0
                    val message = if (count > 0) {
                        "Halaman berhasil diterjemahkan ke bahasa Indonesia."
                    } else {
                        "Tidak ditemukan teks halaman yang dapat diterjemahkan."
                    }
                    Toast.makeText(this, message, Toast.LENGTH_LONG).show()
                }.onFailure { error ->
                    AlertDialog.Builder(this)
                        .setTitle("Terjemahan gagal")
                        .setMessage(
                            "LiteBrowser tidak dapat menerjemahkan halaman. Pastikan internet tersedia saat model pertama kali diunduh melalui Wi-Fi, lalu coba lagi.\\n\\n${error.localizedMessage ?: error.javaClass.simpleName}"
                        )
                        .setPositiveButton("OK", null)
                        .show()
                }
            }
        )
    }

    private fun restorePageTranslation() {
        val translator = pageTranslator
        if (translator == null || !pageTranslated) return
        translator.restore(webView) { restored ->
            pageTranslated = false
            Toast.makeText(
                this,
                if (restored) "Bahasa asli halaman dipulihkan." else "Tidak ada teks asli yang dapat dipulihkan.",
                Toast.LENGTH_LONG
            ).show()
        }
    }
    private fun showProfileDialog() {
        val email = profilePrefs.getString("email", null)
        val name = profilePrefs.getString("name", null)
        val message = if (email.isNullOrBlank()) {
            "Belum ada akun Google yang terhubung ke LiteBrowser."
        } else {
            "Akun terhubung:\n${name.orEmpty()}\n$email\n\n" +
                "Koneksi ini digunakan untuk menampilkan identitas profil di LiteBrowser. " +
                "Ini tidak otomatis membagikan sesi login ke situs web."
        }
        val builder = AlertDialog.Builder(this)
            .setTitle("Profil LiteBrowser")
            .setMessage(message)
            .setPositiveButton(if (email.isNullOrBlank()) "Hubungkan Google" else "Ganti akun") { _, _ ->
                connectGoogleAccount()
            }
            .setNegativeButton("Tutup", null)
        if (!email.isNullOrBlank()) {
            builder.setNeutralButton("Putuskan") { _, _ -> disconnectGoogleAccount() }
        }
        builder.show()
    }

    private fun connectGoogleAccount() {
        val googleIdOption = GetGoogleIdOption.Builder()
            .setFilterByAuthorizedAccounts(false)
            .setServerClientId(WEB_CLIENT_ID)
            .setAutoSelectEnabled(false)
            .build()
        val request = GetCredentialRequest.Builder()
            .addCredentialOption(googleIdOption)
            .build()

        activityScope.launch {
            try {
                val result = credentialManager.getCredential(
                    context = this@MainActivity,
                    request = request
                )
                val credential = result.credential
                if (credential is CustomCredential &&
                    credential.type == GoogleIdTokenCredential.TYPE_GOOGLE_ID_TOKEN_CREDENTIAL) {
                    val googleCredential = GoogleIdTokenCredential.createFrom(credential.data)
                    profilePrefs.edit()
                        .putString("email", googleCredential.id)
                        .putString("name", googleCredential.displayName.orEmpty())
                        .putString("photo", googleCredential.profilePictureUri?.toString().orEmpty())
                        .apply()
                    showConnectedProfile(googleCredential)
                } else {
                    showAccountError("Google tidak mengembalikan kredensial akun yang dikenali.")
                }
            } catch (e: Exception) {
                showAccountError(
                    when (e) {
                        is androidx.credentials.exceptions.GetCredentialCancellationException ->
                            "Pemilihan akun dibatalkan."
                        else -> "Tidak dapat menghubungkan akun Google. Periksa koneksi internet dan konfigurasi OAuth, lalu coba lagi.\n\nDetail: ${e.localizedMessage ?: e.javaClass.simpleName}"
                    }
                )
            }
        }
    }

    private fun showConnectedProfile(credential: GoogleIdTokenCredential) {
        AlertDialog.Builder(this)
            .setTitle("Akun Google terhubung")
            .setMessage(
                "${credential.displayName.orEmpty()}\n${credential.id}\n\n" +
                    "Profil berhasil disimpan di perangkat ini."
            )
            .setPositiveButton("Selesai", null)
            .show()
    }

    private fun disconnectGoogleAccount() {
        profilePrefs.edit().clear().apply()
        activityScope.launch {
            try {
                credentialManager.clearCredentialState(ClearCredentialStateRequest())
            } catch (_: Exception) {
                // Local profile is cleared even if provider state cleanup is unavailable.
            }
            AlertDialog.Builder(this@MainActivity)
                .setTitle("Akun diputuskan")
                .setMessage("Informasi profil lokal LiteBrowser telah dihapus.")
                .setPositiveButton("OK", null)
                .show()
        }
    }

    private fun showAccountError(message: String) {
        if (isFinishing || isDestroyed) return
        AlertDialog.Builder(this)
            .setTitle("Google Sign-In")
            .setMessage(message)
            .setPositiveButton("OK", null)
            .show()
    }

    private fun openGoogleAuth(uri: Uri) {
        try {
            CustomTabsIntent.Builder().build().launchUrl(this, uri)
        } catch (_: Exception) {
            startActivity(Intent(Intent.ACTION_VIEW, uri))
        }
    }

    private fun closeAuthPopup() {
        authPopup?.let { popup ->
            webContainer.removeView(popup)
            popup.stopLoading()
            popup.destroy()
        }
        authPopup = null
    }

    private fun navigateFromAddress() {
        val raw = addressBar.text.toString().trim()
        if (raw.isEmpty()) return
        val target = when {
            raw.contains(" ") ->
                "https://www.google.com/search?q=${Uri.encode(raw)}"
            raw.startsWith("https://", true) || raw.startsWith("http://", true) -> raw
            raw.contains(".") -> "https://$raw"
            else -> "https://www.google.com/search?q=${Uri.encode(raw)}"
        }
        (getSystemService(Context.INPUT_METHOD_SERVICE) as InputMethodManager)
            .hideSoftInputFromWindow(addressBar.windowToken, 0)
        webView.loadUrl(target)
        addressBar.clearFocus()
    }

    private fun makeButton(label: String, action: () -> Unit): Button =
        Button(this).apply {
            text = label
            textSize = 14f
            isAllCaps = false
            typeface = Typeface.DEFAULT_BOLD
            setOnClickListener { action() }
        }

    private fun updateNavigationButtons() {
        if (!::webView.isInitialized) return
        backButton.isEnabled = webView.canGoBack()
        forwardButton.isEnabled = webView.canGoForward()
        backButton.alpha = if (backButton.isEnabled) 1f else 0.4f
        forwardButton.alpha = if (forwardButton.isEnabled) 1f else 0.4f
    }

    override fun onDestroy() {
        if (::webView.isInitialized) {
            webView.url?.let { browserPrefs.edit().putString("last_url", it).apply() }
        }
        activityScope.cancel()
        pageTranslationDialog?.dismiss()
        pageTranslator?.close()
        pageTranslator = null
        closeAuthPopup()
        if (::webView.isInitialized) webView.destroy()
        super.onDestroy()
    }

    override fun onSaveInstanceState(outState: Bundle) {
        super.onSaveInstanceState(outState)
        if (::webView.isInitialized) webView.saveState(outState)
    }

    @Deprecated("Deprecated in Android API")
    override fun onBackPressed() {
        if (::webView.isInitialized && webView.canGoBack()) {
            webView.goBack()
        } else {
            super.onBackPressed()
        }
    }

    private fun dp(value: Int): Int =
        (value * resources.displayMetrics.density).toInt()
}
 }{uris.size} lagu)")
            .setItems(names) { _, which ->
                sendAudioCommand(AudioPlaybackService.ACTION_PLAY_URI, uris, which)
                Toast.makeText(this, "Memutar: ${ '
        val permission = if (android.os.Build.VERSION.SDK_INT >= 33) {
            Manifest.permission.READ_MEDIA_AUDIO
        } else {
            Manifest.permission.READ_EXTERNAL_STORAGE
        }
        if (checkSelfPermission(permission) != PackageManager.PERMISSION_GRANTED) {
            requestPermissions(arrayOf(permission), audioPermissionRequest)
            return
        }
        showMp3Library()
    }

    override fun onRequestPermissionsResult(
        requestCode: Int, permissions: Array<out String>, grantResults: IntArray
    ) {
        super.onRequestPermissionsResult(requestCode, permissions, grantResults)
        if (requestCode == audioPermissionRequest) {
            if (grantResults.isNotEmpty() && grantResults[0] == PackageManager.PERMISSION_GRANTED) {
                showMp3Library()
            } else {
                Toast.makeText(this, "Izin akses audio diperlukan untuk menampilkan file MP3.", Toast.LENGTH_LONG).show()
            }
        }
    }

    private fun showMp3Library() {
        val songs = mutableListOf<Pair<Uri, String>>()
        val collection = android.provider.MediaStore.Audio.Media.EXTERNAL_CONTENT_URI
        val projection = arrayOf(
            android.provider.MediaStore.Audio.Media._ID,
            android.provider.MediaStore.Audio.Media.DISPLAY_NAME
        )
        val selection = "(${android.provider.MediaStore.Audio.Media.MIME_TYPE}=? OR ${android.provider.MediaStore.Audio.Media.DISPLAY_NAME} LIKE ?)"
        val selectionArgs = arrayOf("audio/mpeg", "%.mp3")
        val sortOrder = "${android.provider.MediaStore.Audio.Media.DISPLAY_NAME} COLLATE NOCASE ASC"
        try {
            contentResolver.query(collection, projection, selection, selectionArgs, sortOrder)?.use { cursor ->
                val idColumn = cursor.getColumnIndexOrThrow(android.provider.MediaStore.Audio.Media._ID)
                val nameColumn = cursor.getColumnIndexOrThrow(android.provider.MediaStore.Audio.Media.DISPLAY_NAME)
                while (cursor.moveToNext()) {
                    val id = cursor.getLong(idColumn)
                    val name = cursor.getString(nameColumn) ?: "Audio MP3"
                    songs.add(android.content.ContentUris.withAppendedId(collection, id) to name)
                }
            }
        } catch (error: Exception) {
            Toast.makeText(this, "Tidak dapat membaca daftar MP3: ${error.localizedMessage}", Toast.LENGTH_LONG).show()
            return
        }

        if (songs.isEmpty()) {
            AlertDialog.Builder(this)
                .setTitle("Musik")
                .setMessage("Tidak ditemukan file MP3 di penyimpanan HP.")
                .setPositiveButton("OK", null)
                .show()
            return
        }

        val names = songs.map { it.second }.toTypedArray()
        AlertDialog.Builder(this)
            .setTitle("Perpustakaan MP3 (${songs.size})")
            .setItems(names) { _, which ->
                val allUris = songs.map { it.first }
                sendAudioCommand(AudioPlaybackService.ACTION_PLAY_URI, allUris, which)
                Toast.makeText(this, "Memutar: ${songs[which].second}", Toast.LENGTH_SHORT).show()
            }
            .setPositiveButton("Mode putar") { _, _ ->
                showPlaybackModeDialog()
            }
            .setNeutralButton("Tambah ke playlist") { _, _ ->
                showAddMp3ToPlaylist(songs)
            }
            .setNegativeButton("Tutup", null)
            .show()
    }

    private fun showAddMp3ToPlaylist(songs: List<Pair<Uri, String>>) {
        val selected = BooleanArray(songs.size)
        val names = songs.map { it.second }.toTypedArray()
        AlertDialog.Builder(this)
            .setTitle("Pilih lagu untuk playlist")
            .setMultiChoiceItems(names, selected) { _, which, checked -> selected[which] = checked }
            .setPositiveButton("Tambahkan") { _, _ ->
                val chosen = songs.indices.filter { selected[it] }.map { songs[it].first }
                if (chosen.isNotEmpty()) {
                    sendAudioCommand(AudioPlaybackService.ACTION_ADD_QUEUE, chosen)
                    Toast.makeText(this, "${chosen.size} lagu ditambahkan ke playlist.", Toast.LENGTH_SHORT).show()
                }
            }
            .setNegativeButton("Batal", null)
            .show()
    }

    private fun sendAudioCommand(action: String, uris: List<Uri>, startIndex: Int = 0) {
        if (uris.isEmpty()) return
        val serviceIntent = Intent(this, AudioPlaybackService::class.java).apply {
            this.action = action
            putParcelableArrayListExtra(AudioPlaybackService.EXTRA_URIS, ArrayList(uris))
            if (action == AudioPlaybackService.ACTION_PLAY_URI) {
                putExtra(AudioPlaybackService.EXTRA_INDEX, startIndex)
            }
        }
        try {
            if (android.os.Build.VERSION.SDK_INT >= 26) startForegroundService(serviceIntent)
            else startService(serviceIntent)
        } catch (error: Exception) {
            Toast.makeText(this, "Pemutar musik gagal dijalankan: ${error.localizedMessage}", Toast.LENGTH_LONG).show()
        }
    }

    private fun showPlaybackModeDialog() {
        val prefs = getSharedPreferences("audio_playlist", Context.MODE_PRIVATE)
        val current = prefs.getInt("play_mode", 0).coerceIn(0, 2)
        val modes = arrayOf("Berurutan", "Ulangi satu lagu", "Ulangi semua")
        AlertDialog.Builder(this)
            .setTitle("Mode pemutaran")
            .setSingleChoiceItems(modes, current) { dialog, which ->
                prefs.edit().putInt("play_mode", which).apply()
                val message = when (which) {
                    1 -> "Mode ulangi satu lagu aktif."
                    2 -> "Mode ulangi semua aktif."
                    else -> "Mode berurutan aktif."
                }
                Toast.makeText(this, message, Toast.LENGTH_SHORT).show()
                dialog.dismiss()
            }
            .setNegativeButton("Tutup", null)
            .show()
    }

    private fun showBrowserMenu() {
        val action = when {
            translationInProgress -> arrayOf("Terjemahan sedang berlangsung…")
            pageTranslated -> arrayOf("Kembalikan ke bahasa asli")
            else -> arrayOf("Terjemahkan halaman (Inggris → Indonesia)")
        }
        AlertDialog.Builder(this)
            .setTitle("Menu")
            .setItems(action) { _, _ ->
                when {
                    translationInProgress -> Toast.makeText(
                        this,
                        "Terjemahan masih berjalan. Kamu bisa menunggu; tidak perlu memulai ulang aplikasi.",
                        Toast.LENGTH_LONG
                    ).show()
                    pageTranslated -> restorePageTranslation()
                    else -> translateCurrentPage()
                }
            }
            .show()
    }

    private fun translateCurrentPage() {
        if (translationInProgress) return
        translationInProgress = true
        val dialog = AlertDialog.Builder(this)
            .setTitle("Terjemahkan halaman")
            .setMessage(
                "Menyiapkan model Inggris–Indonesia. Jika baru pertama kali, model sekitar 30 MB akan diunduh melalui Wi-Fi."
            )
            .setNegativeButton("Tutup", null)
            .create()
        pageTranslationDialog = dialog
        dialog.show()

        val translator = pageTranslator ?: OfflinePageTranslator().also {
            pageTranslator = it
        }
        translator.translate(
            webView,
            onProgress = { completed, total ->
                if (dialog.isShowing) {
                    dialog.setMessage("Menerjemahkan bagian teks $completed dari $total…")
                }
            },
            onComplete = { result ->
                translationInProgress = false
                if (dialog.isShowing) dialog.dismiss()
                pageTranslationDialog = null
                result.onSuccess { count ->
                    pageTranslated = count > 0
                    val message = if (count > 0) {
                        "Halaman berhasil diterjemahkan ke bahasa Indonesia."
                    } else {
                        "Tidak ditemukan teks halaman yang dapat diterjemahkan."
                    }
                    Toast.makeText(this, message, Toast.LENGTH_LONG).show()
                }.onFailure { error ->
                    AlertDialog.Builder(this)
                        .setTitle("Terjemahan gagal")
                        .setMessage(
                            "LiteBrowser tidak dapat menerjemahkan halaman. Pastikan internet tersedia saat model pertama kali diunduh melalui Wi-Fi, lalu coba lagi.\\n\\n${error.localizedMessage ?: error.javaClass.simpleName}"
                        )
                        .setPositiveButton("OK", null)
                        .show()
                }
            }
        )
    }

    private fun restorePageTranslation() {
        val translator = pageTranslator
        if (translator == null || !pageTranslated) return
        translator.restore(webView) { restored ->
            pageTranslated = false
            Toast.makeText(
                this,
                if (restored) "Bahasa asli halaman dipulihkan." else "Tidak ada teks asli yang dapat dipulihkan.",
                Toast.LENGTH_LONG
            ).show()
        }
    }
    private fun showProfileDialog() {
        val email = profilePrefs.getString("email", null)
        val name = profilePrefs.getString("name", null)
        val message = if (email.isNullOrBlank()) {
            "Belum ada akun Google yang terhubung ke LiteBrowser."
        } else {
            "Akun terhubung:\n${name.orEmpty()}\n$email\n\n" +
                "Koneksi ini digunakan untuk menampilkan identitas profil di LiteBrowser. " +
                "Ini tidak otomatis membagikan sesi login ke situs web."
        }
        val builder = AlertDialog.Builder(this)
            .setTitle("Profil LiteBrowser")
            .setMessage(message)
            .setPositiveButton(if (email.isNullOrBlank()) "Hubungkan Google" else "Ganti akun") { _, _ ->
                connectGoogleAccount()
            }
            .setNegativeButton("Tutup", null)
        if (!email.isNullOrBlank()) {
            builder.setNeutralButton("Putuskan") { _, _ -> disconnectGoogleAccount() }
        }
        builder.show()
    }

    private fun connectGoogleAccount() {
        val googleIdOption = GetGoogleIdOption.Builder()
            .setFilterByAuthorizedAccounts(false)
            .setServerClientId(WEB_CLIENT_ID)
            .setAutoSelectEnabled(false)
            .build()
        val request = GetCredentialRequest.Builder()
            .addCredentialOption(googleIdOption)
            .build()

        activityScope.launch {
            try {
                val result = credentialManager.getCredential(
                    context = this@MainActivity,
                    request = request
                )
                val credential = result.credential
                if (credential is CustomCredential &&
                    credential.type == GoogleIdTokenCredential.TYPE_GOOGLE_ID_TOKEN_CREDENTIAL) {
                    val googleCredential = GoogleIdTokenCredential.createFrom(credential.data)
                    profilePrefs.edit()
                        .putString("email", googleCredential.id)
                        .putString("name", googleCredential.displayName.orEmpty())
                        .putString("photo", googleCredential.profilePictureUri?.toString().orEmpty())
                        .apply()
                    showConnectedProfile(googleCredential)
                } else {
                    showAccountError("Google tidak mengembalikan kredensial akun yang dikenali.")
                }
            } catch (e: Exception) {
                showAccountError(
                    when (e) {
                        is androidx.credentials.exceptions.GetCredentialCancellationException ->
                            "Pemilihan akun dibatalkan."
                        else -> "Tidak dapat menghubungkan akun Google. Periksa koneksi internet dan konfigurasi OAuth, lalu coba lagi.\n\nDetail: ${e.localizedMessage ?: e.javaClass.simpleName}"
                    }
                )
            }
        }
    }

    private fun showConnectedProfile(credential: GoogleIdTokenCredential) {
        AlertDialog.Builder(this)
            .setTitle("Akun Google terhubung")
            .setMessage(
                "${credential.displayName.orEmpty()}\n${credential.id}\n\n" +
                    "Profil berhasil disimpan di perangkat ini."
            )
            .setPositiveButton("Selesai", null)
            .show()
    }

    private fun disconnectGoogleAccount() {
        profilePrefs.edit().clear().apply()
        activityScope.launch {
            try {
                credentialManager.clearCredentialState(ClearCredentialStateRequest())
            } catch (_: Exception) {
                // Local profile is cleared even if provider state cleanup is unavailable.
            }
            AlertDialog.Builder(this@MainActivity)
                .setTitle("Akun diputuskan")
                .setMessage("Informasi profil lokal LiteBrowser telah dihapus.")
                .setPositiveButton("OK", null)
                .show()
        }
    }

    private fun showAccountError(message: String) {
        if (isFinishing || isDestroyed) return
        AlertDialog.Builder(this)
            .setTitle("Google Sign-In")
            .setMessage(message)
            .setPositiveButton("OK", null)
            .show()
    }

    private fun openGoogleAuth(uri: Uri) {
        try {
            CustomTabsIntent.Builder().build().launchUrl(this, uri)
        } catch (_: Exception) {
            startActivity(Intent(Intent.ACTION_VIEW, uri))
        }
    }

    private fun closeAuthPopup() {
        authPopup?.let { popup ->
            webContainer.removeView(popup)
            popup.stopLoading()
            popup.destroy()
        }
        authPopup = null
    }

    private fun navigateFromAddress() {
        val raw = addressBar.text.toString().trim()
        if (raw.isEmpty()) return
        val target = when {
            raw.contains(" ") ->
                "https://www.google.com/search?q=${Uri.encode(raw)}"
            raw.startsWith("https://", true) || raw.startsWith("http://", true) -> raw
            raw.contains(".") -> "https://$raw"
            else -> "https://www.google.com/search?q=${Uri.encode(raw)}"
        }
        (getSystemService(Context.INPUT_METHOD_SERVICE) as InputMethodManager)
            .hideSoftInputFromWindow(addressBar.windowToken, 0)
        webView.loadUrl(target)
        addressBar.clearFocus()
    }

    private fun makeButton(label: String, action: () -> Unit): Button =
        Button(this).apply {
            text = label
            textSize = 14f
            isAllCaps = false
            typeface = Typeface.DEFAULT_BOLD
            setOnClickListener { action() }
        }

    private fun updateNavigationButtons() {
        if (!::webView.isInitialized) return
        backButton.isEnabled = webView.canGoBack()
        forwardButton.isEnabled = webView.canGoForward()
        backButton.alpha = if (backButton.isEnabled) 1f else 0.4f
        forwardButton.alpha = if (forwardButton.isEnabled) 1f else 0.4f
    }

    override fun onDestroy() {
        if (::webView.isInitialized) {
            webView.url?.let { browserPrefs.edit().putString("last_url", it).apply() }
        }
        activityScope.cancel()
        pageTranslationDialog?.dismiss()
        pageTranslator?.close()
        pageTranslator = null
        closeAuthPopup()
        if (::webView.isInitialized) webView.destroy()
        super.onDestroy()
    }

    override fun onSaveInstanceState(outState: Bundle) {
        super.onSaveInstanceState(outState)
        if (::webView.isInitialized) webView.saveState(outState)
    }

    @Deprecated("Deprecated in Android API")
    override fun onBackPressed() {
        if (::webView.isInitialized && webView.canGoBack()) {
            webView.goBack()
        } else {
            super.onBackPressed()
        }
    }

    private fun dp(value: Int): Int =
        (value * resources.displayMetrics.density).toInt()
}
 }{names[which]}", Toast.LENGTH_SHORT).show()
            }
            .setPositiveButton("Tambah lagu") { _, _ -> openAudioPicker() }
            .setNegativeButton("Tutup", null).show()
    }
    private fun openAudioPicker() {
        val permission = if (android.os.Build.VERSION.SDK_INT >= 33) {
            Manifest.permission.READ_MEDIA_AUDIO
        } else {
            Manifest.permission.READ_EXTERNAL_STORAGE
        }
        if (checkSelfPermission(permission) != PackageManager.PERMISSION_GRANTED) {
            requestPermissions(arrayOf(permission), audioPermissionRequest)
            return
        }
        showMp3Library()
    }

    override fun onRequestPermissionsResult(
        requestCode: Int, permissions: Array<out String>, grantResults: IntArray
    ) {
        super.onRequestPermissionsResult(requestCode, permissions, grantResults)
        if (requestCode == audioPermissionRequest) {
            if (grantResults.isNotEmpty() && grantResults[0] == PackageManager.PERMISSION_GRANTED) {
                showMp3Library()
            } else {
                Toast.makeText(this, "Izin akses audio diperlukan untuk menampilkan file MP3.", Toast.LENGTH_LONG).show()
            }
        }
    }

    private fun showMp3Library() {
        val songs = mutableListOf<Pair<Uri, String>>()
        val collection = android.provider.MediaStore.Audio.Media.EXTERNAL_CONTENT_URI
        val projection = arrayOf(
            android.provider.MediaStore.Audio.Media._ID,
            android.provider.MediaStore.Audio.Media.DISPLAY_NAME
        )
        val selection = "(${android.provider.MediaStore.Audio.Media.MIME_TYPE}=? OR ${android.provider.MediaStore.Audio.Media.DISPLAY_NAME} LIKE ?)"
        val selectionArgs = arrayOf("audio/mpeg", "%.mp3")
        val sortOrder = "${android.provider.MediaStore.Audio.Media.DISPLAY_NAME} COLLATE NOCASE ASC"
        try {
            contentResolver.query(collection, projection, selection, selectionArgs, sortOrder)?.use { cursor ->
                val idColumn = cursor.getColumnIndexOrThrow(android.provider.MediaStore.Audio.Media._ID)
                val nameColumn = cursor.getColumnIndexOrThrow(android.provider.MediaStore.Audio.Media.DISPLAY_NAME)
                while (cursor.moveToNext()) {
                    val id = cursor.getLong(idColumn)
                    val name = cursor.getString(nameColumn) ?: "Audio MP3"
                    songs.add(android.content.ContentUris.withAppendedId(collection, id) to name)
                }
            }
        } catch (error: Exception) {
            Toast.makeText(this, "Tidak dapat membaca daftar MP3: ${error.localizedMessage}", Toast.LENGTH_LONG).show()
            return
        }

        if (songs.isEmpty()) {
            AlertDialog.Builder(this)
                .setTitle("Musik")
                .setMessage("Tidak ditemukan file MP3 di penyimpanan HP.")
                .setPositiveButton("OK", null)
                .show()
            return
        }

        val names = songs.map { it.second }.toTypedArray()
        AlertDialog.Builder(this)
            .setTitle("Perpustakaan MP3 (${songs.size})")
            .setItems(names) { _, which ->
                val allUris = songs.map { it.first }
                sendAudioCommand(AudioPlaybackService.ACTION_PLAY_URI, allUris, which)
                Toast.makeText(this, "Memutar: ${songs[which].second}", Toast.LENGTH_SHORT).show()
            }
            .setPositiveButton("Mode putar") { _, _ ->
                showPlaybackModeDialog()
            }
            .setNeutralButton("Tambah ke playlist") { _, _ ->
                showAddMp3ToPlaylist(songs)
            }
            .setNegativeButton("Tutup", null)
            .show()
    }

    private fun showAddMp3ToPlaylist(songs: List<Pair<Uri, String>>) {
        val selected = BooleanArray(songs.size)
        val names = songs.map { it.second }.toTypedArray()
        AlertDialog.Builder(this)
            .setTitle("Pilih lagu untuk playlist")
            .setMultiChoiceItems(names, selected) { _, which, checked -> selected[which] = checked }
            .setPositiveButton("Tambahkan") { _, _ ->
                val chosen = songs.indices.filter { selected[it] }.map { songs[it].first }
                if (chosen.isNotEmpty()) {
                    sendAudioCommand(AudioPlaybackService.ACTION_ADD_QUEUE, chosen)
                    Toast.makeText(this, "${chosen.size} lagu ditambahkan ke playlist.", Toast.LENGTH_SHORT).show()
                }
            }
            .setNegativeButton("Batal", null)
            .show()
    }

    private fun sendAudioCommand(action: String, uris: List<Uri>, startIndex: Int = 0) {
        if (uris.isEmpty()) return
        val serviceIntent = Intent(this, AudioPlaybackService::class.java).apply {
            this.action = action
            putParcelableArrayListExtra(AudioPlaybackService.EXTRA_URIS, ArrayList(uris))
            if (action == AudioPlaybackService.ACTION_PLAY_URI) {
                putExtra(AudioPlaybackService.EXTRA_INDEX, startIndex)
            }
        }
        try {
            if (android.os.Build.VERSION.SDK_INT >= 26) startForegroundService(serviceIntent)
            else startService(serviceIntent)
        } catch (error: Exception) {
            Toast.makeText(this, "Pemutar musik gagal dijalankan: ${error.localizedMessage}", Toast.LENGTH_LONG).show()
        }
    }

    private fun showPlaybackModeDialog() {
        val prefs = getSharedPreferences("audio_playlist", Context.MODE_PRIVATE)
        val current = prefs.getInt("play_mode", 0).coerceIn(0, 2)
        val modes = arrayOf("Berurutan", "Ulangi satu lagu", "Ulangi semua")
        AlertDialog.Builder(this)
            .setTitle("Mode pemutaran")
            .setSingleChoiceItems(modes, current) { dialog, which ->
                prefs.edit().putInt("play_mode", which).apply()
                val message = when (which) {
                    1 -> "Mode ulangi satu lagu aktif."
                    2 -> "Mode ulangi semua aktif."
                    else -> "Mode berurutan aktif."
                }
                Toast.makeText(this, message, Toast.LENGTH_SHORT).show()
                dialog.dismiss()
            }
            .setNegativeButton("Tutup", null)
            .show()
    }

    private fun showBrowserMenu() {
        val action = when {
            translationInProgress -> arrayOf("Terjemahan sedang berlangsung…")
            pageTranslated -> arrayOf("Kembalikan ke bahasa asli")
            else -> arrayOf("Terjemahkan halaman (Inggris → Indonesia)")
        }
        AlertDialog.Builder(this)
            .setTitle("Menu")
            .setItems(action) { _, _ ->
                when {
                    translationInProgress -> Toast.makeText(
                        this,
                        "Terjemahan masih berjalan. Kamu bisa menunggu; tidak perlu memulai ulang aplikasi.",
                        Toast.LENGTH_LONG
                    ).show()
                    pageTranslated -> restorePageTranslation()
                    else -> translateCurrentPage()
                }
            }
            .show()
    }

    private fun translateCurrentPage() {
        if (translationInProgress) return
        translationInProgress = true
        val dialog = AlertDialog.Builder(this)
            .setTitle("Terjemahkan halaman")
            .setMessage(
                "Menyiapkan model Inggris–Indonesia. Jika baru pertama kali, model sekitar 30 MB akan diunduh melalui Wi-Fi."
            )
            .setNegativeButton("Tutup", null)
            .create()
        pageTranslationDialog = dialog
        dialog.show()

        val translator = pageTranslator ?: OfflinePageTranslator().also {
            pageTranslator = it
        }
        translator.translate(
            webView,
            onProgress = { completed, total ->
                if (dialog.isShowing) {
                    dialog.setMessage("Menerjemahkan bagian teks $completed dari $total…")
                }
            },
            onComplete = { result ->
                translationInProgress = false
                if (dialog.isShowing) dialog.dismiss()
                pageTranslationDialog = null
                result.onSuccess { count ->
                    pageTranslated = count > 0
                    val message = if (count > 0) {
                        "Halaman berhasil diterjemahkan ke bahasa Indonesia."
                    } else {
                        "Tidak ditemukan teks halaman yang dapat diterjemahkan."
                    }
                    Toast.makeText(this, message, Toast.LENGTH_LONG).show()
                }.onFailure { error ->
                    AlertDialog.Builder(this)
                        .setTitle("Terjemahan gagal")
                        .setMessage(
                            "LiteBrowser tidak dapat menerjemahkan halaman. Pastikan internet tersedia saat model pertama kali diunduh melalui Wi-Fi, lalu coba lagi.\\n\\n${error.localizedMessage ?: error.javaClass.simpleName}"
                        )
                        .setPositiveButton("OK", null)
                        .show()
                }
            }
        )
    }

    private fun restorePageTranslation() {
        val translator = pageTranslator
        if (translator == null || !pageTranslated) return
        translator.restore(webView) { restored ->
            pageTranslated = false
            Toast.makeText(
                this,
                if (restored) "Bahasa asli halaman dipulihkan." else "Tidak ada teks asli yang dapat dipulihkan.",
                Toast.LENGTH_LONG
            ).show()
        }
    }
    private fun showProfileDialog() {
        val email = profilePrefs.getString("email", null)
        val name = profilePrefs.getString("name", null)
        val message = if (email.isNullOrBlank()) {
            "Belum ada akun Google yang terhubung ke LiteBrowser."
        } else {
            "Akun terhubung:\n${name.orEmpty()}\n$email\n\n" +
                "Koneksi ini digunakan untuk menampilkan identitas profil di LiteBrowser. " +
                "Ini tidak otomatis membagikan sesi login ke situs web."
        }
        val builder = AlertDialog.Builder(this)
            .setTitle("Profil LiteBrowser")
            .setMessage(message)
            .setPositiveButton(if (email.isNullOrBlank()) "Hubungkan Google" else "Ganti akun") { _, _ ->
                connectGoogleAccount()
            }
            .setNegativeButton("Tutup", null)
        if (!email.isNullOrBlank()) {
            builder.setNeutralButton("Putuskan") { _, _ -> disconnectGoogleAccount() }
        }
        builder.show()
    }

    private fun connectGoogleAccount() {
        val googleIdOption = GetGoogleIdOption.Builder()
            .setFilterByAuthorizedAccounts(false)
            .setServerClientId(WEB_CLIENT_ID)
            .setAutoSelectEnabled(false)
            .build()
        val request = GetCredentialRequest.Builder()
            .addCredentialOption(googleIdOption)
            .build()

        activityScope.launch {
            try {
                val result = credentialManager.getCredential(
                    context = this@MainActivity,
                    request = request
                )
                val credential = result.credential
                if (credential is CustomCredential &&
                    credential.type == GoogleIdTokenCredential.TYPE_GOOGLE_ID_TOKEN_CREDENTIAL) {
                    val googleCredential = GoogleIdTokenCredential.createFrom(credential.data)
                    profilePrefs.edit()
                        .putString("email", googleCredential.id)
                        .putString("name", googleCredential.displayName.orEmpty())
                        .putString("photo", googleCredential.profilePictureUri?.toString().orEmpty())
                        .apply()
                    showConnectedProfile(googleCredential)
                } else {
                    showAccountError("Google tidak mengembalikan kredensial akun yang dikenali.")
                }
            } catch (e: Exception) {
                showAccountError(
                    when (e) {
                        is androidx.credentials.exceptions.GetCredentialCancellationException ->
                            "Pemilihan akun dibatalkan."
                        else -> "Tidak dapat menghubungkan akun Google. Periksa koneksi internet dan konfigurasi OAuth, lalu coba lagi.\n\nDetail: ${e.localizedMessage ?: e.javaClass.simpleName}"
                    }
                )
            }
        }
    }

    private fun showConnectedProfile(credential: GoogleIdTokenCredential) {
        AlertDialog.Builder(this)
            .setTitle("Akun Google terhubung")
            .setMessage(
                "${credential.displayName.orEmpty()}\n${credential.id}\n\n" +
                    "Profil berhasil disimpan di perangkat ini."
            )
            .setPositiveButton("Selesai", null)
            .show()
    }

    private fun disconnectGoogleAccount() {
        profilePrefs.edit().clear().apply()
        activityScope.launch {
            try {
                credentialManager.clearCredentialState(ClearCredentialStateRequest())
            } catch (_: Exception) {
                // Local profile is cleared even if provider state cleanup is unavailable.
            }
            AlertDialog.Builder(this@MainActivity)
                .setTitle("Akun diputuskan")
                .setMessage("Informasi profil lokal LiteBrowser telah dihapus.")
                .setPositiveButton("OK", null)
                .show()
        }
    }

    private fun showAccountError(message: String) {
        if (isFinishing || isDestroyed) return
        AlertDialog.Builder(this)
            .setTitle("Google Sign-In")
            .setMessage(message)
            .setPositiveButton("OK", null)
            .show()
    }

    private fun openGoogleAuth(uri: Uri) {
        try {
            CustomTabsIntent.Builder().build().launchUrl(this, uri)
        } catch (_: Exception) {
            startActivity(Intent(Intent.ACTION_VIEW, uri))
        }
    }

    private fun closeAuthPopup() {
        authPopup?.let { popup ->
            webContainer.removeView(popup)
            popup.stopLoading()
            popup.destroy()
        }
        authPopup = null
    }

    private fun navigateFromAddress() {
        val raw = addressBar.text.toString().trim()
        if (raw.isEmpty()) return
        val target = when {
            raw.contains(" ") ->
                "https://www.google.com/search?q=${Uri.encode(raw)}"
            raw.startsWith("https://", true) || raw.startsWith("http://", true) -> raw
            raw.contains(".") -> "https://$raw"
            else -> "https://www.google.com/search?q=${Uri.encode(raw)}"
        }
        (getSystemService(Context.INPUT_METHOD_SERVICE) as InputMethodManager)
            .hideSoftInputFromWindow(addressBar.windowToken, 0)
        webView.loadUrl(target)
        addressBar.clearFocus()
    }

    private fun makeButton(label: String, action: () -> Unit): Button =
        Button(this).apply {
            text = label
            textSize = 14f
            isAllCaps = false
            typeface = Typeface.DEFAULT_BOLD
            setOnClickListener { action() }
        }

    private fun updateNavigationButtons() {
        if (!::webView.isInitialized) return
        backButton.isEnabled = webView.canGoBack()
        forwardButton.isEnabled = webView.canGoForward()
        backButton.alpha = if (backButton.isEnabled) 1f else 0.4f
        forwardButton.alpha = if (forwardButton.isEnabled) 1f else 0.4f
    }

    override fun onDestroy() {
        if (::webView.isInitialized) {
            webView.url?.let { browserPrefs.edit().putString("last_url", it).apply() }
        }
        activityScope.cancel()
        pageTranslationDialog?.dismiss()
        pageTranslator?.close()
        pageTranslator = null
        closeAuthPopup()
        if (::webView.isInitialized) webView.destroy()
        super.onDestroy()
    }

    override fun onSaveInstanceState(outState: Bundle) {
        super.onSaveInstanceState(outState)
        if (::webView.isInitialized) webView.saveState(outState)
    }

    @Deprecated("Deprecated in Android API")
    override fun onBackPressed() {
        if (::webView.isInitialized && webView.canGoBack()) {
            webView.goBack()
        } else {
            super.onBackPressed()
        }
    }

    private fun dp(value: Int): Int =
        (value * resources.displayMetrics.density).toInt()
}
