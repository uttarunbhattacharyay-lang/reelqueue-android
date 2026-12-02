@file:OptIn(ExperimentalMaterial3Api::class)

package com.uttarun.reelqueue

import android.annotation.SuppressLint
import android.os.Bundle
import android.widget.Toast
import android.webkit.CookieManager
import android.webkit.WebChromeClient
import android.webkit.WebResourceError
import android.webkit.WebResourceRequest
import android.webkit.WebSettings
import android.webkit.WebView
import android.webkit.WebViewClient
import androidx.webkit.WebSettingsCompat
import androidx.webkit.WebViewFeature
import androidx.activity.ComponentActivity
import androidx.activity.compose.BackHandler
import androidx.activity.compose.setContent
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.viewinterop.AndroidView
import kotlinx.coroutines.launch
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

private val Green = Color(0xFF3ECF8E)

class MainActivity : ComponentActivity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        Store.init(this)
        setContent { ReelQueueTheme { AppRoot() } }
    }

    override fun onResume() {
        super.onResume()
        LoginState.refresh(this)
        if (Store.data.settings.quickNotification) QuickNotification.show(this)
    }

    // Copied a reel link in Instagram? Opening ReelQueue adds it automatically.
    override fun onWindowFocusChanged(hasFocus: Boolean) {
        super.onWindowFocusChanged(hasFocus)
        if (hasFocus) ClipboardLink.markIfNew(this)?.let { Toast.makeText(this, it, Toast.LENGTH_SHORT).show() }
    }
}

enum class Tab(val label: String, val icon: ImageVector) {
    Reels("Reels", Icons.Filled.Home),
    Captions("Captions", Icons.Filled.Create),
    Settings("Settings", Icons.Filled.Settings),
}

private fun fmtTime(ms: Long?): String =
    if (ms == null) "" else SimpleDateFormat("d MMM, h:mm a", Locale.getDefault()).format(Date(ms))

@Composable
fun AppRoot() {
    var tab by rememberSaveable { mutableStateOf(Tab.Reels) }
    val snackbar = remember { SnackbarHostState() }
    val scope = rememberCoroutineScope()
    val toast: (String) -> Unit = { msg -> scope.launch { snackbar.showSnackbar(msg) } }
    LaunchedEffect(Unit) { runCatching { Updater.check() } }

    val ctx = LocalContext.current
    LaunchedEffect(Unit) { LoginState.refresh(ctx) }

    Scaffold(
        containerColor = MaterialTheme.colorScheme.background,
        snackbarHost = { SnackbarHost(snackbar) },
        bottomBar = {
            NavigationBar(containerColor = MaterialTheme.colorScheme.surface) {
                Tab.entries.forEach { t ->
                    NavigationBarItem(
                        selected = tab == t,
                        onClick = { tab = t },
                        icon = { Icon(t.icon, contentDescription = null) },
                        label = { Text(t.label) },
                    )
                }
            }
        },
    ) { pad ->
        Box(Modifier.padding(pad).fillMaxSize()) {
            when (tab) {
                Tab.Reels -> ReelsScreen(toast)
                Tab.Captions -> CaptionsScreen(toast)
                Tab.Settings -> SettingsScreen(toast)
            }
            Jobs.busy?.let { LinearProgressIndicator(Modifier.fillMaxWidth().align(Alignment.TopCenter)) }
        }
    }
}

// ---------------------------------------------------------------- Instagram login (for downloading)

// ---------------------------------------------------------------- Reels

