package dev.porthub.ui

import android.annotation.SuppressLint
import android.content.Context
import android.content.Intent
import android.graphics.Bitmap
import android.net.Uri
import android.net.http.SslError
import android.os.Build
import dev.porthub.diagnostics.Log
import android.webkit.CookieManager
import android.webkit.RenderProcessGoneDetail
import android.webkit.SslErrorHandler
import android.webkit.WebChromeClient
import android.webkit.WebResourceError
import android.webkit.WebResourceRequest
import android.webkit.WebResourceResponse
import android.webkit.WebStorage
import android.webkit.WebView
import android.webkit.WebViewClient
import android.widget.Toast
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material3.Button
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TopAppBar
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clipToBounds
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import androidx.compose.ui.viewinterop.AndroidView
import dev.porthub.BuildConfig
import dev.porthub.PortHubApp
import dev.porthub.epic.EpicClient
import dev.porthub.gog.GogClient
import dev.porthub.steam.rootMessage
import dev.porthub.store.LoginPages
import dev.porthub.store.Store
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch

private const val TAG = "StoreLogin"

/** How long a sign-in page may take to appear, and how long GOG's form may stay invisible once its page is there. */
private const val PAGE_TIMEOUT_MS = 30_000L
private const val BLANK_AFTER_MS = 8_000L

/** How long GOG's security check may take to load. Without it, GOG keeps the form hidden or its Log in button off. */
private const val CHECK_TIMEOUT_MS = 15_000L
private const val CHECK_BLOCKED = "GOG's security check didn't load, so its Log in button won't work. An ad blocker, private DNS or VPN " +
    "may be blocking challenges.cloudflare.com. Turn it off for now, or try another network."

/** The store's page in the WebView. */
private sealed interface LoginPage {
    data object Loading : LoginPage
    data object Shown : LoginPage
    data class Failed(val why: String) : LoginPage
}

