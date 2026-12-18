package com.densky.awgpanel.ui.clients

import androidx.compose.animation.core.FastOutSlowInEasing
import androidx.compose.animation.core.RepeatMode
import androidx.compose.animation.core.StartOffset
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.rememberInfiniteTransition
import androidx.compose.animation.core.tween
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Add
import androidx.compose.material.icons.filled.KeyboardArrowDown
import androidx.compose.material.icons.filled.KeyboardArrowUp
import androidx.compose.material.icons.filled.MoreVert
import androidx.compose.material.icons.filled.Refresh
import androidx.compose.material.icons.filled.Settings
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FloatingActionButton
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Scaffold
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TopAppBar
import androidx.compose.material3.TopAppBarDefaults
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawWithContent
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewmodel.compose.viewModel
import androidx.lifecycle.viewmodel.initializer
import androidx.lifecycle.viewmodel.viewModelFactory
import com.densky.awgpanel.R
import com.densky.awgpanel.data.AppContainer
import com.densky.awgpanel.data.Client
import com.densky.awgpanel.data.ClientsState
import com.densky.awgpanel.data.ClientsViewModel
import com.densky.awgpanel.data.PanelException
import com.densky.awgpanel.data.Traffic
import com.densky.awgpanel.ui.common.FailurePane
import com.densky.awgpanel.ui.common.failureText
import com.densky.awgpanel.util.Accent
import com.densky.awgpanel.util.RATE_FLOOR
import com.densky.awgpanel.util.formatBytes
import com.densky.awgpanel.util.formatRate
import com.densky.awgpanel.util.rememberBehindVpn
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