@Composable
fun ReelsScreen(toast: (String) -> Unit) {
    val d = Store.data
    val ctx = LocalContext.current
    val ready = d.reels.filter { it.status == "ready" }.sortedBy { it.addedAt }
    val downloading = d.reels.filter { it.status == "downloading" }.sortedBy { it.addedAt }
    val failed = d.reels.filter { it.status == "failed" || it.status == "needs_browser" }
    val posted = d.reels.filter { it.status == "posted" }.sortedByDescending { it.postedAt ?: 0 }
    var link by rememberSaveable { mutableStateOf("") }
    var editing by remember { mutableStateOf<Long?>(null) }
    var showPosted by rememberSaveable { mutableStateOf(false) }

    LazyColumn(contentPadding = PaddingValues(16.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
        item { Header("Reels", "${ready.size} ready to post · ${downloading.size} downloading") }
        Updater.available?.let { u -> item { UpdateBanner(u, toast) } }
        if (!LoginState.loggedIn) item { LoginCard(toast) }
        item {
            Panel {
                Text("Mark a reel", fontWeight = FontWeight.SemiBold)
                Text(
                    "In Instagram: Share → Share to… → ReelQueue. From any website or app: Share → ReelQueue, or paste the link here.",
                    style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant,
                    modifier = Modifier.padding(top = 2.dp),
                )
                Row(verticalAlignment = Alignment.CenterVertically, modifier = Modifier.padding(top = 8.dp)) {
                    OutlinedTextField(link, { link = it }, Modifier.weight(1f), singleLine = true,
                        placeholder = { Text("Reel or video link") })
                    Spacer(Modifier.width(8.dp))
                    Button(onClick = {
                        val l = Engine.extractLink(link)
                        if (l == null) toast("Paste a video link.")
                        else {
                            try { toast(Engine.mark(ctx.applicationContext, l)); link = "" } catch (e: Exception) { toast(e.message ?: "Couldn't add that link.") }
                        }
                    }) { Text("Mark") }
                }
            }
        }

        item { SectionTitle("Ready to post") }
        if (ready.isEmpty()) item { EmptyPanel(if (downloading.isEmpty()) "Mark a reel to get started." else "Downloading…") }
        itemsIndexed(ready, key = { _, r -> "r${r.id}" }) { i, r ->
            val tags = Suggest.countTags(r.hashtags)
            ReelCard(r, preview = Engine.fullText(r), badge = "#${i + 1}") {
                if (tags > Suggest.MAX_TAGS) Text("$tags tags — max 5", color = Orange, style = MaterialTheme.typography.labelSmall)
                Spacer(Modifier.weight(1f))
                IconButton(onClick = { editing = r.id }) { Icon(Icons.Filled.Edit, "Edit caption") }
                IconButton(onClick = { Engine.copy(ctx, r); toast("Caption copied.") }) { Icon(Icons.Filled.Share, "Copy caption") }
                Button(onClick = { toast(Engine.openInInstagram(ctx, r)) }) { Text("Post") }
            }
            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.End) {
                TextButton(onClick = { Engine.delete(ctx, r.id) }) { Text("Delete", color = MaterialTheme.colorScheme.error) }
                TextButton(onClick = { Engine.markPosted(r.id); toast("Marked as posted ✓") }) { Text("I've posted it ✓") }
            }
        }

        if (downloading.isNotEmpty()) {
            item { SectionTitle("Downloading") }
            items(downloading, key = { "d${it.id}" }) { r ->
                ReelCard(r) {
                    CircularProgressIndicator(Modifier.size(18.dp), strokeWidth = 2.dp)
                    Text("Downloading with Seal engine…", style = MaterialTheme.typography.bodySmall)
                }
            }
        }

        if (failed.isNotEmpty()) {
            item { SectionTitle("Didn't download") }
            items(failed, key = { "f${it.id}" }) { r ->
                ReelCard(r) {
                    TextButton(onClick = { Engine.delete(ctx, r.id) }) { Text("Remove") }
                    if (!Engine.isInstagram(r.permalink)) {
                        OutlinedButton(onClick = { Engine.retry(ctx.applicationContext, r.id) }) { Text("Retry") }
                        Button(onClick = { Engine.openFinder(ctx, r) }) { Text("Find video") }
                    } else {
                        OutlinedButton(onClick = { Engine.retry(ctx.applicationContext, r.id) }) { Text("Try again") }
                    }
                }
            }
        }

        if (posted.isNotEmpty()) {
            item {
                TextButton(onClick = { showPosted = !showPosted }) {
                    Text((if (showPosted) "Hide" else "Show") + " posted (${posted.size})")
                }
            }
            if (showPosted) {
                items(posted, key = { "p${it.id}" }) { r ->
                    Panel {
                        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween, verticalAlignment = Alignment.CenterVertically) {
                            Column(Modifier.weight(1f)) {
                                Text(r.creator?.let { "@$it" } ?: "Reel")
                                Text(fmtTime(r.postedAt), style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                            }
                            TextButton(onClick = { Engine.setReel(r.id) { it.copy(status = "ready", postedAt = null) } }) { Text("Undo") }
                            TextButton(onClick = { Engine.delete(ctx, r.id) }) { Text("Delete", color = MaterialTheme.colorScheme.error) }
                        }
                    }
                }
            }
        }
    }

    editing?.let { id ->
        val r = d.reels.firstOrNull { it.id == id }
        if (r == null) {
            LaunchedEffect(id) { editing = null }
        } else {
            EditDialog(r, onDismiss = { editing = null }, toast = toast)
        }
    }
}

