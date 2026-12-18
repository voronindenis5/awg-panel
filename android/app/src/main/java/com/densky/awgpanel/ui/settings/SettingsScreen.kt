package com.densky.awgpanel.ui.settings

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material3.Button
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TopAppBar
import androidx.compose.material3.TopAppBarDefaults
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.KeyboardCapitalization
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.text.input.VisualTransformation
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewmodel.compose.viewModel
import androidx.lifecycle.viewmodel.initializer
import androidx.lifecycle.viewmodel.viewModelFactory
import com.densky.awgpanel.BuildConfig
import com.densky.awgpanel.R
import com.densky.awgpanel.data.AppContainer
import com.densky.awgpanel.data.PanelApi
import com.densky.awgpanel.data.SettingsViewModel

/**
 * The panel's address and the credentials. On the first run it is also the screen that says
 * why the app needs a VPN and where the first config comes from.
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun SettingsScreen(container: AppContainer, firstRun: Boolean, onDone: () -> Unit, onOpenAbout: () -> Unit) {
    val factory = remember { viewModelFactory { initializer { SettingsViewModel(container) } } }
    val vm: SettingsViewModel = viewModel(factory = factory)
    val form by vm.form.collectAsStateWithLifecycle()
    val check by vm.check.collectAsStateWithLifecycle()
    LaunchedEffect(Unit) { vm.saved.collect { onDone() } }

    Scaffold(
        modifier = Modifier.fillMaxSize(),
        containerColor = Color.Transparent,
        topBar = {
            if (!firstRun) {
                TopAppBar(
                    colors = TopAppBarDefaults.topAppBarColors(containerColor = Color.Transparent),
                    title = { Text(stringResource(R.string.settings_title)) },
                    navigationIcon = {
                        IconButton(onClick = onDone) {
                            Icon(Icons.AutoMirrored.Filled.ArrowBack, contentDescription = stringResource(R.string.back))
                        }
                    },
                )
            }
        },
    ) { padding ->
        val running = check is SettingsViewModel.Check.Running
        Column(
            modifier = Modifier
                .fillMaxSize()
                .padding(padding)
                .imePadding()
                .verticalScroll(rememberScrollState())
                .padding(16.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            Intro(firstRun)
            ServerField(form.server) { vm.edit(form.copy(server = it)) }
            OutlinedTextField(
                value = form.login,
                onValueChange = { vm.edit(form.copy(login = it)) },
                modifier = Modifier.fillMaxWidth(),
                singleLine = true,
                label = { Text(stringResource(R.string.login_label)) },
                keyboardOptions = KeyboardOptions(
                    capitalization = KeyboardCapitalization.None,
                    autoCorrectEnabled = false,
                    imeAction = ImeAction.Next,
                ),
            )
            PasswordField(form.password) { vm.edit(form.copy(password = it)) }

            // "Проверить связь" talks to the panel before anything is saved and says why it failed if it did.
            OutlinedButton(onClick = vm::test, enabled = !running, modifier = Modifier.fillMaxWidth()) {
                Text(stringResource(R.string.check_button))
            }
            CheckResult(check)
            Button(onClick = vm::save, enabled = !running, modifier = Modifier.fillMaxWidth()) {
                Text(stringResource(R.string.save_button))
            }
            Text(
                stringResource(R.string.storage_note),
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
            // The notices the stores ask for, one step away; also the only place the version shows.
            TextButton(onClick = onOpenAbout, modifier = Modifier.align(Alignment.CenterHorizontally)) {
                Text(stringResource(R.string.about_entry))
            }
        }
    }
}

/** What the first launch has to explain (docs/android-client.md, section 1); later it is just a reminder. */
@Composable
private fun Intro(firstRun: Boolean) {
    Surface(
        shape = RoundedCornerShape(14.dp),
        color = MaterialTheme.colorScheme.surfaceContainer,
        modifier = Modifier.fillMaxWidth(),
    ) {
        Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
            Text(
                stringResource(if (firstRun) R.string.intro_title_first else R.string.intro_title),
                style = MaterialTheme.typography.titleMedium,
                fontWeight = FontWeight.SemiBold,
            )
            Bullet(stringResource(R.string.intro_vpn))
            Bullet(stringResource(R.string.intro_first_config))
            Bullet(stringResource(R.string.intro_one_vpn))
        }
    }
}

@Composable
private fun Bullet(text: String) {
    Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
        Text("•", color = MaterialTheme.colorScheme.secondary)
        Text(text, style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
    }
}

/** The address with a hint under it: when it cannot be parsed, or when plain HTTP is not allowed for its host. */
@Composable
private fun ServerField(value: String, onChange: (String) -> Unit) {
    val allowed = remember { BuildConfig.CLEARTEXT_HOSTS.split(',').map { it.trim() } }
    val address = PanelApi.parseAddress(value)
    val invalid = address == null && value.isNotBlank()
    // The list of hosts that may be talked to over plain HTTP is fixed at build time, and must
    // match res/xml/network_security_config.xml. Say so while the user is still typing.
    val unlisted = address?.takeIf { it.scheme == "http" && it.host !in allowed }
    val hint: (@Composable () -> Unit)? = when {
        invalid -> ({ Text(stringResource(R.string.server_invalid)) })
        unlisted != null -> ({ Text(stringResource(R.string.server_cleartext_warn_fmt, unlisted.host, allowed.joinToString(", "))) })
        else -> null
    }
    OutlinedTextField(
        value = value,
        onValueChange = onChange,
        modifier = Modifier.fillMaxWidth(),
        singleLine = true,
        label = { Text(stringResource(R.string.server_label)) },
        placeholder = { Text(stringResource(R.string.server_hint)) },
        supportingText = hint,
        isError = invalid,
        keyboardOptions = KeyboardOptions(
            keyboardType = KeyboardType.Uri,
            capitalization = KeyboardCapitalization.None,
            autoCorrectEnabled = false,
            imeAction = ImeAction.Next,
        ),
    )
}

@Composable
private fun PasswordField(value: String, onChange: (String) -> Unit) {
    var visible by rememberSaveable { mutableStateOf(false) }
    OutlinedTextField(
        value = value,
        onValueChange = onChange,
        modifier = Modifier.fillMaxWidth(),
        singleLine = true,
        label = { Text(stringResource(R.string.password_label)) },
        trailingIcon = {
            TextButton(onClick = { visible = !visible }) {
                Text(stringResource(if (visible) R.string.password_hide else R.string.password_show))
            }
        },
        visualTransformation = if (visible) VisualTransformation.None else PasswordVisualTransformation(),
        keyboardOptions = KeyboardOptions(
            keyboardType = KeyboardType.Password,
            capitalization = KeyboardCapitalization.None,
            autoCorrectEnabled = false,
            imeAction = ImeAction.Done,
        ),
    )
}

/** What "Проверить связь" came up with: a green line, a red one, or a spinner. */
@Composable
private fun CheckResult(check: SettingsViewModel.Check?) {
    when (check) {
        SettingsViewModel.Check.Running -> Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            CircularProgressIndicator(Modifier.size(18.dp), strokeWidth = 2.dp)
            Text(stringResource(R.string.check_running))
        }
        is SettingsViewModel.Check.Ok -> Text(stringResource(R.string.check_ok_fmt, check.month), color = MaterialTheme.colorScheme.secondary)
        is SettingsViewModel.Check.Failed -> Text(check.reason, color = MaterialTheme.colorScheme.error)
        null -> Unit
    }
}
