@file:OptIn(ExperimentalMaterial3Api::class)

package com.uttarun.reelqueue

import android.annotation.SuppressLint
import android.os.Bundle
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
    var showLogin by rememberSaveable { mutableStateOf(false) }
    val snackbar = remember { SnackbarHostState() }
    val scope = rememberCoroutineScope()
    val toast: (String) -> Unit = { msg -> scope.launch { snackbar.showSnackbar(msg) } }
    LaunchedEffect(Unit) { runCatching { Updater.check() } }

    if (showLogin || !Store.data.settings.loginSeen) {
        BackHandler(enabled = showLogin) { showLogin = false }
        LoginScreen(onClose = { msg ->
            showLogin = false
            Store.settings { it.copy(loginSeen = true) }
            msg?.let(toast)
        })
        return
    }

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
                Tab.Settings -> SettingsScreen(toast, onLogin = { showLogin = true })
            }
            Jobs.busy?.let { LinearProgressIndicator(Modifier.fillMaxWidth().align(Alignment.TopCenter)) }
        }
    }
}

// ---------------------------------------------------------------- Instagram login (for downloading)

@SuppressLint("SetJavaScriptEnabled")
@Composable
fun LoginScreen(onClose: (String?) -> Unit) {
    val ctx = LocalContext.current
    var progress by remember { mutableStateOf(0) }
    var error by remember { mutableStateOf<String?>(null) }
    var webView by remember { mutableStateOf<WebView?>(null) }
    var closed by remember { mutableStateOf(false) }

    Column(Modifier.fillMaxSize().background(MaterialTheme.colorScheme.background).systemBarsPadding()) {
        Row(Modifier.fillMaxWidth().padding(12.dp), verticalAlignment = Alignment.CenterVertically) {
            Column(Modifier.weight(1f)) {
                Text("Log in to Instagram", fontWeight = FontWeight.SemiBold)
                Text("Needed to download reels. Tap Done when you're in.",
                    style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
            }
            IconButton(onClick = { error = null; webView?.reload() }) { Icon(Icons.Filled.Refresh, "Reload") }
            TextButton(onClick = { onClose(null) }) { Text("Skip") }
            Button(onClick = {
                onClose(if (Cookies.save(ctx)) "Logged in ✓" else "Not logged in yet — you can log in later in Settings.")
            }) { Text("Done") }
        }
        if (progress in 1..99) LinearProgressIndicator(progress = { progress / 100f }, modifier = Modifier.fillMaxWidth())
        error?.let {
            Text(it, color = MaterialTheme.colorScheme.error, style = MaterialTheme.typography.bodySmall,
                modifier = Modifier.padding(horizontal = 12.dp, vertical = 6.dp))
        }
        AndroidView(
            factory = { c ->
                WebView(c).apply {
                    setBackgroundColor(android.graphics.Color.WHITE)
                    settings.javaScriptEnabled = true
                    settings.domStorageEnabled = true
                    @Suppress("DEPRECATION")
                    settings.databaseEnabled = true
                    settings.loadWithOverviewMode = true
                    settings.useWideViewPort = true
                    settings.javaScriptCanOpenWindowsAutomatically = true
                    settings.mixedContentMode = WebSettings.MIXED_CONTENT_COMPATIBILITY_MODE
                    // Instagram shows a blank page to in-app browsers, so look like regular Chrome
                    settings.userAgentString = WebSettings.getDefaultUserAgent(c)
                        .replace("; wv", "")
                        .replace(Regex("Version/\\d+(\\.\\d+)* "), "")
                    // Don't announce the app's name on every request (Instagram blocks logins from apps)
                    if (WebViewFeature.isFeatureSupported(WebViewFeature.REQUESTED_WITH_HEADER_ALLOW_LIST)) {
                        WebSettingsCompat.setRequestedWithHeaderOriginAllowList(settings, emptySet())
                    }
                    CookieManager.getInstance().setAcceptCookie(true)
                    CookieManager.getInstance().setAcceptThirdPartyCookies(this, true)
                    webChromeClient = object : WebChromeClient() {
                        override fun onProgressChanged(view: WebView, newProgress: Int) { progress = newProgress }
                    }
                    webViewClient = object : WebViewClient() {
                        override fun onPageFinished(view: WebView, url: String) {
                            // Close automatically as soon as you're logged in
                            if (!closed && Cookies.save(ctx)) {
                                closed = true
                                onClose("Logged in ✓")
                            }
                        }

                        override fun onReceivedError(view: WebView, request: WebResourceRequest, err: WebResourceError) {
                            if (request.isForMainFrame) error = "Couldn't load Instagram (${err.description}). Check your internet and tap ↻."
                        }
                    }
                    loadUrl("https://www.instagram.com/accounts/login/?next=%2F")
                    webView = this
                }
            },
            modifier = Modifier.weight(1f).fillMaxWidth(),
        )
    }
}

// ---------------------------------------------------------------- Reels

@Composable
fun ReelsScreen(toast: (String) -> Unit) {
    val d = Store.data
    val ctx = LocalContext.current
    val ready = d.reels.filter { it.status == "ready" }.sortedBy { it.addedAt }
    val downloading = d.reels.filter { it.status == "downloading" }.sortedBy { it.addedAt }
    val failed = d.reels.filter { it.status == "failed" }
    val posted = d.reels.filter { it.status == "posted" }.sortedByDescending { it.postedAt ?: 0 }
    var link by rememberSaveable { mutableStateOf("") }
    var editing by remember { mutableStateOf<Long?>(null) }
    var showPosted by rememberSaveable { mutableStateOf(false) }

    LazyColumn(contentPadding = PaddingValues(16.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
        item { Header("Reels", "${ready.size} ready to post · ${downloading.size} downloading") }
        Updater.available?.let { u -> item { UpdateBanner(u, toast) } }
        item {
            Panel {
                Text("Mark a reel", fontWeight = FontWeight.SemiBold)
                Text(
                    "In Instagram, open a reel → tap Share (paper plane) → ReelQueue. Or paste a link:",
                    style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant,
                    modifier = Modifier.padding(top = 2.dp),
                )
                Row(verticalAlignment = Alignment.CenterVertically, modifier = Modifier.padding(top = 8.dp)) {
                    OutlinedTextField(link, { link = it }, Modifier.weight(1f), singleLine = true,
                        placeholder = { Text("instagram.com/reel/…") })
                    Spacer(Modifier.width(8.dp))
                    Button(onClick = {
                        val l = Engine.extractLink(link)
                        if (l == null) toast("Paste an Instagram reel link.")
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
                    OutlinedButton(onClick = { Engine.retry(ctx.applicationContext, r.id) }) { Text("Try again") }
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
fun SettingsScreen(toast: (String) -> Unit, onLogin: () -> Unit) {
    val ctx = LocalContext.current
    var refresh by remember { mutableStateOf(0) }
    val loggedIn = remember(refresh) { Cookies.loggedIn(ctx) }

    LazyColumn(contentPadding = PaddingValues(16.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
        item { Header("Settings") }
        item { SectionTitle("Instagram login") }
        item {
            Panel {
                Text(
                    if (loggedIn) "Logged in ✓ — reels can be downloaded." else "Not logged in. Instagram usually needs a login before reels can be downloaded.",
                    color = if (loggedIn) Green else Orange,
                )
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp), modifier = Modifier.padding(top = 8.dp)) {
                    Button(onClick = onLogin) { Text(if (loggedIn) "Log in again" else "Log in") }
                    if (loggedIn) TextButton(onClick = {
                        Cookies.clear(ctx)
                        refresh++
                        toast("Logged out.")
                    }) { Text("Log out", color = MaterialTheme.colorScheme.error) }
                }
            }
        }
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