@Composable
fun EditDialog(r: Reel, onDismiss: () -> Unit, toast: (String) -> Unit) {
    var caption by remember(r.id) { mutableStateOf(r.caption) }
    var tags by remember(r.id) { mutableStateOf(r.hashtags) }
    var style by remember(r.id) { mutableStateOf(1) }
    val count = Suggest.countTags(tags)

    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text("Caption for @${r.creator ?: "creator"}") },
        text = {
            Column {
                OutlinedTextField(caption, { caption = it }, Modifier.fillMaxWidth().heightIn(min = 130.dp),
                    label = { Text("Caption") })
                OutlinedTextField(tags, { tags = it }, Modifier.fillMaxWidth().padding(top = 8.dp),
                    label = { Text("Hashtags ($count/5)") }, isError = count > Suggest.MAX_TAGS)
                Text(
                    if (count > Suggest.MAX_TAGS) "Instagram allows 5 hashtags per reel — remove ${count - Suggest.MAX_TAGS}."
                    else "Tip: searchable words in the caption help reach as much as hashtags.",
                    style = MaterialTheme.typography.bodySmall,
                    color = if (count > Suggest.MAX_TAGS) Orange else MaterialTheme.colorScheme.onSurfaceVariant,
                    modifier = Modifier.padding(top = 4.dp),
                )
                TextButton(
                    onClick = {
                        val (c, t) = Suggest.forReel(Store.data, r.creator, r.originalCaption, style)
                        caption = c; tags = t; style++
                    },
                    modifier = Modifier.padding(top = 4.dp),
                ) {
                    Icon(Icons.Filled.Refresh, null); Spacer(Modifier.width(6.dp)); Text("Suggest another")
                }
            }
        },
        confirmButton = {
            Button(onClick = {
                Engine.setReel(r.id) { it.copy(caption = caption.trim(), hashtags = tags.trim()) }
                onDismiss()
                toast("Saved.")
            }) { Text("Save") }
        },
        dismissButton = { TextButton(onClick = onDismiss) { Text("Cancel") } },
    )
}

// ---------------------------------------------------------------- Captions

