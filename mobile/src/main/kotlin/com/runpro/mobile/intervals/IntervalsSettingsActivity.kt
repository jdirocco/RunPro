package com.runpro.mobile.intervals

import android.os.Bundle
import android.view.WindowManager
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Button
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.unit.dp
import com.runpro.core.model.DisplayTheme
import com.runpro.core.sync.intervals.IntervalsCredentials
import com.runpro.core.sync.intervals.IntervalsCredentialsStore
import com.runpro.mobile.R
import com.runpro.mobile.export.ExportRegistry
import com.runpro.mobile.theme.PhoneTheme
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.launch

/** Credentials never enter intents, saved instance state, logs or the backup/transfer domains. */
class IntervalsSettingsActivity : ComponentActivity() {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
    private var athlete by mutableStateOf("")
    private var key by mutableStateOf("")
    private var busy by mutableStateOf(true)
    private var failed by mutableStateOf(false)
    private var existing: IntervalsCredentials? = null
    private val registration get() = ExportRegistry.registrations.single {
        it.id == "intervals-icu"
    }
    private val store get() = IntervalsCredentialsStore(IntervalsExport.stateDir(this))

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        window.addFlags(WindowManager.LayoutParams.FLAG_SECURE)
        work({ existing = store.read() }) { athlete = existing?.athleteId.orEmpty() }
        setContent {
            PhoneTheme(DisplayTheme.DARK) {
                Surface(Modifier.fillMaxSize()) {
                    Column(
                        Modifier.verticalScroll(rememberScrollState()).padding(24.dp),
                        verticalArrangement = Arrangement.spacedBy(16.dp)
                    ) {
                        Text("Intervals.icu", style = MaterialTheme.typography.headlineMedium)
                        Text(stringResource(R.string.intervals_help))
                        OutlinedTextField(
                            value = athlete,
                            onValueChange = { athlete = it },
                            label = { Text(stringResource(R.string.intervals_athlete)) },
                            singleLine = true,
                            enabled = !busy,
                            keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number),
                            modifier = Modifier.testTag("intervals_athlete")
                        )
                        OutlinedTextField(
                            value = key,
                            onValueChange = { key = it },
                            label = { Text(stringResource(R.string.intervals_key)) },
                            singleLine = true,
                            enabled = !busy,
                            visualTransformation = PasswordVisualTransformation(),
                            keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Password),
                            modifier = Modifier.testTag("intervals_key")
                        )
                        if (failed) Text(stringResource(R.string.intervals_failed))
                        Button(
                            onClick = ::save,
                            enabled = !busy && athlete.matches(Regex("[0-9]+")) &&
                                (key.isNotBlank() || existing?.athleteId == athlete),
                            modifier = Modifier.testTag("intervals_save")
                        ) { Text(stringResource(R.string.intervals_save)) }
                        OutlinedButton(
                            onClick = {
                                work({
                                    store.clear()
                                    it.setAutoUpload(false)
                                }) { finish() }
                            },
                            enabled = !busy,
                            modifier = Modifier.testTag("intervals_disconnect")
                        ) { Text(stringResource(R.string.intervals_disconnect)) }
                        OutlinedButton(onClick = ::finish) {
                            Text(stringResource(android.R.string.cancel))
                        }
                    }
                }
            }
        }
    }

    private fun save() {
        val credentials = try {
            IntervalsCredentials(athlete, key.ifBlank { existing?.apiKey.orEmpty() })
        } catch (@Suppress("SwallowedException") error: IllegalArgumentException) {
            failed = true
            return
        }
        work({ store.save(credentials) }) {
            key = ""
            finish()
        }
    }

    private fun work(
        action: suspend (com.runpro.core.sync.export.ExportDestination) -> Unit,
        done: () -> Unit
    ) {
        busy = true
        failed = false
        scope.launch {
            try {
                registration.run(applicationContext, action)
                done()
            } catch (cancelled: kotlinx.coroutines.CancellationException) {
                throw cancelled
            } catch (
                @Suppress("TooGenericExceptionCaught", "SwallowedException") error: Exception
            ) {
                // Credential/storage exception messages may contain secrets; show only a fixed message.
                failed = true
            } finally {
                busy = false
            }
        }
    }

    override fun onDestroy() {
        scope.cancel()
        key = ""
        existing = null
        super.onDestroy()
    }
}
