package ai.near.inference.examples

import ai.near.inference.examples.utils.parseEnvironment
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawingPadding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Button
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle

@Composable
fun ExamplesScreen(viewModel: ExamplesViewModel) {
    val state by viewModel.state.collectAsStateWithLifecycle()
    var variables by rememberSaveable { mutableStateOf("") }

    MaterialTheme {
        Surface(Modifier.fillMaxSize()) {
            Column(Modifier.safeDrawingPadding().verticalScroll(rememberScrollState()).padding(16.dp)) {
                OutlinedTextField(
                    value = viewModel.apiKey,
                    onValueChange = { viewModel.apiKey = it },
                    modifier = Modifier.fillMaxWidth(),
                    label = { Text("NEARAI_API_KEY") },
                    visualTransformation = PasswordVisualTransformation(),
                    keyboardOptions = KeyboardOptions(autoCorrectEnabled = false, keyboardType = KeyboardType.Password),
                    singleLine = true,
                )
                OutlinedTextField(
                    value = variables,
                    onValueChange = { variables = it },
                    modifier = Modifier.fillMaxWidth(),
                    label = { Text("Other variables, one NAME=value a line") },
                )
                for (name in programs.keys) {
                    TextButton(
                        onClick = { viewModel.run(name, parseEnvironment(variables) + ("NEARAI_API_KEY" to viewModel.apiKey.trim())) },
                        enabled = !state.isRunning,
                    ) { Text(name) }
                }
                if (state.isRunning) Button(onClick = viewModel::stop) { Text("Stop") }
                SelectionContainer { Text(state.output, fontFamily = FontFamily.Monospace) }
            }
        }
    }
}
