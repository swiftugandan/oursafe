package com.example

import android.content.Intent
import android.os.Bundle
import android.view.WindowManager
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.activity.viewModels
import androidx.fragment.app.FragmentActivity
import com.example.ui.IncomingSecretIntentParser
import com.example.ui.OurSafeApp
import com.example.ui.OurSafeViewModel
import com.example.ui.theme.OurSafeTheme

class MainActivity : FragmentActivity() {

    private val viewModel: OurSafeViewModel by viewModels()

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        // Prevent decrypted secrets and PIN entry from appearing in screenshots or recents thumbnails
        window.setFlags(
            WindowManager.LayoutParams.FLAG_SECURE,
            WindowManager.LayoutParams.FLAG_SECURE
        )
        enableEdgeToEdge()
        handleIncomingIntent(intent)
        setContent {
            OurSafeTheme {
                OurSafeApp(viewModel = viewModel)
            }
        }
    }

    override fun onStop() {
        super.onStop()
        viewModel.onAppBackgrounded()
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        setIntent(intent)
        handleIncomingIntent(intent)
    }

    private fun handleIncomingIntent(incoming: Intent?) {
        val draft = IncomingSecretIntentParser.parse(incoming) ?: return
        viewModel.submitIncomingSecretDraft(draft)
        // Clear consumed action/data so configuration changes do not re-trigger stale drafts
        incoming?.action = Intent.ACTION_MAIN
        incoming?.data = null
        incoming?.replaceExtras(Bundle())
    }
}
