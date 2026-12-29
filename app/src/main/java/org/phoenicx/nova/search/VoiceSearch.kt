package org.phoenicx.nova.search

import org.phoenicx.nova.i18n.tr
import android.app.Activity
import android.app.SearchManager
import android.content.Context
import android.content.Intent
import android.os.Bundle
import android.speech.RecognizerIntent
import androidx.compose.runtime.mutableStateOf
import androidx.compose.material.icons.outlined.Mic
import androidx.compose.runtime.getValue
import androidx.compose.runtime.setValue
import org.phoenicx.nova.MainActivity

/**
 * Voice search inside PHOENIXA.
 *
 * - The remote's Search / mic key pressed anywhere in PHOENIXA (also while a video plays) opens
 *   PHOENIXA's own Search and starts listening.
 * - "Search for … in PHOENIXA" / "Play … on PHOENIXA" from the TV's assistant opens PHOENIXA's
 *   Search with those words already in it.
 */
object VoiceSearch {
    data class Ask(val query: String?, val listen: Boolean)

    /** A search waiting to be shown (picked up by the Search page) */
    val pending = mutableStateOf<Ask?>(null)

    /** The remote's search / voice keys */
    fun isSearchKey(code: Int) = code == android.view.KeyEvent.KEYCODE_SEARCH ||
        code == android.view.KeyEvent.KEYCODE_VOICE_ASSIST

    /** Can this device turn speech into text for apps? (Android TV / Google TV / phones: yes; Fire TV: usually no) */
    fun canListen(ctx: Context): Boolean = runCatching {
        ctx.packageManager.queryIntentActivities(listenIntent(), 0).isNotEmpty()
    }.getOrDefault(false)

    fun listenIntent(): Intent = Intent(RecognizerIntent.ACTION_RECOGNIZE_SPEECH)
        .putExtra(RecognizerIntent.EXTRA_LANGUAGE_MODEL, RecognizerIntent.LANGUAGE_MODEL_FREE_FORM)
        .putExtra(RecognizerIntent.EXTRA_PROMPT, tr("Say a movie, show or actor"))
        .putExtra(RecognizerIntent.EXTRA_MAX_RESULTS, 1)

    /** Opens PHOENIXA's Search (bringing the app to the front if needed) */
    fun open(from: Context, query: String? = null, listen: Boolean = query.isNullOrBlank()) {
        // Signed out: just open PHOENIXA (the search would otherwise pop up later, right after signing in)
        pending.value = if (org.phoenicx.nova.NovaApp.instance.api.isLoggedIn)
            Ask(query?.trim()?.takeIf { it.isNotEmpty() }, listen) else null
        if (from !is MainActivity) {
            from.startActivity(
                Intent(from, MainActivity::class.java)
                    // NO_USER_ACTION: leaving the player this way must not shrink it into a floating window
                    .addFlags(Intent.FLAG_ACTIVITY_REORDER_TO_FRONT or Intent.FLAG_ACTIVITY_NO_USER_ACTION or
                        (if (from is Activity) 0 else Intent.FLAG_ACTIVITY_NEW_TASK))
            )
        }
        // TV: what was playing is left, not kept waiting behind the search
        if (org.phoenicx.nova.NovaApp.instance.isTv) {
            org.phoenicx.nova.player.PlayerActivity.end()
            org.phoenicx.nova.live.LivePlayerActivity.end()
        }
    }
}

/** Receives searches from the TV's assistant / system search, then hands them to PHOENIXA's Search page */
class SearchEntryActivity : Activity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        val q = intent?.getStringExtra(SearchManager.QUERY)
            ?: intent?.getStringExtra("query")
            ?: intent?.getStringExtra(SearchManager.USER_QUERY)
        VoiceSearch.open(this, q?.take(120))
        finish()
    }
}

/**
 * A mic button for any search box: listens and gives back what was said.
 * Shown only where the device can turn speech into text (not on Fire TV, whose keyboard has its own mic).
 */
@androidx.compose.runtime.Composable
fun VoiceMicButton(label: String = "", onHeard: (String) -> Unit) {
    val ctx = androidx.compose.ui.platform.LocalContext.current
    val can = androidx.compose.runtime.remember { VoiceSearch.canListen(ctx) }
    if (!can) return
    var listening by androidx.compose.runtime.remember { androidx.compose.runtime.mutableStateOf(false) }
    val launcher = androidx.activity.compose.rememberLauncherForActivityResult(
        androidx.activity.result.contract.ActivityResultContracts.StartActivityForResult()
    ) { res ->
        listening = false
        res.data?.getStringArrayListExtra(RecognizerIntent.EXTRA_RESULTS)?.firstOrNull()
            ?.trim()?.takeIf { it.isNotEmpty() }?.let(onHeard)
    }
    org.phoenicx.nova.ui.components.NovaButton(
        label, androidx.compose.material.icons.Icons.Outlined.Mic, primary = listening,
    ) {
        if (listening) return@NovaButton
        listening = true
        runCatching { launcher.launch(VoiceSearch.listenIntent()) }.onFailure { listening = false }
    }
}