@Composable
fun CaptionsScreen(toast: (String) -> Unit) {
    val d = Store.data
    val s = d.settings
    var brand by remember { mutableStateOf(s.brandTags) }
    var newText by rememberSaveable { mutableStateOf("") }

    LazyColumn(contentPadding = PaddingValues(16.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
        item { Header("Captions", "Used to write each new reel's caption. You can still edit every reel.") }
        item {
            Panel {
                Text("Your page's hashtags", fontWeight = FontWeight.SemiBold)
                Text("Added first to every reel (up to 2). The rest are picked from the creator's own tags and words, 5 in total.",
                    style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                OutlinedTextField(brand, { brand = it }, Modifier.fillMaxWidth().padding(top = 8.dp), singleLine = true,
                    placeholder = { Text("#sareelove #sareefashion") })
                Button(
                    onClick = { Store.settings { it.copy(brandTags = brand.trim()) }; toast("Saved.") },
                    enabled = brand.trim() != s.brandTags,
                    modifier = Modifier.padding(top = 8.dp),
                ) { Text("Save") }
            }
        }
        item {
            Text(
                "Caption styles rotate for each new reel. Placeholders: {handle} = creator's @, {hook} = first line of their caption, {topic} = keywords from their caption.",
                style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant,
                modifier = Modifier.padding(top = 8.dp),
            )
        }
        item {
            Panel {
                OutlinedTextField(newText, { newText = it }, Modifier.fillMaxWidth().heightIn(min = 100.dp),
                    label = { Text("New caption style") }, placeholder = { Text("Six yards of pure grace 🌸 {topic}\n\n🎥 {handle}") })
                Button(
                    onClick = {
                        val t = newText.trim()
                        if (t.isNotEmpty()) {
                            Store.update { it.copy(captions = it.captions + Caption(Store.newId(), t)) }
                            newText = ""
                            toast("Added.")
                        }
                    },
                    modifier = Modifier.padding(top = 8.dp),
                ) { Text("Add style") }
            }
        }
        itemsIndexed(d.captions, key = { _, c -> c.id }) { i, c ->
            var text by remember(c.id, c.text) { mutableStateOf(c.text) }
            Panel {
                Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                    Pill("Style ${i + 1}")
                    Spacer(Modifier.weight(1f))
                    Switch(checked = c.active, onCheckedChange = { on ->
                        Store.update { d2 -> d2.copy(captions = d2.captions.map { if (it.id == c.id) it.copy(active = on) else it }) }
                    })
                }
                OutlinedTextField(text, { text = it }, Modifier.fillMaxWidth().padding(top = 8.dp))
                Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.End) {
                    TextButton(onClick = {
                        Store.update { d2 -> d2.copy(captions = d2.captions.filter { it.id != c.id }) }
                    }) { Text("Delete", color = MaterialTheme.colorScheme.error) }
                    if (text != c.text) {
                        TextButton(onClick = {
                            Store.update { d2 -> d2.copy(captions = d2.captions.map { if (it.id == c.id) it.copy(text = text.trim()) else it }) }
                            toast("Saved.")
                        }) { Text("Save") }
                    }
                }
            }
        }
    }
}

// ---------------------------------------------------------------- Settings

@Composable
fun SettingsScreen(toast: (String) -> Unit) {
    val ctx = LocalContext.current

    LazyColumn(contentPadding = PaddingValues(16.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
        item { Header("Settings") }
        item { SectionTitle("Instagram login (for downloading)") }
        item {
            if (LoginState.loggedIn) {
                Panel {
                    Text("Logged in ✓ — reels can be downloaded.", color = Green)
                    TextButton(onClick = {
                        Cookies.clear(ctx)
                        LoginState.refresh(ctx)
                        toast("Logged out.")
                    }) { Text("Log out", color = MaterialTheme.colorScheme.error) }
                }
            } else {
                LoginCard(toast)
            }
        }
        item { SectionTitle("Quick add") }
        item { QuickAddSettings() }
        item { SectionTitle("Downloads") }
        item {
            Panel {
                Text("Videos are saved to your gallery in Movies › ReelQueue.", style = MaterialTheme.typography.bodyMedium)
                Text("ReelQueue downloads with Seal's engine (yt-dlp). If downloads start failing, update it:",
                    style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant,
                    modifier = Modifier.padding(top = 6.dp))
                OutlinedButton(
                    onClick = { Jobs.run("Updating Seal engine", toast) { SealEngine.update(ctx) } },
                    modifier = Modifier.padding(top = 8.dp),
                ) { Text("Update Seal engine") }
            }
        }
        item { SectionTitle("App updates") }
        item {
            Panel {
                Text("You're on version 3.${Updater.currentBuild}", style = MaterialTheme.typography.bodyMedium)
                val u = Updater.available
                if (u != null) {
                    UpdateBanner(u, toast)
                } else {
                    OutlinedButton(
                        onClick = { Jobs.run("Checking for updates", toast) { if (Updater.check() == null) "You're up to date ✓" else "Update available!" } },
                        modifier = Modifier.padding(top = 8.dp),
                    ) { Text("Check for updates") }
                }
            }
        }
        item { Spacer(Modifier.height(24.dp)) }
    }
}

@Composable
fun UpdateBanner(u: Updater.Update, toast: (String) -> Unit) {
    val ctx = LocalContext.current
    val p = Updater.progress
    Panel {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Column(Modifier.weight(1f)) {
                Text("New version available ✨", fontWeight = FontWeight.SemiBold, color = Pink)
                Text("Version 3.${u.build} · ${u.sizeMb} MB", style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant)
            }
            Button(
                onClick = { Jobs.run("Downloading update", toast) { Updater.install(ctx, u) } },
                enabled = p == null,
            ) { Text(if (p != null) "$p%" else "Update") }
        }
        if (p != null) LinearProgressIndicator(progress = { p / 100f }, modifier = Modifier.fillMaxWidth().padding(top = 8.dp))
    }
}

