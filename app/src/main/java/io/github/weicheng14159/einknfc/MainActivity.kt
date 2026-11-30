package io.github.weicheng14159.einknfc

import android.content.Intent
import android.net.Uri
import android.nfc.NfcAdapter
import android.os.Bundle
import android.provider.Settings as AndroidSettings
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.activity.viewModels
import androidx.compose.runtime.mutableStateOf
import androidx.core.content.IntentCompat
import io.github.weicheng14159.einknfc.epd.ReliableFlasher
import io.github.weicheng14159.einknfc.ui.AppTheme
import io.github.weicheng14159.einknfc.ui.MainScreen

class MainActivity : ComponentActivity() {
    private val viewModel: MainViewModel by viewModels()
    private var nfc: NfcAdapter? = null
    private val nfcEnabled = mutableStateOf(true)

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        enableEdgeToEdge()
        nfc = NfcAdapter.getDefaultAdapter(this)
        if (savedInstanceState == null) handleShare(intent)
        setContent {
            AppTheme {
                MainScreen(
                    viewModel = viewModel,
                    nfcAvailable = nfc != null,
                    nfcEnabled = nfcEnabled.value,
                    openNfcSettings = { startActivity(Intent(AndroidSettings.ACTION_NFC_SETTINGS)) },
                )
            }
        }
    }

    override fun onResume() {
        super.onResume()
        val adapter = nfc ?: return
        nfcEnabled.value = adapter.isEnabled
        // Reader mode keeps the tag's own NDEF record from launching other apps while we are open.
        adapter.enableReaderMode(
            this,
            viewModel::onTagDiscovered,
            NfcAdapter.FLAG_READER_NFC_A or NfcAdapter.FLAG_READER_SKIP_NDEF_CHECK,
            Bundle().apply { putInt(NfcAdapter.EXTRA_READER_PRESENCE_CHECK_DELAY, ReliableFlasher.PRESENCE_CHECK_DELAY_MS) },
        )
    }

    override fun onPause() {
        super.onPause()
        nfc?.disableReaderMode(this)
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        handleShare(intent)
    }

    /** Text shared from Google Keep (or anywhere) becomes a note; a shared image becomes the photo. */
    private fun handleShare(intent: Intent?) {
        if (intent?.action != Intent.ACTION_SEND) return
        val type = intent.type.orEmpty()
        when {
            type.startsWith("image/") ->
                IntentCompat.getParcelableExtra(intent, Intent.EXTRA_STREAM, Uri::class.java)?.let(viewModel::pickPhoto)
            type == "text/plain" -> {
                val title = intent.getStringExtra(Intent.EXTRA_SUBJECT).orEmpty().trim()
                var body = intent.getStringExtra(Intent.EXTRA_TEXT).orEmpty().trim()
                // Keep repeats the title as the first line of the text.
                if (title.isNotEmpty() && body.startsWith(title)) body = body.removePrefix(title).trimStart()
                viewModel.setNote(title, body)
            }
        }
    }
}
