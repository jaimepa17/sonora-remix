package io.github.jaimepa17.sonoraremix.auth

import android.annotation.SuppressLint
import android.content.Context
import android.net.Uri
import android.os.Handler
import android.os.Looper
import android.webkit.CookieManager
import android.webkit.JavascriptInterface
import android.webkit.WebView
import android.webkit.WebViewClient
import org.json.JSONObject

/**
 * Offscreen Android `WebView` minting YouTube BotGuard proof-of-origin tokens on demand using
 * the embed player's attestation VM (`crates/state/src/potoken.js` adapted with a JS bridge).
 */
class PoTokenMinter(
    private val context: Context,
    private val onToken: (binding: String, token: String) -> Unit,
    private val onError: () -> Unit,
    private val onWarmChanged: (Boolean) -> Unit,
) {
    private val mainHandler = Handler(Looper.getMainLooper())
    private var webView: WebView? = null
    private var loaded = false
    private var activeBinding: String? = null
    private var timeoutRunnable: Runnable? = null
    private var idleReleaseRunnable: Runnable? = null

    fun mint(binding: String) {
        mainHandler.post {
            startMintOnMain(binding)
        }
    }

    fun release() {
        mainHandler.post {
            clearTimeout()
            clearIdleRelease()
            webView?.destroy()
            webView = null
            loaded = false
            activeBinding = null
            onWarmChanged(false)
        }
    }

    @SuppressLint("SetJavaScriptEnabled")
    private fun startMintOnMain(binding: String) {
        clearIdleRelease()
        activeBinding = binding
        scheduleTimeout(binding)

        val currentView = webView
        if (currentView != null && loaded) {
            val escaped = JSONObject.quote(binding)
            currentView.evaluateJavascript("window.sonoraPoToken && window.sonoraPoToken($escaped);", null)
            return
        }

        val view = currentView ?: WebView(context.applicationContext).also { created ->
            CookieManager.getInstance().setAcceptCookie(true)
            CookieManager.getInstance().setAcceptThirdPartyCookies(created, true)
            created.settings.javaScriptEnabled = true
            created.settings.domStorageEnabled = true
            created.settings.mediaPlaybackRequiresUserGesture = true
            created.addJavascriptInterface(Bridge(), "SonoraPotBridge")
            created.webViewClient = object : WebViewClient() {
                override fun onPageFinished(view: WebView?, url: String?) {
                    super.onPageFinished(view, url)
                    loaded = true
                    view?.evaluateJavascript(INJECTED_JS, null)
                }
            }
            webView = created
        }

        loaded = false
        val targetUrl = "$EMBED_URL?binding=${Uri.encode(binding)}"
        view.loadUrl(targetUrl)
    }

    private fun scheduleTimeout(binding: String) {
        clearTimeout()
        val task = Runnable {
            if (activeBinding == binding) {
                activeBinding = null
                onWarmChanged(false)
                onError()
            }
        }
        timeoutRunnable = task
        mainHandler.postDelayed(task, TIMEOUT_MS)
    }

    private fun clearTimeout() {
        timeoutRunnable?.let { mainHandler.removeCallbacks(it) }
        timeoutRunnable = null
    }

    private fun scheduleIdleRelease() {
        clearIdleRelease()
        val task = Runnable { release() }
        idleReleaseRunnable = task
        mainHandler.postDelayed(task, IDLE_RELEASE_MS)
    }

    private fun clearIdleRelease() {
        idleReleaseRunnable?.let { mainHandler.removeCallbacks(it) }
        idleReleaseRunnable = null
    }

    private inner class Bridge {
        @JavascriptInterface
        fun onMinted(binding: String, token: String) {
            mainHandler.post {
                if (activeBinding == binding || activeBinding != null) {
                    val resolvedBinding = activeBinding ?: binding
                    clearTimeout()
                    activeBinding = null
                    scheduleIdleRelease()
                    onWarmChanged(true)
                    onToken(resolvedBinding, token)
                }
            }
        }

        @JavascriptInterface
        fun onFailed(binding: String, @Suppress("UNUSED_PARAMETER") reason: String) {
            mainHandler.post {
                if (activeBinding == binding || activeBinding != null) {
                    clearTimeout()
                    activeBinding = null
                    onWarmChanged(false)
                    onError()
                }
            }
        }
    }

    private companion object {
        const val EMBED_URL = "https://www.youtube.com/embed/jNQXAC9IVRw"
        const val TIMEOUT_MS = 45_000L
        const val IDLE_RELEASE_MS = 5 * 60 * 1000L

        val INJECTED_JS = """
            (function () {
              "use strict";
              if (window.__sonoraPotInstalled) return;
              window.__sonoraPotInstalled = true;

              var HOLDER = "havuokmhhs-0";
              var SLOT = "bevasrs";
              var PATIENCE = 30000;
              var STEP = 200;

              var initialBinding = (function () {
                var found = /[?&]binding=([^&]+)/.exec(location.search);
                var value = found ? decodeURIComponent(found[1]) : null;
                try {
                  if (value) sessionStorage.setItem("SONORA_POT_BINDING", value);
                  else value = sessionStorage.getItem("SONORA_POT_BINDING");
                } catch (e) {}
                return value;
              })();

              function holding(name) {
                try {
                  var value = window[name];
                  if (!value || typeof value !== "object" || value.window === value) return null;
                  for (var key in value) {
                    var inner = value[key];
                    if (inner && typeof inner.wpc === "function") return inner.wpc;
                  }
                } catch (e) {}
                return null;
              }

              function client() {
                var holder = window[HOLDER];
                if (holder && holder[SLOT] && typeof holder[SLOT].wpc === "function") {
                  return holder[SLOT].wpc;
                }
                var names = Object.getOwnPropertyNames(window);
                for (var i = 0; i < names.length; i++) {
                  var found = holding(names[i]);
                  if (found) return found;
                }
                return null;
              }

              function mint(binding) {
                if (!binding) {
                  window.SonoraPotBridge.onFailed("", "missing binding");
                  return;
                }
                var started = Date.now();
                (function attempt() {
                  var overdue = Date.now() - started > PATIENCE;
                  var made = client();
                  if (!made) {
                    if (overdue) {
                      window.SonoraPotBridge.onFailed(binding, "missing wpc client");
                      return;
                    }
                    return setTimeout(attempt, STEP);
                  }
                  made()
                    .then(function (minter) {
                      return minter.mws({ c: binding, mc: false, me: false });
                    })
                    .then(function (token) {
                      if (!token) throw new Error("empty token");
                      window.SonoraPotBridge.onMinted(binding, token);
                    })
                    .catch(function (err) {
                      if (String(err).indexOf("SDF:notready") >= 0 && !overdue) {
                        return setTimeout(attempt, STEP);
                      }
                      window.SonoraPotBridge.onFailed(binding, String(err && err.message ? err.message : err));
                    });
                })();
              }

              try {
                Object.defineProperty(window, "sonoraPoToken", { value: mint });
              } catch (e) {}

              if (initialBinding) {
                mint(initialBinding);
              }
            })();
        """.trimIndent()
    }
}