/** Home screen: the traffic of the month, the list of clients, and everything one can do to them. */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun ClientsScreen(container: AppContainer, onOpenSettings: () -> Unit, onOpenConfig: (String) -> Unit) {
    val factory = remember { viewModelFactory { initializer { ClientsViewModel(container) } } }
    val vm: ClientsViewModel = viewModel(factory = factory)
    val state by vm.state.collectAsStateWithLifecycle()
    val busy by vm.isBusy.collectAsStateWithLifecycle()
    val statsCollapsed by vm.statsCollapsed.collectAsStateWithLifecycle()
    val behindVpn = rememberBehindVpn()
    val snackbar = remember { SnackbarHostState() }
    LaunchedEffect(Unit) { vm.events.collect { snackbar.showSnackbar(it) } }

    var menuFor by remember { mutableStateOf<String?>(null) }
    var adding by remember { mutableStateOf(false) }
    var renaming by remember { mutableStateOf<String?>(null) }
    var deleting by remember { mutableStateOf<String?>(null) }
    // Derived so an identical list from the next poll does not wake the dialogs up for nothing.
    val names by remember { derivedStateOf { state.clients.map { it.name } } }

    Scaffold(
        modifier = Modifier.fillMaxSize(),
        containerColor = Color.Transparent,
        topBar = {
            val online = state.clients.count { it.online }
            val active = state.clients.count { it.active }
            TopAppBar(
                colors = TopAppBarDefaults.topAppBarColors(containerColor = Color.Transparent),
                title = {
                    Column {
                        Text(stringResource(R.string.app_name))
                        if (state.clients.isNotEmpty()) {
                            Text(
                                stringResource(R.string.clients_summary_fmt, online, active),
                                style = MaterialTheme.typography.labelMedium,
                                color = MaterialTheme.colorScheme.secondary,
                            )
                        }
                    }
                },
                actions = {
                    IconButton(onClick = vm::refresh) {
                        Icon(Icons.Default.Refresh, contentDescription = stringResource(R.string.clients_refresh))
                    }
                    IconButton(onClick = onOpenSettings) {
                        Icon(Icons.Default.Settings, contentDescription = stringResource(R.string.settings))
                    }
                },
            )
        },
        floatingActionButton = {
            // Adding a client onto a screen that never reached the panel is a dead end, not an action.
            if (state.error == null || state.clients.isNotEmpty()) {
                FloatingActionButton(
                    onClick = { if (!busy) adding = true },
                    modifier = Modifier.alpha(if (busy) 0.5f else 1f),
                ) {
                    Icon(Icons.Default.Add, contentDescription = stringResource(R.string.add_client))
                }
            }
        },
        snackbarHost = { SnackbarHost(snackbar) },
    ) { padding ->
        val error = state.error
        // The panel did not answer and there is nothing to show: this is a dead end, not the
        // home screen — no adding button, only what can be done about the failure.
        val deadEnd = error != null && state.clients.isEmpty()
        Box(Modifier.fillMaxSize().padding(padding)) {
            when {
                state.loading -> CircularProgressIndicator(Modifier.align(Alignment.Center))
                deadEnd -> FailurePane(
                    message = failureText(error!!, behindVpn, state.loopback),
                    modifier = Modifier.align(Alignment.Center),
                    onRetry = vm::refresh,
                    // Whatever the reason, the way out is the same: fix the address or the tunnel.
                    onSettings = onOpenSettings,
                )
                else -> ClientsList(
                    state = state,
                    busy = busy,
                    statsCollapsed = statsCollapsed,
                    behindVpn = behindVpn,
                    menuFor = menuFor,
                    onRefresh = vm::refresh,
                    onToggleStats = vm::toggleStats,
                    onOpenConfig = onOpenConfig,
                    onOpenSettings = onOpenSettings,
                    onMenuFor = { menuFor = it },
                    onRename = { renaming = it.name },
                    onToggle = { vm.setEnabled(it.name, !it.enabled) },
                    onDelete = { deleting = it.name },
                )
            }
        }
    }

    if (adding) {
        NameDialog(
            title = stringResource(R.string.add_title),
            initial = "",
            confirmLabel = stringResource(R.string.add_confirm),
            taken = names,
            busy = busy,
            onDismiss = { adding = false },
        ) { name ->
            adding = false
            vm.add(name)
        }
    }
    renaming?.let { old ->
        NameDialog(
            title = stringResource(R.string.rename_title_fmt, old),
            initial = old,
            confirmLabel = stringResource(R.string.rename_confirm),
            taken = names,
            busy = busy,
            onDismiss = { renaming = null },
        ) { name ->
            renaming = null
            vm.rename(old, name)
        }
    }
    deleting?.let { name ->
        ConfirmDeleteDialog(name = name, busy = busy, onDismiss = { deleting = null }) {
            deleting = null
            vm.delete(name)
        }
    }
}

