package com.densky.awgpanel.ui.config

import android.content.ClipData
import android.content.ClipDescription
import android.content.ClipboardManager
import android.content.Context
import android.os.Build
import android.os.PersistableBundle
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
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
import androidx.compose.material3.Scaffold
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TopAppBar
import androidx.compose.material3.TopAppBarDefaults
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewmodel.compose.viewModel
import androidx.lifecycle.viewmodel.initializer
import androidx.lifecycle.viewmodel.viewModelFactory
import com.densky.awgpanel.R
import com.densky.awgpanel.data.AppContainer
import com.densky.awgpanel.data.ConfigViewModel
import com.densky.awgpanel.data.PanelException
import com.densky.awgpanel.ui.common.FailurePane
import com.densky.awgpanel.util.AmneziaImport
import com.densky.awgpanel.util.QrCode
import kotlinx.coroutines.launch

/** One client's config: the QR code drawn from it, the ways to hand it to AmneziaVPN, and the text itself. */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun ConfigScreen(container: AppContainer, name: String, onBack: () -> Unit) {
    val factory = remember { viewModelFactory { initializer { ConfigViewModel(name, container) } } }
    val vm: ConfigViewModel = viewModel(key = "config/$name", factory = factory)
    val config by vm.config.collectAsStateWithLifecycle()
    val error by vm.error.collectAsStateWithLifecycle()
    // The ViewModel outlives the screen (it belongs to the activity) and the screen empties it on
    // the way out, so every entry fetches the config afresh.
    LaunchedEffect(Unit) { vm.load() }
    // The text holds a private key: it must not outlive the screen that shows it.
    DisposableEffect(Unit) { onDispose { vm.forget() } }

    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val snackbar = remember { SnackbarHostState() }
    val missing = stringResource(R.string.amnezia_missing)
    val failed = stringResource(R.string.config_failed)
    val copied = stringResource(R.string.config_copied)
    val shareTitle = stringResource(R.string.share_title)
    val fileTitle = stringResource(R.string.file_title)
    fun snack(text: String) {
        scope.launch { snackbar.showSnackbar(text) }
    }

    Scaffold(
        modifier = Modifier.fillMaxSize(),
        containerColor = Color.Transparent,
        topBar = {
            TopAppBar(
                colors = TopAppBarDefaults.topAppBarColors(containerColor = Color.Transparent),
                title = { Text(stringResource(R.string.config_title_fmt, name)) },
                navigationIcon = {
                    IconButton(onClick = onBack) {
                        Icon(Icons.AutoMirrored.Filled.ArrowBack, contentDescription = stringResource(R.string.back))
                    }
                },
            )
        },
        snackbarHost = { SnackbarHost(snackbar) },
    ) { padding ->
        val text = config
        val failure = error
        when {
            text == null && failure != null -> FailurePane(
                message = failureText(failure),
                modifier = Modifier.fillMaxSize().padding(padding),
                onRetry = vm::load,
            )
            text == null -> Box(Modifier.fillMaxSize().padding(padding), contentAlignment = Alignment.Center) {
                CircularProgressIndicator()
            }
            else -> Column(
                modifier = Modifier
                    .fillMaxSize()
                    .padding(padding)
                    .verticalScroll(rememberScrollState())
                    .padding(start = 16.dp, end = 16.dp, top = 4.dp, bottom = 24.dp),
                verticalArrangement = Arrangement.spacedBy(12.dp),
                horizontalAlignment = Alignment.CenterHorizontally,
            ) {
                Text(
                    stringResource(R.string.config_intro),
                    style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
                QrCode(text, Modifier.width(280.dp).aspectRatio(1f))
                Text(
                    stringResource(R.string.config_qr_hint),
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    textAlign = TextAlign.Center,
                )
                // Way 1: straight into AmneziaVPN. It refuses nothing it can read, but needs the app.
                Button(
                    onClick = { if (!AmneziaImport.importDirect(context, text)) snack(missing) },
                    modifier = Modifier.fillMaxWidth(),
                ) { Text(stringResource(R.string.config_open_amnezia)) }
                // Way 2: the config as text, through the system's share sheet.
                OutlinedButton(
                    onClick = { if (!AmneziaImport.share(context, text, shareTitle)) snack(failed) },
                    modifier = Modifier.fillMaxWidth(),
                ) { Text(stringResource(R.string.config_share)) }
                // Way 3: a .conf file, for when the first two did not work out.
                OutlinedButton(
                    onClick = { if (!AmneziaImport.openFile(context, name, text, fileTitle)) snack(failed) },
                    modifier = Modifier.fillMaxWidth(),
                ) { Text(stringResource(R.string.config_file)) }
                TextButton(
                    onClick = {
                        copyConfig(context, text)
                        // Android 13 and newer already say so itself, without quoting what was copied.
                        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.TIRAMISU) snack(copied)
                    },
                    modifier = Modifier.fillMaxWidth(),
                ) { Text(stringResource(R.string.config_copy)) }

                var shown by rememberSaveable { mutableStateOf(false) }
                TextButton(onClick = { shown = !shown }, modifier = Modifier.fillMaxWidth()) {
                    Text(stringResource(if (shown) R.string.config_hide else R.string.config_show))
                }
                if (shown) {
                    Surface(
                        shape = MaterialTheme.shapes.medium,
                        color = MaterialTheme.colorScheme.surfaceContainer,
                        modifier = Modifier.fillMaxWidth(),
                    ) {
                        Text(
                            text,
                            fontFamily = FontFamily.Monospace,
                            style = MaterialTheme.typography.bodySmall,
                            modifier = Modifier
                                .padding(12.dp)
                                .horizontalScroll(rememberScrollState()),
                        )
                    }
                }
            }
        }
    }
}

/** The panel's own words for its failures; a 404 needs a sentence, "Ошибка сервера: 404" would not. */
@Composable
private fun failureText(error: Throwable): String = when {
    error is PanelException.Http && error.code == 404 -> stringResource(R.string.config_not_found)
    else -> error.message ?: stringResource(R.string.clients_error_default)
}

/** Copies the config and marks the clip as sensitive, so that it is not shown in the clipboard history. */
private fun copyConfig(context: Context, config: String) {
    val clip = ClipData.newPlainText("awg-panel", config)
    if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
        clip.description.extras = PersistableBundle().apply {
            putBoolean(ClipDescription.EXTRA_IS_SENSITIVE, true)
        }
    }
    context.getSystemService(ClipboardManager::class.java).setPrimaryClip(clip)
}