/**
 * GOG / Epic sign-in on the store's own page. PortHub only reads the one-time code from the
 * final redirect; the password is typed into the store's page, never into PortHub.
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun StoreLoginScreen(store: Store, onDone: () -> Unit) {
    val s = PortHubApp.services
    val scope = rememberCoroutineScope()
    val webView = remember { runCatching { WebView.getCurrentWebViewPackage()?.versionName }.getOrNull() }
    val tooOld = LoginPages.tooOld(webView)
    var working by remember { mutableStateOf(false) }
    var error by remember { mutableStateOf<String?>(null) }
    var page by remember { mutableStateOf<LoginPage>(LoginPage.Loading) }
    var progress by remember { mutableFloatStateOf(0f) }
    // A new number makes a new WebView; a clean one also forgets the pages' cookies first.
    var attempt by remember { mutableIntStateOf(0) }
    var clean by remember { mutableStateOf(false) }
    var useBrowser by remember { mutableStateOf(tooOld || webView == null) }
    // A code works once, and one redirect can be reported twice.
    val usedCodes = remember { HashSet<String>() }

    fun finish(code: String, exchange: suspend () -> Unit) {
        if (working || !usedCodes.add(code)) return
        working = true
        error = null
        scope.launch {
            try {
                exchange()
                onDone()
            } catch (e: CancellationException) {
                throw e
            } catch (t: Throwable) {
                error = "Couldn't finish signing in: ${t.rootMessage()}. Try again to get a new code."
                page = LoginPage.Failed("Sign-in didn't finish.")
                working = false
            }
        }
    }
    fun gogRedirect(url: String) {
        val code = LoginPages.gogCode(url)
        if (code == null) page = LoginPage.Failed("GOG didn't return a sign-in code.")
        else finish(code) { s.gog.completeLogin(url) }
    }
    fun retry(fresh: Boolean) {
        error = null
        clean = fresh
        page = LoginPage.Loading
        progress = 0f
        attempt++
    }

    LaunchedEffect(Unit) { Log.i(TAG, "${store.name}: Android ${Build.VERSION.RELEASE}, WebView $webView, PortHub ${BuildConfig.VERSION_NAME}") }

    Scaffold(
        topBar = {
            TopAppBar(
                title = { Text("Sign in to ${store.label}") },
                navigationIcon = { IconButton(modifier = Modifier.buttonRing(), onClick = onDone) { Icon(Icons.AutoMirrored.Filled.ArrowBack, "Back") } },
                actions = {
                    if (store == Store.GOG && !working) TextButton(modifier = Modifier.buttonRing(), onClick = { useBrowser = !useBrowser }) {
                        Text(if (useBrowser) "Hide browser steps" else "Use a browser")
                    }
                },
            )
        },
    ) { pad ->
        Column(Modifier.padding(pad).fillMaxSize().imePadding()) {
            error?.let { Text(it, color = MaterialTheme.colorScheme.error, modifier = Modifier.padding(16.dp)) }
            if (working) {
                Row(Modifier.padding(16.dp), verticalAlignment = Alignment.CenterVertically) {
                    CircularProgressIndicator()
                    Text("Signing in…", Modifier.padding(start = 12.dp))
                }
            }
            if (tooOld) Text(
                "This device's Android System WebView (version ${LoginPages.majorVersion(webView)}) is too old for ${store.label}'s sign-in page. " +
                    "Update it, or sign in with your browser.",
                color = MaterialTheme.colorScheme.tertiary,
                modifier = Modifier.padding(horizontal = 16.dp, vertical = 8.dp),
            )
            if (store == Store.GOG && useBrowser) BrowserSteps(
                store, "Sign in to GOG in your browser. When it finishes, copy the whole address of the last page and paste it here. " +
                    "It starts with https://embed.gog.com/on_login_success.",
                "Address", GogClient.LOGIN_URL, enabled = !working, accepts = { LoginPages.gogCode(it) != null }, use = ::gogRedirect,
            )
            // Fallback for when Epic refuses the embedded browser.
            if (store == Store.EPIC) BrowserSteps(
                store, "Can't sign in here? Open it in your browser and paste the authorizationCode (or the whole JSON) here.",
                "Code", EpicClient.LOGIN_URL, enabled = !working, accepts = { s.epic.extractCode(it) != null },
                use = { text -> s.epic.extractCode(text)?.let { code -> finish(code) { s.epic.completeLogin(code) } } },
            )
            if (webView != null && !tooOld) Box(Modifier.fillMaxSize()) {
                key(attempt) {
                    StorePage(
                        store, clean,
                        onProgress = { progress = it },
                        onShown = { if (page == LoginPage.Loading) page = LoginPage.Shown },
                        onFailed = { why -> if (!working) page = LoginPage.Failed(why) },
                        onBlank = {
                            // An old sign-in session can leave GOG's page blank: start over without it once, then say so.
                            if (!clean) retry(fresh = true)
                            else page = LoginPage.Failed("GOG's sign-in page opened but stayed blank.")
                        },
                        onWarning = { error = it },
                        onGogRedirect = ::gogRedirect,
                        onEpicCode = { code ->
                            if (code == null) error = "Epic didn't return a login code. Try signing in again."
                            else finish(code) { s.epic.completeLogin(code) }
                        },
                    )
                    LaunchedEffect(Unit) {
                        delay(PAGE_TIMEOUT_MS)
                        if (page == LoginPage.Loading && !working) {
                            Log.w(TAG, "${store.name}: no page after ${PAGE_TIMEOUT_MS / 1000} s")
                            page = LoginPage.Failed("${store.label}'s sign-in page is taking too long.")
                        }
                    }
                }
                when (val p = page) {
                    LoginPage.Loading -> LinearProgressIndicator(progress = { progress }, modifier = Modifier.fillMaxWidth())
                    LoginPage.Shown -> Unit
                    is LoginPage.Failed -> if (!working) PageProblem(
                        p.why, onRetry = { retry(fresh = false) }, onFresh = { retry(fresh = true) },
                        onBrowser = if (store == Store.GOG && !useBrowser) ({ useBrowser = true }) else null,
                    )
                }
            }
        }
    }
}

/** Signing in with the player's own browser: open the page there, then paste what the store shows at the end. */
@Composable
private fun BrowserSteps(
    store: Store, text: String, label: String, loginUrl: String, enabled: Boolean, accepts: (String) -> Boolean, use: (String) -> Unit,
) {
    val ctx = LocalContext.current
    var pasted by remember { mutableStateOf("") }
    Column(Modifier.padding(horizontal = 16.dp, vertical = 8.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
        Text(text, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalAlignment = Alignment.CenterVertically) {
            OutlinedTextField(pasted, { pasted = it }, singleLine = true, label = { Text(label) }, modifier = Modifier.weight(1f))
            Button(modifier = Modifier.buttonRing(), enabled = enabled && accepts(pasted), onClick = { use(pasted) }) { Text("Use") }
        }
        OutlinedButton(modifier = Modifier.buttonRing(), onClick = {
            runCatching { ctx.startActivity(Intent(Intent.ACTION_VIEW, Uri.parse(loginUrl))) }.onFailure {
                Toast.makeText(ctx, "No browser found to open ${store.label}.", Toast.LENGTH_LONG).show()
            }
        }) { Text("Open in browser") }
    }
}

/** Covers the page when it couldn't be shown, with what to try next. */
@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun PageProblem(why: String, onRetry: () -> Unit, onFresh: () -> Unit, onBrowser: (() -> Unit)?) {
    Column(
        Modifier.fillMaxSize().background(MaterialTheme.colorScheme.background).verticalScroll(rememberScrollState()).padding(16.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        Text(why, style = MaterialTheme.typography.titleMedium)
        Text(
            "If trying again doesn't help, start fresh. That clears the cookies of PortHub's own sign-in pages. Stores you're already signed in to stay signed in.",
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
        FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            Button(modifier = Modifier.buttonRing(), onClick = onRetry) { Text("Try again") }
            OutlinedButton(modifier = Modifier.buttonRing(), onClick = onFresh) { Text("Start fresh") }
            if (onBrowser != null) OutlinedButton(modifier = Modifier.buttonRing(), onClick = onBrowser) { Text("Use a browser") }
        }
    }
}

/** The store's sign-in page. Reports each result through its callbacks, and nothing after it has left the screen. */
@SuppressLint("SetJavaScriptEnabled")
@Composable
private fun StorePage(
    store: Store, clean: Boolean, onProgress: (Float) -> Unit, onShown: () -> Unit, onFailed: (String) -> Unit,
    onBlank: () -> Unit, onWarning: (String?) -> Unit, onGogRedirect: (String) -> Unit, onEpicCode: (String?) -> Unit,
) {
    val s = PortHubApp.services
    AndroidView(
        // Android 10's WebView draws past its bounds without the clip, over the browser steps above it.
        modifier = Modifier.fillMaxSize().clipToBounds(),
        factory = { c -> LoginWebView(c, store, clean, onProgress, onShown, onFailed, onBlank, onWarning, onGogRedirect, onEpicCode, s.epic) },
        onRelease = { it.close() },
    )
}

@SuppressLint("SetJavaScriptEnabled", "ViewConstructor")
private class LoginWebView(
    context: Context, private val store: Store, clean: Boolean, private val onProgress: (Float) -> Unit,
    private val onShown: () -> Unit, private val onFailed: (String) -> Unit, private val onBlank: () -> Unit,
    private val onWarning: (String?) -> Unit, private val onGogRedirect: (String) -> Unit,
    private val onEpicCode: (String?) -> Unit, private val epic: EpicClient,
) : WebView(context) {
    private var closed = false
    private var crashed = false
    private var failed = false
    private var shown = false
    private var cookiesReady = !clean
    private var started = false
    /** When GOG's form page first appeared, for noticing one that stays blank. */
    private var formSince = 0L
    private var warned = false
    /** A request to GOG's security check failed on this page. */
    private var checkFailed = false

    init {
        if (BuildConfig.DEBUG) setWebContentsDebuggingEnabled(true)
        settings.javaScriptEnabled = true
        settings.domStorageEnabled = true
        // Present as regular Chrome: drop the WebView markers ("; wv", "Version/4.0").
        settings.userAgentString = settings.userAgentString
            .replace("; wv)", ")").replace(Regex(""" Version/\d+(\.\d+)*"""), "")
        CookieManager.getInstance().setAcceptCookie(true)
        webViewClient = Client()
        webChromeClient = object : WebChromeClient() {
            override fun onProgressChanged(view: WebView, newProgress: Int) { if (!closed) onProgress(newProgress / 100f) }
        }
        // Clearing cookies takes a moment: the page must not start with the old ones.
        if (clean) {
            clearCache(true)
            WebStorage.getInstance().deleteAllData()
            CookieManager.getInstance().removeAllCookies { cookiesReady = true; start() }
        }
    }

    override fun onSizeChanged(w: Int, h: Int, ow: Int, oh: Int) {
        super.onSizeChanged(w, h, ow, oh)
        post(::start)
    }

    /**
     * Loads the page once the cookies are ready and the view has a real size: GOG sizes its login form from the
     * window height at load time, and a 0-height WebView leaves the form 0 px tall (invisible).
     */
    private fun start() {
        if (closed || started || !cookiesReady || width == 0 || height == 0) return
        started = true
        Log.i(TAG, "${store.name}: loading at ${width}x$height")
        loadUrl(if (store == Store.GOG) GogClient.LOGIN_URL else EpicClient.LOGIN_URL)
    }

    fun close() {
        closed = true
        if (!crashed) stopLoading()
        destroy()
    }

    private fun fail(why: String, log: String) {
        if (closed || failed) return
        failed = true
        Log.w(TAG, "${store.name}: $log at ${LoginPages.forLog(url)}")
        onFailed(why)
    }

    private fun show() {
        if (closed || failed || shown) return
        shown = true
        Log.i(TAG, "${store.name}: page shown")
        onShown()
    }

    /** Fixes GOG's form while its page is still loading, and checks that the player can see it. */
    private val checkForm = object : Runnable {
        override fun run() {
            if (closed || failed || !LoginPages.isGogForm(url)) return
            evaluateJavascript(GOG_FORM_CHECK) { json ->
                if (closed || failed) return@evaluateJavascript
                val state = json?.trim('"').orEmpty()
                val waited = System.currentTimeMillis() - formSince
                val checked = "check" in state && !checkFailed
                if ("visible" in state) show()
                when {
                    checked && shown -> { if (warned) onWarning(null); return@evaluateJavascript }
                    checked && waited > BLANK_AFTER_MS -> {
                        Log.w(TAG, "GOG: the form stayed blank")
                        failed = true
                        onBlank()
                        return@evaluateJavascript
                    }
                    !checked && waited > CHECK_TIMEOUT_MS && !shown -> return@evaluateJavascript fail(CHECK_BLOCKED, "no security check")
                    // The form is there, so keep it, say why Log in is off, and take that back if the check still arrives.
                    !checked && (checkFailed || waited > CHECK_TIMEOUT_MS) && shown && !warned -> {
                        warned = true
                        Log.w(TAG, "GOG: form shown without its security check")
                        onWarning(CHECK_BLOCKED)
                    }
                }
                postDelayed(this, 400)
            }
        }
    }

    private fun pageVisible() {
        if (closed) return
        if (!LoginPages.isGogForm(url)) { if (url != "about:blank") show(); return }
        if (formSince == 0L) formSince = System.currentTimeMillis()
        removeCallbacks(checkForm)
        checkForm.run()
    }

    private inner class Client : WebViewClient() {
        override fun shouldOverrideUrlLoading(view: WebView, request: WebResourceRequest): Boolean {
            // Sign-in pages only ever go to HTTPS pages; never send the session over plain HTTP.
            if (request.url.scheme.equals("http", ignoreCase = true)) return true
            return request.isForMainFrame && redirected(request.url.toString())
        }

        override fun onPageStarted(view: WebView, url: String, favicon: Bitmap?) {
            Log.i(TAG, "${store.name}: opening ${LoginPages.forLog(url)}")
            formSince = 0L
            checkFailed = false
            warned = false
            if (redirected(url)) view.stopLoading()
        }

        private fun redirected(url: String): Boolean {
            if (store != Store.GOG || !LoginPages.isGogRedirect(url)) return false
            if (!closed) { failed = true; onGogRedirect(url) }
            return true
        }

        override fun onPageCommitVisible(view: WebView, url: String) = pageVisible()

        override fun onPageFinished(view: WebView, url: String) {
            if (closed || failed) return
            pageVisible()
            if (store == Store.EPIC && epic.isCodePage(url)) evaluateJavascript("document.body.innerText") { text ->
                val raw = text?.removeSurrounding("\"")?.replace("\\\"", "\"")?.replace("\\n", "")
                if (!closed) onEpicCode(raw?.let(epic::extractCode))
            }
        }

        override fun onReceivedError(view: WebView, request: WebResourceRequest, error: WebResourceError) {
            if (!request.isForMainFrame) {
                if (LoginPages.isGogCheck(request.url.toString())) {
                    if (!checkFailed) Log.w(TAG, "GOG: security check error ${error.errorCode} ${error.description}")
                    checkFailed = true
                }
                return
            }
            val why = when (error.errorCode) {
                ERROR_HOST_LOOKUP, ERROR_CONNECT -> "Couldn't reach ${store.label}. Check your internet connection."
                ERROR_TIMEOUT -> "${store.label} didn't answer in time."
                ERROR_FAILED_SSL_HANDSHAKE -> "Couldn't make a secure connection to ${store.label}. Check the date and time on this device."
                else -> "Couldn't open ${store.label}'s sign-in page (${error.description})."
            }
            fail(why, "error ${error.errorCode} ${error.description}")
        }

        override fun onReceivedHttpError(view: WebView, request: WebResourceRequest, response: WebResourceResponse) {
            if (!request.isForMainFrame) return
            Log.w(TAG, "${store.name}: HTTP ${response.statusCode} from ${LoginPages.forLog(request.url.toString())}")
            // A 4xx page can still be useful: stores' security checks answer 403 and then let the player through.
            if (response.statusCode >= 500) fail("${store.label} has a problem right now (HTTP ${response.statusCode}).", "server error")
        }

        @SuppressLint("WebViewClientOnReceivedSslError")
        override fun onReceivedSslError(view: WebView, handler: SslErrorHandler, error: SslError) {
            handler.cancel()
            Log.w(TAG, "${store.name}: certificate problem ${error.primaryError} from ${LoginPages.forLog(error.url)}")
            if (!shown) fail(
                "Couldn't make a secure connection to ${store.label}. Check the date and time on this device.", "certificate problem",
            )
        }

        override fun onRenderProcessGone(view: WebView, detail: RenderProcessGoneDetail): Boolean {
            crashed = true
            fail("The sign-in page stopped working.", "page process gone (crashed: ${detail.didCrash()})")
            return true
        }
    }
}

/**
 * GOG's login box sizes itself with newer CSS; some WebViews collapse it to 0 px with overflow hidden, so this
 * gives it its natural height. Returns "visible" when a field or button of the form can be seen, and "check" once
 * Cloudflare's security check is there: GOG's page waits for it. Runs on login.gog.com only.
 */
private const val GOG_FORM_CHECK = """
(function () {
  if (location.protocol !== 'https:' || location.hostname !== 'login.gog.com') return '';
  if (!document.getElementById('porthub-fix')) {
    var s = document.createElement('style');
    s.id = 'porthub-fix';
    s.textContent = '._modal__box.is-active{height:auto!important;min-height:100vh;overflow:visible!important;' +
      'opacity:1!important;visibility:visible!important}';
    (document.head || document.documentElement).appendChild(s);
  }
  var visible = Array.prototype.some.call(document.querySelectorAll('input,button'), function (e) {
    var r = e.getBoundingClientRect();
    if (r.width < 20 || r.height < 10 || getComputedStyle(e).visibility === 'hidden') return false;
    for (var p = e.parentElement; p; p = p.parentElement) {
      var b = p.getBoundingClientRect(), c = getComputedStyle(p);
      if (c.opacity === '0' || (c.overflowY === 'hidden' && b.height < 2)) return false;
    }
    return true;
  });
  // The page has an element named turnstile too, so look for the check's own function.
  // Its script can come from the cache while its server is blocked; then the page never finishes loading.
  var check = document.readyState === 'complete' && window.turnstile && typeof window.turnstile.render === 'function';
  return (visible ? 'visible ' : '') + (check ? 'check' : '');
})()
"""
