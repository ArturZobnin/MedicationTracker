package app.medicationtracker

import android.app.Activity
import android.content.Intent
import android.net.Uri
import android.os.Bundle
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue

internal object YandexLogin {
    data class Pending(val challenge: YandexChallenge, val redirect: Uri)
    data class Result(val challenge: YandexChallenge, val code: String?)

    var pending by mutableStateOf<Pending?>(null)
        private set
    val result = mutableStateOf<Result?>(null)

    fun begin(challenge: YandexChallenge): Intent? {
        val authorization = Uri.parse(challenge.authorizationUrl)
        if (authorization.scheme != "https" || authorization.encodedAuthority != "oauth.yandex.ru" ||
            authorization.path != "/authorize" || authorization.getQueryParameter("state") != challenge.state) return null
        val redirect = authorization.getQueryParameter("redirect_uri")?.let(Uri::parse) ?: return null
        if (redirect.scheme != "https" || redirect.host.isNullOrBlank() || redirect.userInfo != null ||
            redirect.port != -1 || redirect.path != "/oauth/yandex/callback" ||
            redirect.query != null || redirect.fragment != null) return null
        pending = Pending(challenge, redirect)
        result.value = null
        return Intent(Intent.ACTION_VIEW, authorization).addCategory(Intent.CATEGORY_BROWSABLE)
    }

    fun accept(uri: Uri?): Boolean {
        val active = pending ?: return false
        if (uri == null || !uri.isHierarchical || uri.scheme != active.redirect.scheme ||
            uri.encodedAuthority != active.redirect.encodedAuthority ||
            uri.encodedPath != active.redirect.encodedPath || uri.fragment != null ||
            uri.getQueryParameters("state").singleOrNull() != active.challenge.state) return false
        pending = null
        val code = uri.getQueryParameters("code").singleOrNull()
            ?.takeIf { it.isNotBlank() && it.length <= 8192 && uri.getQueryParameter("error") == null }
        result.value = Result(active.challenge, code)
        return true
    }

    fun cancel() {
        pending = null
        result.value = null
    }
}

class YandexCallbackActivity : Activity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        if (intent.action == Intent.ACTION_VIEW && YandexLogin.accept(intent.data)) {
            startActivity(Intent(this, MainActivity::class.java).addFlags(
                Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TOP or Intent.FLAG_ACTIVITY_SINGLE_TOP
            ))
        }
        finish()
    }
}
