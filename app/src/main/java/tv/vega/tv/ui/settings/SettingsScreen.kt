package tv.vega.tv.ui.settings

import android.content.Intent
import android.os.Build
import android.provider.Settings
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.material3.OutlinedTextField
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import androidx.documentfile.provider.DocumentFile
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.tv.material3.Button
import androidx.tv.material3.MaterialTheme
import androidx.tv.material3.Switch
import androidx.tv.material3.Text
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import tv.vega.tv.data.ServiceLocator
import tv.vega.tv.data.diag.DiagLog
import tv.vega.tv.data.net.NetClients
import tv.vega.tv.data.net.ProxyStatus
import tv.vega.tv.data.settings.ProxyPref
import tv.vega.tv.data.settings.SubtitleStyle
import tv.vega.tv.data.warp.WarpApi
import tv.vega.tv.data.warp.WarpMeta
import tv.vega.tv.data.update.ApkUpdater
import tv.vega.tv.data.update.ReleaseInfo
import tv.vega.tv.data.update.UpdateApi
import java.io.File

/**
 * Full parity with web Preference/Appearance/SubtitleSettings/About (TV
 * adapted): playback, subtitles, network (DoH), TMDB key, sync, data
 * management, about/update. Single scroll, D-pad focusable controls.
 */
