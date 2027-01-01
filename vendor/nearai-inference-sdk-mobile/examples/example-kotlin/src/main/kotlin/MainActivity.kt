package ai.near.inference.examples

import android.content.Intent
import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.viewModels

class MainActivity : ComponentActivity() {
    private val viewModel: ExamplesViewModel by viewModels()

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContent { ExamplesScreen(viewModel) }
        if (savedInstanceState == null) runFromTerminal(intent)
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        runFromTerminal(intent)
    }

    /** `run.sh` names the program in an intent. The key never comes this way: the system can log and keep an intent's extras. */
    private fun runFromTerminal(intent: Intent) {
        if (BuildConfig.DEBUG) intent.getStringExtra("program")?.let(viewModel::runFromTerminal)
    }
}