@Composable
fun LoginCard(toast: (String) -> Unit) {
    val ctx = LocalContext.current
    var paste by remember { mutableStateOf(false) }
    var session by remember { mutableStateOf("") }
    Panel {
        Text("Log in to download reels", fontWeight = FontWeight.SemiBold)
        Text("Without a login, some public reels still download — but Instagram blocks most.",
            style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp), modifier = Modifier.padding(top = 8.dp)) {
            Button(onClick = { ctx.startActivity(android.content.Intent(ctx, LoginActivity::class.java)) }) { Text("Log in") }
            OutlinedButton(onClick = { paste = !paste }) { Text("Paste session ID") }
        }
        if (paste) {
            Text(
                """
                If the login page stays blank:
                1. On a computer, log in at instagram.com in Chrome.
                2. Press F12 → Application → Cookies → https://www.instagram.com
                3. Click “sessionid” and copy its Value.
                4. Send it to your phone and paste it here.
                """.trimIndent(),
                style = MaterialTheme.typography.bodySmall, modifier = Modifier.padding(top = 8.dp),
            )
            OutlinedTextField(session, { session = it }, Modifier.fillMaxWidth().padding(top = 8.dp), singleLine = true,
                label = { Text("sessionid value") })
            Button(onClick = {
                if (Cookies.saveSessionId(ctx, session)) {
                    LoginState.refresh(ctx); session = ""; paste = false; toast("Logged in ✓")
                } else toast("That doesn't look like a session ID.")
            }, modifier = Modifier.padding(top = 8.dp)) { Text("Save") }
        }
    }
}

@Composable
fun QuickAddSettings() {
    val ctx = LocalContext.current
    val s = Store.data.settings
    val permission = androidx.activity.compose.rememberLauncherForActivityResult(
        androidx.activity.result.contract.ActivityResultContracts.RequestPermission()
    ) { granted ->
        if (granted) { Store.settings { it.copy(quickNotification = true) }; QuickNotification.show(ctx) }
    }
    Panel {
        Text("After you tap Copy link in Instagram, any of these adds the reel:", style = MaterialTheme.typography.bodyMedium)
        Text(
            "• Open ReelQueue — it's added automatically\n• Tap the ReelQueue notification (turn on below)\n• Tap the “Add copied reel” tile in your quick settings (pull down twice → ✏️ edit → drag it in)",
            style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant,
            modifier = Modifier.padding(top = 6.dp),
        )
        ToggleRow("Show “Add copied reel” notification", s.quickNotification) { on ->
            if (on) {
                if (android.os.Build.VERSION.SDK_INT >= 33 &&
                    androidx.core.content.ContextCompat.checkSelfPermission(ctx, android.Manifest.permission.POST_NOTIFICATIONS) !=
                    android.content.pm.PackageManager.PERMISSION_GRANTED
                ) {
                    permission.launch(android.Manifest.permission.POST_NOTIFICATIONS)
                } else {
                    Store.settings { it.copy(quickNotification = true) }
                    QuickNotification.show(ctx)
                }
            } else {
                Store.settings { it.copy(quickNotification = false) }
                QuickNotification.hide(ctx)
            }
        }
    }
}

@Composable
fun ToggleRow(label: String, checked: Boolean, onChange: (Boolean) -> Unit) {
    Row(Modifier.fillMaxWidth().padding(vertical = 4.dp), verticalAlignment = Alignment.CenterVertically) {
        Text(label, Modifier.weight(1f).padding(end = 8.dp))
        Switch(checked = checked, onCheckedChange = onChange)
    }
}