@OptIn(coil.annotation.ExperimentalCoilApi::class)
@Composable
fun SettingsScreen(onBack: () -> Unit) {
    val ctx = LocalContext.current
    val scope = rememberCoroutineScope()
    val useExternal by ServiceLocator.settings.useExternalPlayer
        .collectAsStateWithLifecycle(initialValue = false)
    val excluded by ServiceLocator.settings.excludedQualities
        .collectAsStateWithLifecycle(initialValue = emptySet())
    val subStyle by ServiceLocator.settings.subtitleStyle
        .collectAsStateWithLifecycle(initialValue = SubtitleStyle())
    val doh by ServiceLocator.settings.doh
        .collectAsStateWithLifecycle(initialValue = "off" to "")
    val proxy by ServiceLocator.settings.proxy
        .collectAsStateWithLifecycle(initialValue = ProxyPref())
    val warpConfig by ServiceLocator.settings.warpConfig
        .collectAsStateWithLifecycle(initialValue = "")
    val warpMeta by ServiceLocator.settings.warpMeta
        .collectAsStateWithLifecycle(initialValue = "")
    val warpAuto by ServiceLocator.settings.warpAuto
        .collectAsStateWithLifecycle(initialValue = true)
    val tmdb by ServiceLocator.settings.tmdbApiKey
        .collectAsStateWithLifecycle(initialValue = "")
    val preferBest by ServiceLocator.settings.preferBestQuality
        .collectAsStateWithLifecycle(initialValue = true)
    val maxFps by ServiceLocator.settings.maxFps
        .collectAsStateWithLifecycle(initialValue = "auto")
    val audioLanguage by ServiceLocator.settings.audioLanguage
        .collectAsStateWithLifecycle(initialValue = "hi")
    val familyFilter by ServiceLocator.settings.familyFilter
        .collectAsStateWithLifecycle(initialValue = true)
    val dnsTune by ServiceLocator.settings.dnsTune
        .collectAsStateWithLifecycle(initialValue = false)

    var tmdbEdit by remember(tmdb) { mutableStateOf(tmdb) }
    var dohUrlEdit by remember(doh) { mutableStateOf(doh.second) }
    var proxyHostEdit by remember(proxy) { mutableStateOf(proxy.host) }
    var proxyPortEdit by remember(proxy) { mutableStateOf(proxy.port.toString()) }
    var proxyState by remember { mutableStateOf(NetClients.proxyState) }
    // Probe the saved proxy once per visit so a stale setting is visibly
    // reported (and ignored) without waiting for a player session.
    LaunchedEffect(Unit) {
        NetClients.refresh(ctx)
        proxyState = NetClients.proxyState
    }
    var status by remember { mutableStateOf<String?>(null) }
    var updateInfo by remember { mutableStateOf<String?>(null) }
    var pendingRelease by remember { mutableStateOf<ReleaseInfo?>(null) }
    // Set when the OS blocks the install: we route to the per-app
    // unknown-sources setting and finish the install once the user returns.
    var pendingInstall by remember { mutableStateOf<File?>(null) }
    var progress by remember { mutableStateOf<Pair<Long, Long>?>(null) }
    var diagRev by remember { mutableStateOf(0) }

    val syncPicker = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocumentTree()) { uri ->
        if (uri != null) {
            runCatching {
                ctx.contentResolver.takePersistableUriPermission(
                    uri, Intent.FLAG_GRANT_READ_URI_PERMISSION or Intent.FLAG_GRANT_WRITE_URI_PERMISSION,
                )
            }
            scope.launch {
                ServiceLocator.sync.setSharedRoot(uri.toString())
                status = "Sync folder set ✓"
                ServiceLocator.syncNow()
            }
        }
    }

    val version = remember {
        runCatching { ctx.packageManager.getPackageInfo(ctx.packageName, 0).versionName }.getOrNull() ?: "1.0"
    }

    fun requestInstall(f: File) {
        if (Build.VERSION.SDK_INT >= 26 && !ctx.packageManager.canRequestPackageInstalls()) {
            pendingInstall = f
            updateInfo = "Allow installs for Vega TV — it continues automatically"
            runCatching {
                ctx.startActivity(
                    Intent(Settings.ACTION_MANAGE_UNKNOWN_APP_SOURCES)
                        .setData(android.net.Uri.parse("package:${ctx.packageName}"))
                        .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK),
                )
            }.onFailure { updateInfo = "Couldn't open Settings: ${it.message}" }
        } else {
            runCatching { ApkUpdater.install(ctx, f) }
                .onSuccess { updateInfo = "Installer opened — confirm to update" }
                .onFailure { updateInfo = "Install failed: ${it.message}" }
        }
    }

    fun downloadAndInstall(r: ReleaseInfo) {
        val url = r.apkUrl ?: return
        scope.launch {
            progress = 0L to 0L
            updateInfo = "Downloading…"
            runCatching {
                ApkUpdater.download(ctx, url, r.apkName) { read, total -> progress = read to total }
            }.onSuccess { f ->
                progress = null
                updateInfo = "Downloaded ✓"
                requestInstall(f)
            }.onFailure {
                progress = null
                updateInfo = "Download failed: ${it.message}"
            }
        }
    }

    val lifecycleOwner = LocalLifecycleOwner.current
    DisposableEffect(lifecycleOwner) {
        val obs = LifecycleEventObserver { _, event ->
            if (event == Lifecycle.Event.ON_RESUME) {
                val f = pendingInstall ?: return@LifecycleEventObserver
                val allowed = Build.VERSION.SDK_INT < 26 ||
                    ctx.packageManager.canRequestPackageInstalls()
                if (allowed) {
                    pendingInstall = null
                    runCatching { ApkUpdater.install(ctx, f) }
                        .onSuccess { updateInfo = "Installer opened — confirm to update" }
                        .onFailure { updateInfo = "Install failed: ${it.message}" }
                }
            }
        }
        lifecycleOwner.lifecycle.addObserver(obs)
        onDispose { lifecycleOwner.lifecycle.removeObserver(obs) }
    }

    LazyColumn(
        Modifier.fillMaxSize(),
        contentPadding = PaddingValues(horizontal = 24.dp, vertical = 16.dp),
        verticalArrangement = Arrangement.spacedBy(16.dp),
    ) {
        item(key = "head") { Text("Settings", style = MaterialTheme.typography.headlineSmall) }
        status?.let { item(key = "status") { Text(it, color = MaterialTheme.colorScheme.primary) } }

        item(key = "pb-h") { Section("Playback") }
        item(key = "pb-ext") {
            SwitchRow("External player", "Open streams in VLC/MX instead of built-in", useExternal) {
                scope.launch { ServiceLocator.settings.setExternal(it) }
            }
        }
        item(key = "pb-best") {
            SwitchRow(
                "Best quality by default",
                "Start on the highest rendition the provider offers, not the first one listed",
                preferBest,
            ) { scope.launch { ServiceLocator.settings.setPreferBestQuality(it) } }
        }
        item(key = "pb-audio") {
            Text("Default audio", style = MaterialTheme.typography.titleMedium)
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp), modifier = Modifier.padding(top = 6.dp)) {
                listOf("hi" to "Hindi", "en" to "English").forEach { (v, l) ->
                    Button(onClick = { scope.launch { ServiceLocator.settings.setAudioLanguage(v) } }) {
                        Text((if (audioLanguage == v) "✓ " else "") + l)
                    }
                }
            }
            Text(
                "Hindi plays when the provider offers it. If not, the source default plays; " +
                    "MENU ▸ Audio changes it for the current stream.",
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }
        item(key = "pb-fps") {
            Text("Frame rate cap", style = MaterialTheme.typography.titleMedium)
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp), modifier = Modifier.padding(top = 6.dp)) {
                listOf("auto" to "Auto", "24" to "24", "30" to "30", "50" to "50", "60" to "60")
                    .forEach { (v, l) ->
                        Button(onClick = { scope.launch { ServiceLocator.settings.setMaxFps(v) } }) {
                            Text((if (maxFps == v) "✓ " else "") + l)
                        }
                    }
            }
            Text(
                "Auto lets the source's own rate through. Cap only if the box cannot keep up.",
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }
        item(key = "pb-q") {
            Text("Excluded qualities", style = MaterialTheme.typography.titleMedium)
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp), modifier = Modifier.padding(top = 6.dp)) {
                listOf("360p", "480p", "720p").forEach { q ->
                    val on = q in excluded
                    Button(onClick = {
                        scope.launch {
                            ServiceLocator.settings.setExcludedQualities(
                                if (on) excluded - q else excluded + q,
                            )
                        }
                    }) { Text((if (on) "✓ " else "") + q) }
                }
            }
        }

        item(key = "content-h") { Section("Content") }
        item(key = "content-family") {
            SwitchRow(
                "Family filter",
                "Hide 18+, adult, erotic, nudity and sex-related titles from every installed provider. " +
                    "Duplicate cards are removed from Home. Provider listings do not expose spoken language, " +
                    "so bad language cannot be detected before playback.",
                familyFilter,
            ) { scope.launch { ServiceLocator.settings.setFamilyFilter(it) } }
        }

        item(key = "sub-h") { Section("Subtitles") }
        item(key = "sub-scale") {
            Text("Size", style = MaterialTheme.typography.titleMedium)
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp), modifier = Modifier.padding(top = 6.dp)) {
                listOf(0.75f to "S", 1f to "M", 1.25f to "L", 1.5f to "XL").forEach { (v, l) ->
                    Button(onClick = { scope.launch { ServiceLocator.settings.setSubtitleStyle(subStyle.copy(scale = v)) } }) {
                        Text((if (subStyle.scale == v) "✓ " else "") + l)
                    }
                }
            }
        }
        item(key = "sub-color") {
            Text("Color", style = MaterialTheme.typography.titleMedium)
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp), modifier = Modifier.padding(top = 6.dp)) {
                listOf("#FFFFFF" to "White", "#FFFF00" to "Yellow", "#00FFFF" to "Cyan", "#00FF00" to "Green").forEach { (v, l) ->
                    Button(onClick = { scope.launch { ServiceLocator.settings.setSubtitleStyle(subStyle.copy(color = v)) } }) {
                        Text((if (subStyle.color == v) "✓ " else "") + l)
                    }
                }
            }
        }
        item(key = "sub-edge") {
            Text("Edge", style = MaterialTheme.typography.titleMedium)
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp), modifier = Modifier.padding(top = 6.dp)) {
                listOf("outline", "dropShadow", "raised", "depressed", "none").forEach { v ->
                    Button(onClick = { scope.launch { ServiceLocator.settings.setSubtitleStyle(subStyle.copy(edge = v)) } }) {
                        Text((if (subStyle.edge == v) "✓ " else "") + v)
                    }
                }
            }
        }

        item(key = "net-h") { Section("Network") }
        item(key = "net-check") {
            Text("Connection test", style = MaterialTheme.typography.titleMedium)
            Text(
                "Checks DNS, TLS and the native provider bridge before blaming a provider.",
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                modifier = Modifier.padding(top = 4.dp),
            )
            Button(
                onClick = {
                    scope.launch { status = "Testing…"; status = runNetCheck(ctx) }
                },
                modifier = Modifier.padding(top = 8.dp),
            ) { Text("Run test") }
        }
        item(key = "net-doh") {
            Text("DNS over HTTPS", style = MaterialTheme.typography.titleMedium)
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp), modifier = Modifier.padding(top = 6.dp)) {
                listOf("off" to "Off", "cloudflare" to "Cloudflare", "google" to "Google", "custom" to "Custom").forEach { (v, l) ->
                    Button(onClick = {
                        scope.launch {
                            ServiceLocator.settings.setDoh(v, dohUrlEdit)
                            NetClients.refresh(ctx)
                            status = "DNS updated ✓"
                        }
                    }) { Text((if (doh.first == v) "✓ " else "") + l) }
                }
            }
            if (doh.first == "custom") {
                OutlinedTextField(
                    value = dohUrlEdit,
                    onValueChange = { dohUrlEdit = it },
                    placeholder = { Text("https://…/dns-query") },
                    singleLine = true,
                    modifier = Modifier.fillMaxWidth().padding(top = 8.dp),
                )
                Button(onClick = {
                    scope.launch {
                        ServiceLocator.settings.setDoh("custom", dohUrlEdit)
                        NetClients.refresh(ctx)
                        status = "DNS updated ✓"
                    }
                }, modifier = Modifier.padding(top = 8.dp)) { Text("Save") }
            }
        }
        item(key = "net-warp") {
            Text("External proxy (optional)", style = MaterialTheme.typography.titleMedium)
            Text(
                "Only for a SOCKS5/HTTP proxy another app exposes on this TV " +
                    "(for example a separate WARP client). An unreachable proxy is " +
                    "ignored automatically, so the app keeps using direct networking.",
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
            if (proxy.mode != "off") {
                val stateText = when (proxyState) {
                    ProxyStatus.ACTIVE -> "Proxy reachable. In use for app requests."
                    ProxyStatus.UNREACHABLE -> "Proxy unreachable. Ignored, using direct network."
                    ProxyStatus.OFF -> "Proxy off."
                }
                Text(
                    stateText,
                    style = MaterialTheme.typography.bodySmall,
                    color = if (proxyState == ProxyStatus.UNREACHABLE) MaterialTheme.colorScheme.error
                    else MaterialTheme.colorScheme.primary,
                    modifier = Modifier.padding(top = 4.dp),
                )
                if (proxyState == ProxyStatus.UNREACHABLE) {
                    Button(
                        onClick = {
                            scope.launch {
                                ServiceLocator.settings.setProxy(
                                    "off", proxyHostEdit, proxyPortEdit.toIntOrNull() ?: 1080,
                                )
                                NetClients.refresh(ctx)
                                proxyState = NetClients.proxyState
                                status = "Proxy off ✓"
                            }
                        },
                        modifier = Modifier.padding(top = 4.dp),
                    ) { Text("Turn off proxy") }
                }
            }
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp), modifier = Modifier.padding(top = 6.dp)) {
                listOf("off" to "Off", "socks5" to "SOCKS5", "http" to "HTTP").forEach { (v, l) ->
                    Button(onClick = {
                        scope.launch {
                            ServiceLocator.settings.setProxy(
                                v, proxyHostEdit, proxyPortEdit.toIntOrNull() ?: 1080,
                            )
                            NetClients.refresh(ctx)
                            proxyState = NetClients.proxyState
                            status = when {
                                v == "off" -> "Proxy off ✓"
                                proxyState == ProxyStatus.UNREACHABLE -> "Proxy unreachable — ignored"
                                else -> "Proxy set ✓"
                            }
                        }
                    }) { Text((if (proxy.mode == v) "✓ " else "") + l) }
                }
            }
            if (proxy.mode != "off") {
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp), modifier = Modifier.padding(top = 8.dp)) {
                    OutlinedTextField(
                        value = proxyHostEdit,
                        onValueChange = { proxyHostEdit = it },
                        placeholder = { Text("127.0.0.1") },
                        singleLine = true,
                        modifier = Modifier.width(220.dp),
                    )
                    OutlinedTextField(
                        value = proxyPortEdit,
                        onValueChange = { proxyPortEdit = it.filter { c -> c.isDigit() } },
                        placeholder = { Text("1080") },
                        singleLine = true,
                        modifier = Modifier.width(120.dp),
                    )
                    Button(onClick = {
                        scope.launch {
                            ServiceLocator.settings.setProxy(
                                proxy.mode, proxyHostEdit, proxyPortEdit.toIntOrNull() ?: 1080,
                            )
                            NetClients.refresh(ctx)
                            proxyState = NetClients.proxyState
                            status = if (proxyState == ProxyStatus.UNREACHABLE) "Proxy unreachable — ignored" else "Proxy saved ✓"
                        }
                    }) { Text("Save") }
                }
            }
            Spacer(Modifier.height(12.dp))
            Text("In-app WARP tunnel (player)", style = MaterialTheme.typography.titleMedium)
            val savedMeta = remember(warpMeta) { WarpMeta.decode(warpMeta) }
            Text(
                if (warpConfig.isBlank()) {
                    "Built into this app (WireGuard VPN), no extra app needed. Registering creates a free WARP device. The player only tries WARP when the stream is slow through every DNS resolver; it then keeps WARP only if the stream is measurably faster through it. Only this app's traffic uses it."
                } else {
                    "Configured. The player only connects WARP when the stream is slow through every DNS resolver, finds a Cloudflare edge that answers, proves it works, and keeps it only if the stream is faster. The badge in the player always shows its state (press OK on it to retry after a failure); nothing else on the TV is routed. " +
                        when {
                            savedMeta.registered.isEmpty() && savedMeta.lastGood == null ->
                                "Re-register once to store Cloudflare's current edge list (optional; well-known edges are still tried)."
                            else ->
                                buildList {
                                    if (savedMeta.registered.isNotEmpty()) {
                                        add("${savedMeta.registered.size} edge candidates saved")
                                    }
                                    savedMeta.lastGood?.let { add("last working edge: ${it.label()}") }
                                }.joinToString("; ") + "."
                        }
                },
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp), modifier = Modifier.padding(top = 6.dp)) {
                Button(onClick = {
                    scope.launch {
                        status = "Registering WARP…"
                        val cfg = withContext(Dispatchers.IO) { WarpApi.register() }
                        if (cfg != null) {
                            // A re-registration keeps the edge that last
                            // worked: anycast edges are shared by every WARP
                            // registration, so the hint stays valid and the
                            // next session still starts with a quick probe.
                            val lastGood = savedMeta.lastGood ?: cfg.meta.lastGood
                            val meta = cfg.meta.copy(lastGood = lastGood)
                            ServiceLocator.settings.setWarpConfig(cfg.toIni())
                            ServiceLocator.settings.setWarpMeta(meta.encode())
                            status = "WARP ready ✓ (${cfg.meta.registered.size} edge candidates saved)"
                        } else {
                            status = "WARP registration failed"
                        }
                    }
                }) { Text(if (warpConfig.isBlank()) "Set up WARP" else "Re-register") }
                if (warpConfig.isNotBlank()) {
                    Button(onClick = {
                        scope.launch {
                            ServiceLocator.settings.setWarpConfig("")
                            ServiceLocator.settings.setWarpMeta("")
                            status = "WARP removed"
                        }
                    }) { Text("Remove") }
                }
            }
            SwitchRow(
                title = "Check WARP speed in player",
                desc = "Compares the default path with the WARP tunnel on each player session and keeps the faster one.",
                checked = warpAuto,
                onChange = { scope.launch { ServiceLocator.settings.setWarpAuto(it) } },
            )
        }
        item(key = "net-dns-tune") {
            SwitchRow(
                title = "Measure DNS per video",
                desc = "Scores this video's host through each resolver and pins the fastest for it. " +
                    "Off by default: it costs a few extra range requests while the video plays.",
                checked = dnsTune,
                onChange = { scope.launch { ServiceLocator.settings.setDnsTune(it) } },
            )
        }

        item(key = "meta-h") { Section("Metadata") }
        item(key = "meta-tmdb") {
            Text("TMDB API key (enables title/synopsis enrichment)", style = MaterialTheme.typography.titleMedium)
            OutlinedTextField(
                value = tmdbEdit,
                onValueChange = { tmdbEdit = it },
                placeholder = { Text("Paste key or leave empty") },
                singleLine = true,
                modifier = Modifier.fillMaxWidth().padding(top = 6.dp),
            )
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp), modifier = Modifier.padding(top = 8.dp)) {
                Button(onClick = {
                    scope.launch { ServiceLocator.settings.setTmdbKey(tmdbEdit); status = "Key saved ✓" }
                }) { Text("Save") }
                Button(onClick = {
                    scope.launch { ServiceLocator.settings.setTmdbKey(""); status = "Key cleared" }
                }) { Text("Clear") }
            }
        }

        item(key = "sync-h") { Section("Sync") }
        item(key = "sync-b") {
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                Button(onClick = { syncPicker.launch(null) }) { Text("Shared folder") }
                Button(onClick = {
                    scope.launch { ServiceLocator.syncNow(); status = "Syncing…" }
                }) { Text("Sync now") }
            }
        }

        item(key = "data-h") { Section("Data") }
        item(key = "data-b") {
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                Button(onClick = {
                    scope.launch {
                        runCatching {
                            coil.Coil.imageLoader(ctx).diskCache?.clear()
                            coil.Coil.imageLoader(ctx).memoryCache?.clear()
                            java.io.File(ctx.cacheDir, "subs").deleteRecursively()
                        }
                        status = "Cache cleared ✓"
                    }
                }) { Text("Clear cache") }
                Button(onClick = {
                    scope.launch {
                        status = runCatching {
                            eraseAll(ctx)
                            "Erased — restart the app"
                        }.getOrElse { "Failed" }
                    }
                }) { Text("Erase all data") }
            }
        }

        item(key = "about-h") { Section("About") }
        item(key = "about-v") {
            Text("Vega TV v$version", style = MaterialTheme.typography.titleMedium)
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp), modifier = Modifier.padding(top = 8.dp)) {
                Button(onClick = {
                    scope.launch {
                        updateInfo = "Checking…"
                        pendingRelease = null
                        progress = null
                        runCatching { UpdateApi.latest() }.onSuccess { r ->
                            if (UpdateApi.isNewer(r.tag, "v$version")) {
                                pendingRelease = r
                                updateInfo = buildString {
                                    append("Update available: ${r.tag}")
                                    if (r.name.isNotBlank()) append(" — ${r.name}")
                                    val mb = ApkUpdater.sizeLabel(r.apkSize)
                                    if (mb.isNotBlank()) append(" ($mb)")
                                }
                            } else updateInfo = "Up to date ✓"
                        }.onFailure { updateInfo = "Check failed: ${it.message}" }
                    }
                }) { Text("Check now") }
                pendingRelease?.let { r ->
                    if (r.apkUrl != null) {
                        Button(onClick = { downloadAndInstall(r) }, enabled = progress == null) {
                            Text(if (progress != null) "Downloading…" else "Download & install")
                        }
                    } else {
                        // A release without an attached APK: offer the page instead.
                        Button(onClick = {
                            runCatching {
                                ctx.startActivity(Intent(Intent.ACTION_VIEW, android.net.Uri.parse(r.htmlUrl)))
                            }
                        }) { Text("Open releases") }
                    }
                }
            }
            progress?.let { (read, total) ->
                val pct = if (total > 0) (read * 100 / total).toInt() else -1
                Text(
                    if (pct >= 0) "Downloading… $pct%"
                    else "Downloading… ${read / 1024 / 1024} MB",
                    color = MaterialTheme.colorScheme.primary,
                    modifier = Modifier.padding(top = 6.dp),
                )
            }
            updateInfo?.let {
                Text(it, color = MaterialTheme.colorScheme.onSurfaceVariant, modifier = Modifier.padding(top = 6.dp))
            }
            // A box that hard-reboots on a decoder fault leaves no reachable
            // stack trace; these two files are written before the fault and
            // are the only forensic evidence available after it.
            Column(Modifier.padding(top = 14.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                Text("Diagnostics", style = MaterialTheme.typography.titleSmall)
                val lastPlayback = remember(diagRev) { DiagLog.read(ctx, DiagLog.LAST_PLAYBACK) }
                val lastCrash = remember(diagRev) { DiagLog.read(ctx, DiagLog.LAST_CRASH) }
                val lastWarp = remember(diagRev) { DiagLog.read(ctx, DiagLog.LAST_WARP) }
                val lastDetail = remember(diagRev) { DiagLog.read(ctx, DiagLog.LAST_DETAIL) }
                Text(
                    "Last playback:\n${lastPlayback ?: "—"}",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
                Text(
                    "Last WARP session:\n${lastWarp ?: "—"}",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
                Text(
                    "Last title load failure:\n${lastDetail ?: "none"}",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
                Text(
                    "Last crash:\n${lastCrash ?: "none"}",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
                Button(onClick = {
                    DiagLog.clear(ctx, DiagLog.LAST_CRASH)
                    DiagLog.clear(ctx, DiagLog.LAST_PLAYBACK)
                    DiagLog.clear(ctx, DiagLog.LAST_WARP)
                    DiagLog.clear(ctx, DiagLog.LAST_DETAIL)
                    diagRev++
                }) { Text("Clear diagnostics") }
            }
        }

        item(key = "back") {
            Spacer(Modifier.height(8.dp))
            Button(onClick = onBack) { Text("Back") }
        }
    }
}

@Composable
private fun Section(t: String) {
    Text(t, style = MaterialTheme.typography.titleLarge, color = MaterialTheme.colorScheme.primary)
}

/**
 * Layered connectivity probe. Reports the first layer that fails so a provider
 * problem isn't mistaken for a network one (or the reverse). Uses the same OkHttp
 * client as the provider bridge, so a pass here means the bridge's transport works.
 */
private suspend fun runNetCheck(ctx: android.content.Context): String {
    val client = NetClients.http
    suspend fun probe(label: String, url: String) =
        withContext(Dispatchers.IO) {
            runCatching {
                client.newCall(okhttp3.Request.Builder().url(url).build()).execute().use { r ->
                    "$label → HTTP ${r.code}"
                }
            }.getOrElse { "$label → FAILED: ${it.javaClass.simpleName}: ${it.message}" }
        }
    val lines = mutableListOf<String>()
    lines += probe("DNS/TLS (github raw)", "https://raw.githubusercontent.com/Zenda-Cross/vega-providers/refs/heads/main/urls.json")
    lines += probe("Provider site (vegamovies)", "https://vegamovies.gallery/page/1/")
    // The native bridge is what provider JS actually uses; exercise it directly.
    lines += runCatching {
        val r = tv.vega.tv.data.providers.ProviderHttp()
            .fetch("""{"url":"https://vegamovies.gallery/page/1/","method":"GET","headers":{}}""")
        if (r.contains("\"ok\":true")) "Native bridge → OK" else "Native bridge → ${r.take(120)}"
    }.getOrElse { "Native bridge → FAILED: ${it.message}" }
    return lines.joinToString("   |   ")
}

@Composable
private fun SwitchRow(title: String, desc: String, checked: Boolean, onChange: (Boolean) -> Unit) {
    Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
        Column(Modifier.weight(1f)) {
            Text(title, style = MaterialTheme.typography.titleMedium)
            if (desc.isNotBlank()) {
                Text(desc, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
            }
        }
        Switch(checked = checked, onCheckedChange = onChange)
    }
}

private suspend fun eraseAll(ctx: android.content.Context) {
    // DataStore Preferences are NOT in shared_prefs — they live in
    // files/datastore/<name>.preferences_pb. Deleting only shared_prefs left the
    // installed-provider and active-provider index intact, so "Erase all data"
    // came back with Zenda-Cross still listed as installed. Clear the real
    // location, and the classic mirror some OEM builds keep.
    listOf(
        java.io.File(ctx.applicationInfo.dataDir, "shared_prefs"),
        java.io.File(ctx.filesDir, "datastore"),
        java.io.File(ctx.applicationInfo.dataDir, "datastore"),
    ).forEach { dir -> dir.listFiles()?.forEach { runCatching { it.delete() } } }
    java.io.File(ctx.filesDir, "providers").deleteRecursively()
    java.io.File(ctx.filesDir, ".vega-sync").deleteRecursively()
    ctx.cacheDir.deleteRecursively()
}
