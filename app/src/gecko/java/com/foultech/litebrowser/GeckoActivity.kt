package com.foultech.litebrowser

import android.app.Activity
import android.app.AlertDialog
import android.content.Context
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
import android.widget.Button
import android.widget.EditText
import android.widget.FrameLayout
import android.widget.LinearLayout
import android.widget.ProgressBar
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
import org.mozilla.geckoview.GeckoRuntime
import org.mozilla.geckoview.GeckoSession
import org.mozilla.geckoview.GeckoView

class GeckoActivity : Activity() {
    private lateinit var geckoView: GeckoView
    private lateinit var geckoSession: GeckoSession
    private lateinit var addressBar: EditText
    private lateinit var progressBar: ProgressBar
    private lateinit var backButton: Button
    private lateinit var forwardButton: Button
    private var canGoBack = false
    private var canGoForward = false
    private val activityScope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
    private val pageBackground = Color.rgb(247, 248, 250)
    private val accent = Color.rgb(35, 91, 145)
    private val credentialManager by lazy { CredentialManager.create(this) }
    private val profilePrefs by lazy {
        getSharedPreferences("google_profile", Context.MODE_PRIVATE)
    }

    companion object {
        private const val WEB_CLIENT_ID =
            "239542938098-4cj1sbldr8k137g0hdi7kec813id0kuo.apps.googleusercontent.com"
        private var runtime: GeckoRuntime? = null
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

        val goButton = makeButton("Buka") { navigateFromAddress() }.apply {
            setTextColor(Color.WHITE)
            setBackgroundColor(accent)
        }
        addressRow.addView(goButton, LinearLayout.LayoutParams(dp(64), dp(46)).apply {
            marginStart = dp(8)
        })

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
        addressRow.addView(profileButton, LinearLayout.LayoutParams(dp(54), dp(46)).apply {
            marginStart = dp(6)
        })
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
        backButton = makeButton("‹") { if (canGoBack) geckoSession.goBack() }
        forwardButton = makeButton("›") { if (canGoForward) geckoSession.goForward() }
        val reloadButton = makeButton("↻") { geckoSession.reload() }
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

        geckoView = GeckoView(this)
        geckoView.setBackgroundColor(Color.WHITE)
        geckoSession = GeckoSession()
        geckoSession.setContentDelegate(object : GeckoSession.ContentDelegate {})
        if (runtime == null) runtime = GeckoRuntime.create(this)
        geckoSession.open(runtime!!)
        geckoView.setSession(geckoSession)

        geckoSession.setProgressDelegate(object : GeckoSession.ProgressDelegate {
            override fun onProgressChange(session: GeckoSession, progress: Int) {
                progressBar.progress = progress
                progressBar.visibility = if (progress in 1..99) View.VISIBLE else View.GONE
            }
        })
        geckoSession.setNavigationDelegate(object : GeckoSession.NavigationDelegate {
            override fun onLocationChange(
                session: GeckoSession,
                url: String?,
                perms: List<GeckoSession.PermissionDelegate.ContentPermission>,
                hasUserGesture: Boolean
            ) {
                addressBar.setText(url.orEmpty())
            }

            override fun onCanGoBack(session: GeckoSession, value: Boolean) {
                canGoBack = value
                updateNavigationButtons()
            }

            override fun onCanGoForward(session: GeckoSession, value: Boolean) {
                canGoForward = value
                updateNavigationButtons()
            }
        })

        val webContainer = FrameLayout(this)
        webContainer.addView(geckoView, FrameLayout.LayoutParams(
            FrameLayout.LayoutParams.MATCH_PARENT,
            FrameLayout.LayoutParams.MATCH_PARENT
        ))
        webContainer.addView(navRow, FrameLayout.LayoutParams(
            FrameLayout.LayoutParams.MATCH_PARENT,
            FrameLayout.LayoutParams.WRAP_CONTENT
        ).apply { gravity = Gravity.BOTTOM })
        webContainer.addView(showNavButton, FrameLayout.LayoutParams(dp(44), dp(44)).apply {
            gravity = Gravity.BOTTOM or Gravity.END
            setMargins(0, 0, dp(16), dp(16))
        })
        root.addView(webContainer, LinearLayout.LayoutParams(
            LinearLayout.LayoutParams.MATCH_PARENT, 0, 1f
        ))

        setContentView(root)
        root.requestApplyInsets()
        geckoSession.loadUri("https://www.google.com")
        updateNavigationButtons()
    }