/** The three tiles of the month's traffic, the error banner if any, then the clients. */
@Composable
private fun ClientsList(
    state: ClientsState,
    busy: Boolean,
    statsCollapsed: Boolean,
    behindVpn: Boolean,
    menuFor: String?,
    onRefresh: () -> Unit,
    onToggleStats: () -> Unit,
    onOpenConfig: (String) -> Unit,
    onOpenSettings: () -> Unit,
    onMenuFor: (String?) -> Unit,
    onRename: (Client) -> Unit,
    onToggle: (Client) -> Unit,
    onDelete: (Client) -> Unit,
) {
    val clock = remember { SimpleDateFormat("HH:mm:ss", Locale.getDefault()) }
    // The rows paint themselves edge to edge; the padding lives inside them.
    LazyColumn(Modifier.fillMaxSize(), contentPadding = PaddingValues(bottom = 96.dp)) {
        item(key = "traffic") { TrafficTiles(state.traffic, statsCollapsed, onToggleStats) }
        state.error?.let { error ->
            item(key = "error") {
                ErrorBanner(
                    message = failureText(error, behindVpn, state.loopback),
                    onRefresh = onRefresh,
                    onSettings = onOpenSettings.takeIf { error is PanelException.BadCredentials },
                )
            }
        }
        if (state.clients.isEmpty()) {
            item(key = "empty") {
                Text(
                    stringResource(R.string.clients_empty),
                    modifier = Modifier.padding(24.dp),
                    textAlign = TextAlign.Center,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
        } else {
            item(key = "updated") {
                val at = state.updated
                if (at != null) {
                    Text(
                        stringResource(R.string.clients_updated_fmt, clock.format(Date(at))),
                        style = MaterialTheme.typography.labelSmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        modifier = Modifier.padding(horizontal = 16.dp, vertical = 4.dp),
                    )
                }
            }
            itemsIndexed(state.clients, key = { _, client -> client.name }) { index, client ->
                ClientRow(
                    client = client,
                    accent = state.colours[client.name],
                    striped = index % 2 == 1,
                    menuOpen = menuFor == client.name,
                    busy = busy,
                    // A tap opens the config when there is one; otherwise the same menu a long press does.
                    onOpen = { if (client.cfg) onOpenConfig(client.name) else onMenuFor(client.name) },
                    onMenu = { onMenuFor(client.name) },
                    onDismissMenu = { onMenuFor(null) },
                    onConfig = { onOpenConfig(client.name) },
                    onRename = { onRename(client) },
                    onToggle = { onToggle(client) },
                    onDelete = { onDelete(client) },
                )
            }
        }
    }
}

/**
 * One client, on three lines as wide as the row: the name with its state, the address with the
 * handshake, the received and the sent with the speeds under them. A long name takes the first
 * line and nothing else, so it can neither squeeze the address nor shave the traffic.
 */
@OptIn(ExperimentalFoundationApi::class)
@Composable
private fun ClientRow(
    client: Client,
    accent: Accent?,
    striped: Boolean,
    menuOpen: Boolean,
    busy: Boolean,
    onOpen: () -> Unit,
    onMenu: () -> Unit,
    onDismissMenu: () -> Unit,
    onConfig: () -> Unit,
    onRename: () -> Unit,
    onToggle: () -> Unit,
    onDelete: () -> Unit,
) {
    val scheme = MaterialTheme.colorScheme
    val tint = accent?.let { Color(if (isSystemInDarkTheme()) it.dark else it.light) }
    // A client that transfers data right now is painted in its own colour, as on the panel's page.
    val highlight = tint.takeIf { client.active }
    val dim = scheme.onSurfaceVariant
    // Every other row is a shade off the background: just enough to tell the rows apart, no lines.
    val background = when {
        highlight != null -> highlight.copy(alpha = if (isSystemInDarkTheme()) 0.08f else 0.12f)
        striped -> scheme.onSurface.copy(alpha = if (isSystemInDarkTheme()) 0.05f else 0.035f)
        else -> Color.Transparent
    }

    Column(
        modifier = Modifier
            .fillMaxWidth()
            .background(background)
            .drawWithContent {
                drawContent()
                if (highlight != null) drawRect(highlight, size = Size(3.dp.toPx(), size.height))
            }
            .alpha(if (client.enabled) 1f else 0.5f)
            .combinedClickable(onClick = onOpen, onLongClick = onMenu)
            .padding(start = 19.dp, top = 10.dp, end = 4.dp, bottom = 10.dp),
    ) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Text(
                client.name,
                style = MaterialTheme.typography.titleMedium,
                fontWeight = FontWeight.SemiBold,
                color = highlight ?: scheme.onSurface,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
                modifier = Modifier.weight(1f),
            )
            if (highlight != null) {
                Spacer(Modifier.width(8.dp))
                Equalizer(highlight, client.level)
            }
            Spacer(Modifier.width(8.dp))
            StatusBadge(client)
        Box {
            IconButton(onClick = onMenu) {
                Icon(
                    Icons.Default.MoreVert,
                    contentDescription = stringResource(R.string.client_actions),
                    tint = dim,
                )
            }
            DropdownMenu(expanded = menuOpen, onDismissRequest = onDismissMenu) {
                if (client.cfg) {
                    DropdownMenuItem(
                        text = { Text(stringResource(R.string.action_config)) },
                        onClick = {
                            onDismissMenu()
                            onConfig()
                        },
                    )
                }
                DropdownMenuItem(
                    text = { Text(stringResource(R.string.action_rename)) },
                    onClick = {
                        onDismissMenu()
                        onRename()
                    },
                    enabled = !busy,
                )
                DropdownMenuItem(
                    text = { Text(stringResource(if (client.enabled) R.string.action_disable else R.string.action_enable)) },
                    onClick = {
                        onDismissMenu()
                        onToggle()
                    },
                    enabled = !busy,
                )
                DropdownMenuItem(
                    text = { Text(stringResource(R.string.action_delete), color = scheme.error) },
                    onClick = {
                        onDismissMenu()
                        onDelete()
                    },
                    enabled = !busy,
                )
            }
        }
        }

        // The address at the left, the handshake at the right: both are short, and neither ever
        // meets the name.
        Row(modifier = Modifier.fillMaxWidth().padding(end = 16.dp)) {
            Text(
                client.ip,
                style = MaterialTheme.typography.labelMedium,
                color = dim,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
            Spacer(Modifier.width(12.dp))
            Text(
                stringResource(R.string.handshake_fmt, client.hs),
                style = MaterialTheme.typography.labelMedium,
                color = highlight ?: dim,
                textAlign = TextAlign.End,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
                modifier = Modifier.weight(1f),
            )
        }
        Spacer(Modifier.height(6.dp))
        Row(horizontalArrangement = Arrangement.spacedBy(24.dp)) {
            Transfer(stringResource(R.string.received_fmt, formatBytes(client.rx)), client.rin, highlight)
            Transfer(stringResource(R.string.sent_fmt, formatBytes(client.tx)), client.rout, highlight)
        }
    }
}

/** A counter with the current speed under it; below [RATE_FLOOR] the speed is a dash. */
@Composable
private fun Transfer(label: String, rate: Long, highlight: Color?) {
    val scheme = MaterialTheme.colorScheme
    Column {
        // A value is never split in two: should it ever be too wide, it ends in an ellipsis.
        Text(
            label,
            style = MaterialTheme.typography.bodyMedium,
            color = scheme.onSurface,
            maxLines = 1,
            softWrap = false,
            overflow = TextOverflow.Ellipsis,
        )
        Text(
            formatRate(rate),
            style = MaterialTheme.typography.labelSmall,
            color = if (rate >= RATE_FLOOR) highlight ?: scheme.secondary else scheme.onSurfaceVariant,
            maxLines = 1,
            softWrap = false,
            overflow = TextOverflow.Ellipsis,
        )
    }
}

/** `выкл`, `онлайн` or `офлайн`; the one of a client that transfers data glows. */
@Composable
private fun StatusBadge(client: Client) {
    val scheme = MaterialTheme.colorScheme
    val label = stringResource(
        when {
            !client.enabled -> R.string.status_disabled
            client.online -> R.string.status_online
            else -> R.string.status_offline
        },
    )
    val foreground: Color
    val container: Color
    val border: Color
    when {
        !client.enabled -> {
            foreground = scheme.tertiary
            container = scheme.tertiaryContainer
            border = scheme.tertiary.copy(alpha = 0.6f)
        }
        client.online -> {
            foreground = scheme.secondary
            container = scheme.secondaryContainer
            border = scheme.secondary.copy(alpha = 0.5f)
        }
        else -> {
            foreground = scheme.onSurfaceVariant
            container = scheme.surfaceContainerHighest.copy(alpha = 0.5f)
            border = scheme.outline.copy(alpha = 0.5f)
        }
    }
    val glow: Float = if (client.active) {
        val transition = rememberInfiniteTransition(label = "glow")
        transition.animateFloat(
            initialValue = 1f,
            targetValue = 0.4f,
            animationSpec = infiniteRepeatable(tween(1600, easing = FastOutSlowInEasing), RepeatMode.Reverse),
            label = "glow",
        ).value
    } else {
        1f
    }
    Surface(
        shape = RoundedCornerShape(50),
        color = container,
        border = BorderStroke(1.dp, border),
        modifier = Modifier.alpha(glow),
    ) {
        Text(
            label,
            style = MaterialTheme.typography.labelMedium,
            fontWeight = FontWeight.SemiBold,
            color = foreground,
            modifier = Modifier.padding(horizontal = 11.dp, vertical = 4.dp),
        )
    }
}

/** Four bars running like on the page: the busier the client, the faster they run. */
@Composable
private fun Equalizer(tint: Color, level: Int) {
    // The panel: 1.3 s a cycle for the slowest traffic, 0.45 s for the heaviest.
    val period = (maxOf(0.45, 1.3 - 0.22 * level) * 1000).toInt()
    val cycle = period * 2
    val transition = rememberInfiniteTransition(label = "equalizer")
    val heights = PHASES.mapIndexed { index, phase ->
        transition.animateFloat(
            initialValue = 0.25f,
            targetValue = 1f,
            animationSpec = infiniteRepeatable(
                animation = tween(period, easing = FastOutSlowInEasing),
                repeatMode = RepeatMode.Reverse,
                initialStartOffset = StartOffset((phase * cycle).toInt()),
            ),
            label = "bar$index",
        )
    }
    Row(
        modifier = Modifier.height(13.dp),
        horizontalArrangement = Arrangement.spacedBy(2.dp),
        verticalAlignment = Alignment.Bottom,
    ) {
        heights.forEach { height ->
            Box(Modifier.width(3.dp).fillMaxHeight(height.value).background(tint, RoundedCornerShape(2.dp)))
        }
    }
}

/** Where in its cycle each bar starts, so that the four never move in unison. */
private val PHASES = listOf(0f, 0.7f, 0.4f, 0.85f)

/**
 * The month's traffic: the server's interface (unless its counter is off), the VPN clients, and
 * the period. It folds up into one line, so that the list can have the screen back.
 */
@Composable
private fun TrafficTiles(traffic: Traffic?, collapsed: Boolean, onToggle: () -> Unit) {
    Column(
        modifier = Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 4.dp),
        verticalArrangement = Arrangement.spacedBy(6.dp),
    ) {
        StatsHeader(traffic, collapsed, onToggle)
        if (!collapsed) {
            // While nothing is loaded yet the server tile is shown too: the three tiles are the usual picture.
            if (traffic == null || traffic.serverTracked) {
                Tile(
                    label = stringResource(R.string.tile_server),
                    value = traffic?.serverRxTx?.let { formatBytes(it.first + it.second) },
                    detail = traffic?.serverRxTx?.let { (received, sent) -> rxTx(received, sent) },
                )
            }
            Tile(
                label = stringResource(R.string.tile_vpn),
                value = traffic?.vpnRxTx?.let { formatBytes(it.first + it.second) },
                detail = traffic?.vpnRxTx?.let { (received, sent) -> rxTx(received, sent) },
            )
            Tile(
                label = stringResource(R.string.tile_period),
                value = traffic?.month,
                detail = traffic?.let {
                    if (it.since.isEmpty()) stringResource(R.string.tile_since_pending) else stringResource(R.string.tile_since_fmt, it.since)
                },
            )
        }
    }
}

/** The line the tiles fold up into: the month and the totals. A tap unfolds them back. */
@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun StatsHeader(traffic: Traffic?, collapsed: Boolean, onToggle: () -> Unit) {
    val scheme = MaterialTheme.colorScheme
    val state = stringResource(if (collapsed) R.string.stats_state_collapsed else R.string.stats_state_expanded)
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(12.dp))
            .clickable(onClick = onToggle, role = Role.Button)
            .semantics { stateDescription = state }
            .padding(start = 4.dp, top = 8.dp, bottom = 8.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Column(Modifier.weight(1f)) {
            Text(
                traffic?.let { stringResource(R.string.stats_title_fmt, it.month) } ?: stringResource(R.string.stats_title),
                style = MaterialTheme.typography.titleSmall,
                fontWeight = FontWeight.SemiBold,
                maxLines = 2,
                overflow = TextOverflow.Ellipsis,
            )
            if (traffic != null) {
                // Every figure is a piece of its own: on a narrow screen the second one moves to
                // the next line whole, and a figure never breaks between its number and its unit.
                FlowRow(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                    statsSummary(traffic).forEachIndexed { index, part ->
                        if (index > 0) {
                            Text("·", style = MaterialTheme.typography.labelMedium, color = scheme.onSurfaceVariant, maxLines = 1)
                        }
                        Text(
                            part,
                            style = MaterialTheme.typography.labelMedium,
                            color = scheme.onSurfaceVariant,
                            maxLines = 1,
                            softWrap = false,
                            overflow = TextOverflow.Ellipsis,
                        )
                    }
                }
            }
        }
        Icon(
            if (collapsed) Icons.Default.KeyboardArrowDown else Icons.Default.KeyboardArrowUp,
            contentDescription = stringResource(if (collapsed) R.string.stats_expand else R.string.stats_collapse),
            tint = scheme.onSurfaceVariant,
        )
    }
}