    private fun showProfileDialog() {
        val email = profilePrefs.getString("email", null)
        val name = profilePrefs.getString("name", null)
        val message = if (email.isNullOrBlank()) {
            "Belum ada akun Google yang terhubung ke LiteBrowser."
        } else {
            "Akun terhubung:\n${name.orEmpty()}\n$email\n\n" +
                "Koneksi ini menampilkan identitas profil di LiteBrowser. " +
                "Ini tidak otomatis membagikan sesi login ke situs web."
        }
        val builder = AlertDialog.Builder(this)
            .setTitle("Profil LiteBrowser Gecko")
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
        val option = GetGoogleIdOption.Builder()
            .setFilterByAuthorizedAccounts(false)
            .setServerClientId(WEB_CLIENT_ID)
            .setAutoSelectEnabled(false)
            .build()
        val request = GetCredentialRequest.Builder().addCredentialOption(option).build()
        activityScope.launch {
            try {
                val result = credentialManager.getCredential(this@GeckoActivity, request)
                val credential = result.credential
                if (credential is CustomCredential &&
                    credential.type == GoogleIdTokenCredential.TYPE_GOOGLE_ID_TOKEN_CREDENTIAL) {
                    val google = GoogleIdTokenCredential.createFrom(credential.data)
                    profilePrefs.edit()
                        .putString("email", google.id)
                        .putString("name", google.displayName.orEmpty())
                        .putString("photo", google.profilePictureUri?.toString().orEmpty())
                        .apply()
                    AlertDialog.Builder(this@GeckoActivity)
                        .setTitle("Akun Google terhubung")
                        .setMessage("${google.displayName.orEmpty()}\n${google.id}\n\nProfil tersimpan di perangkat.")
                        .setPositiveButton("Selesai", null)
                        .show()
                } else {
                    showAccountError("Google tidak mengembalikan kredensial akun yang dikenali.")
                }
            } catch (e: Exception) {
                showAccountError("Tidak dapat menghubungkan akun Google. Periksa konfigurasi OAuth untuk ID aplikasi Gecko.\n\n${e.localizedMessage ?: e.javaClass.simpleName}")
            }
        }
    }

    private fun disconnectGoogleAccount() {
        profilePrefs.edit().clear().apply()
        activityScope.launch {
            try {
                credentialManager.clearCredentialState(ClearCredentialStateRequest())
            } catch (_: Exception) {
            }
            AlertDialog.Builder(this@GeckoActivity)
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

    private fun navigateFromAddress() {
        val raw = addressBar.text.toString().trim()
        if (raw.isEmpty()) return
        val target = when {
            raw.contains(" ") -> "https://www.google.com/search?q=${Uri.encode(raw)}"
            raw.startsWith("https://", true) || raw.startsWith("http://", true) -> raw
            raw.contains(".") -> "https://$raw"
            else -> "https://www.google.com/search?q=${Uri.encode(raw)}"
        }
        (getSystemService(Context.INPUT_METHOD_SERVICE) as InputMethodManager)
            .hideSoftInputFromWindow(addressBar.windowToken, 0)
        geckoSession.loadUri(target)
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
        if (!::backButton.isInitialized) return
        backButton.isEnabled = canGoBack
        forwardButton.isEnabled = canGoForward
        backButton.alpha = if (canGoBack) 1f else 0.4f
        forwardButton.alpha = if (canGoForward) 1f else 0.4f
    }

    override fun onBackPressed() {
        if (::geckoSession.isInitialized && canGoBack) geckoSession.goBack()
        else super.onBackPressed()
    }

    override fun onDestroy() {
        activityScope.cancel()
        if (::geckoSession.isInitialized) {
            geckoView.releaseSession()
            geckoSession.close()
        }
        super.onDestroy()
    }

    private fun dp(value: Int): Int =
        (value * resources.displayMetrics.density).toInt()
}