/** The totals of the folded line, in the order of the tiles. */
@Composable
private fun statsSummary(traffic: Traffic): List<String> {
    val server = if (traffic.serverTracked) traffic.serverRxTx?.let { formatBytes(it.first + it.second) } else null
    val vpn = traffic.vpnRxTx?.let { formatBytes(it.first + it.second) }
    val parts = listOfNotNull(
        server?.let { stringResource(R.string.stats_summary_server_fmt, it) },
        vpn?.let { stringResource(R.string.stats_summary_vpn_fmt, it) },
    )
    return if (parts.isEmpty()) listOf(stringResource(R.string.stats_summary_pending)) else parts
}

@Composable
private fun rxTx(received: Long, sent: Long): String =
    stringResource(R.string.tile_rx_tx_fmt, formatBytes(received), formatBytes(sent))

/** One figure of the month: the caption at the left, the figure at the right, the split under it. */
@Composable
private fun Tile(label: String, value: String?, detail: String?) {
    val scheme = MaterialTheme.colorScheme
    Surface(
        shape = RoundedCornerShape(12.dp),
        color = scheme.surfaceContainer,
        border = BorderStroke(1.dp, scheme.outlineVariant),
        modifier = Modifier.fillMaxWidth(),
    ) {
        Column(Modifier.padding(horizontal = 14.dp, vertical = 8.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                Text(
                    label,
                    style = MaterialTheme.typography.labelSmall,
                    color = scheme.onSurfaceVariant,
                    maxLines = 2,
                    overflow = TextOverflow.Ellipsis,
                    modifier = Modifier.weight(1f),
                )
                Text(
                    value ?: "—",
                    style = MaterialTheme.typography.titleMedium,
                    fontWeight = FontWeight.Bold,
                    maxLines = 1,
                    softWrap = false,
                    overflow = TextOverflow.Ellipsis,
                )
            }
            if (detail != null) {
                Text(
                    detail,
                    style = MaterialTheme.typography.labelSmall,
                    color = scheme.onSurfaceVariant,
                    maxLines = 1,
                    softWrap = false,
                    overflow = TextOverflow.Ellipsis,
                    modifier = Modifier.padding(top = 2.dp),
                )
            }
        }
    }
}

/** The list stays on the screen after a failed poll; the failure is said above it. */
@Composable
private fun ErrorBanner(message: String, onRefresh: () -> Unit, onSettings: (() -> Unit)?) {
    val scheme = MaterialTheme.colorScheme
    Surface(
        shape = RoundedCornerShape(14.dp),
        color = scheme.errorContainer,
        modifier = Modifier
            .fillMaxWidth()
            .padding(horizontal = 16.dp, vertical = 8.dp),
    ) {
        Row(
            modifier = Modifier.padding(start = 16.dp, end = 8.dp, top = 4.dp, bottom = 4.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Text(
                message,
                style = MaterialTheme.typography.bodyMedium,
                color = scheme.onErrorContainer,
                modifier = Modifier.weight(1f),
            )
            if (onSettings != null) {
                TextButton(onClick = onSettings) { Text(stringResource(R.string.clients_open_settings)) }
            }
            TextButton(onClick = onRefresh) { Text(stringResource(R.string.retry)) }
        }
    }
}
