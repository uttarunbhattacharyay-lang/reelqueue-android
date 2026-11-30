@file:OptIn(ExperimentalMaterial3Api::class)

package com.uttarun.reelqueue

import android.annotation.SuppressLint
import android.app.TimePickerDialog
import android.graphics.Bitmap
import android.net.Uri
import android.os.Bundle
import android.webkit.CookieManager
import android.webkit.WebResourceRequest
import android.webkit.WebView
import android.webkit.WebViewClient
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
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.unit.dp
import androidx.compose.ui.viewinterop.AndroidView
import androidx.work.ExistingWorkPolicy
import kotlinx.coroutines.launch
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

private val Green = Color(0xFF3ECF8E)

class MainActivity : ComponentActivity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        Store.init(this)
        PostScheduler.schedule(this, ExistingWorkPolicy.KEEP)
        setContent { ReelQueueTheme { AppRoot() } }
    }
}

enum class Tab(val label: String, val icon: ImageVector) {
    Queue("Queue", Icons.Filled.Home),
    Captions("Hashtags", Icons.Filled.Create),
    Settings("Settings", Icons.Filled.Settings),
}

private fun fmtTime(ms: Long?): String =
    if (ms == null) "" else SimpleDateFormat("d MMM, h:mm a", Locale.getDefault()).format(Date(ms))

@Composable
fun AppRoot() {
    var tab by rememberSaveable { mutableStateOf(Tab.Queue) }
    var showLogin by rememberSaveable { mutableStateOf(false) }
    val snackbar = remember { SnackbarHostState() }
    val scope = rememberCoroutineScope()
    val toast: (String) -> Unit = { msg -> scope.launch { snackbar.showSnackbar(msg) } }
    val s = Store.data.settings

    if (showLogin) {
        BackHandler { showLogin = false }
        LoginScreen(onClose = { msg -> showLogin = false; msg?.let(toast) }, toast = toast)
        return
    }

    Scaffold(
        containerColor = MaterialTheme.colorScheme.background,
        snackbarHost = { SnackbarHost(snackbar) },
        bottomBar = {
            if (Engine.loggedIn(s)) {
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
            }
        },
    ) { pad ->
        Box(Modifier.padding(pad).fillMaxSize()) {
            when {
                !Engine.loggedIn(s) -> SetupScreen(onLogin = { showLogin = true })
                tab == Tab.Queue -> QueueScreen(toast)
                tab == Tab.Captions -> CaptionsScreen(toast)
                else -> SettingsScreen(toast, onLogin = { showLogin = true })
            }
            Jobs.busy?.let { LinearProgressIndicator(Modifier.fillMaxWidth().align(Alignment.TopCenter)) }
        }
    }
}

// ---------------------------------------------------------------- Setup (first run)

@Composable
fun SetupScreen(onLogin: () -> Unit) {
    val s = Store.data.settings
    var appId by rememberSaveable { mutableStateOf(s.appId) }
    var secret by rememberSaveable { mutableStateOf(s.appSecret) }
    var showHelp by rememberSaveable { mutableStateOf(s.appId.isBlank()) }

    LazyColumn(contentPadding = PaddingValues(20.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
        item { Header("ReelQueue", "Log in once. Then tap Share → ReelQueue on any reel in Instagram and it gets posted for you.") }
        item {
            Panel {
                Text("1 · Your Meta app (one time only)", fontWeight = FontWeight.SemiBold)
                Text(
                    "Instagram only lets apps post through an official Meta app. You create it once, paste these two values, and never touch it again.",
                    style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant,
                    modifier = Modifier.padding(top = 4.dp),
                )
                OutlinedTextField(appId, { appId = it.trim() }, Modifier.fillMaxWidth().padding(top = 10.dp), singleLine = true,
                    label = { Text("Instagram app ID") })
                OutlinedTextField(secret, { secret = it.trim() }, Modifier.fillMaxWidth().padding(top = 8.dp), singleLine = true,
                    label = { Text("Instagram app secret") }, visualTransformation = PasswordVisualTransformation())
                TextButton(onClick = { showHelp = !showHelp }) { Text(if (showHelp) "Hide steps" else "How do I get these?") }
                if (showHelp) {
                    Text(
                        """
                        1. Instagram → Settings → Account type: switch to a Professional (Creator or Business) account.
                        2. On a computer, open developers.facebook.com/apps → Create app → choose “Other” → type “Business”.
                        3. In the app, add the product “Instagram” → “API setup with Instagram business login”.
                        4. Under “Set up Instagram business login”, open Business login settings and add this redirect URL:
                           ${InstagramApi.REDIRECT}
                        5. App roles → Roles → Add people → Instagram Tester → your Instagram username. Then in Instagram: Settings → Website permissions → Apps and websites → Tester invites → Accept.
                        6. Copy the Instagram app ID and Instagram app secret from that page into the boxes above.
                        """.trimIndent(),
                        style = MaterialTheme.typography.bodySmall,
                    )
                }
            }
        }
        item {
            Panel {
                Text("2 · Log in with Instagram", fontWeight = FontWeight.SemiBold)
                Text(
                    "Use the account you want to post to. This one login is used for posting and for fetching reels.",
                    style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant,
                    modifier = Modifier.padding(top = 4.dp),
                )
                Button(
                    onClick = {
                        Store.settings { it.copy(appId = appId, appSecret = secret) }
                        onLogin()
                    },
                    enabled = appId.isNotBlank() && secret.isNotBlank(),
                    modifier = Modifier.padding(top = 10.dp).fillMaxWidth(),
                ) { Text("Log in with Instagram") }
            }
        }
    }
}

// ---------------------------------------------------------------- Login (Instagram, in-app)

@SuppressLint("SetJavaScriptEnabled")
@Composable
fun LoginScreen(onClose: (String?) -> Unit, toast: (String) -> Unit) {
    val ctx = LocalContext.current
    val s = Store.data.settings
    var handled by remember { mutableStateOf(false) }

    fun handleRedirect(url: String): Boolean {
        if (!url.startsWith(InstagramApi.REDIRECT)) return false
        if (handled) return true
        handled = true
        val uri = Uri.parse(url)
        val code = uri.getQueryParameter("code")?.removeSuffix("#_")
        if (code.isNullOrBlank()) {
            onClose("Login cancelled: ${uri.getQueryParameter("error_description") ?: "no code returned"}")
            return true
        }
        Cookies.save(ctx)
        onClose(null)
        Jobs.run("Logging in", toast) {
            val updated = InstagramApi.login(Store.data.settings, code)
            Store.settings { updated }
            PostScheduler.schedule(ctx)
            "Logged in as @${updated.igUsername} ✓"
        }
        return true
    }

    Column(Modifier.fillMaxSize().background(MaterialTheme.colorScheme.background).systemBarsPadding()) {
        Row(Modifier.fillMaxWidth().padding(12.dp), verticalAlignment = Alignment.CenterVertically) {
            Text("Log in with Instagram", Modifier.weight(1f), fontWeight = FontWeight.SemiBold)
            TextButton(onClick = { onClose(null) }) { Text("Cancel") }
        }
        AndroidView(
            factory = { c ->
                WebView(c).apply {
                    settings.javaScriptEnabled = true
                    settings.domStorageEnabled = true
                    CookieManager.getInstance().setAcceptCookie(true)
                    CookieManager.getInstance().setAcceptThirdPartyCookies(this, true)
                    webViewClient = object : WebViewClient() {
                        override fun shouldOverrideUrlLoading(view: WebView, request: WebResourceRequest): Boolean =
                            handleRedirect(request.url.toString())

                        override fun onPageStarted(view: WebView, url: String, favicon: Bitmap?) {
                            if (handleRedirect(url)) view.stopLoading() else super.onPageStarted(view, url, favicon)
                        }
                    }
                    loadUrl(InstagramApi.authorizeUrl(s.appId))
                }
            },
            modifier = Modifier.weight(1f).fillMaxWidth(),
        )
    }
}

// ---------------------------------------------------------------- Queue

@Composable
fun QueueScreen(toast: (String) -> Unit) {
    val d = Store.data
    val s = d.settings
    val ctx = LocalContext.current
    val queue = Engine.queueList(d)
    val failed = d.reels.filter { it.status == "failed" }.sortedByDescending { it.id }
    val posted = d.reels.filter { it.status == "posted" }.sortedByDescending { it.postedAt ?: 0 }
    var link by rememberSaveable { mutableStateOf("") }
    var editing by remember { mutableStateOf<Reel?>(null) }

    LazyColumn(contentPadding = PaddingValues(16.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
        item { Header("Queue", "Posting as @${s.igUsername}") }
        item {
            Panel {
                Text("Mark a reel", fontWeight = FontWeight.SemiBold)
                Text(
                    "In Instagram, open a reel → tap Share (paper plane) → ReelQueue. Or paste a link here:",
                    style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant,
                    modifier = Modifier.padding(top = 2.dp),
                )
                Row(verticalAlignment = Alignment.CenterVertically, modifier = Modifier.padding(top = 8.dp)) {
                    OutlinedTextField(link, { link = it }, Modifier.weight(1f), singleLine = true,
                        placeholder = { Text("instagram.com/reel/…") })
                    Spacer(Modifier.width(8.dp))
                    Button(onClick = {
                        val l = Engine.extractLink(link)
                        if (l == null) {
                            toast("Paste an Instagram reel link.")
                        } else {
                            try {
                                val r = Engine.mark(l)
                                Work.afterMark(ctx, r.id)
                                link = ""
                                toast(if (s.mode == "instant") "Marked ✓ Posting now…" else "Marked ✓")
                            } catch (e: Exception) {
                                toast(e.message ?: "Couldn't add that link.")
                            }
                        }
                    }) { Text("Mark") }
                }
            }
        }
        item {
            Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                Stat("Next post", PostScheduler.nextRunText(s), Modifier.weight(1.5f))
                Stat("Queued", queue.size.toString(), Modifier.weight(1f))
                Stat("Posted", posted.size.toString(), Modifier.weight(1f))
            }
        }
        if (s.hashtags.isBlank()) item { Notice("Add your hashtags in the Hashtags tab — they're added to every post.") }

        item { SectionTitle("Up next") }
        if (queue.isEmpty()) item { EmptyPanel("No reels marked yet.") }
        itemsIndexed(queue, key = { _, r -> "q${r.id}" }) { i, r ->
            ReelCard(r, caption = Engine.buildCaption(d, r), badge = "#${i + 1}") {
                if (i == 0) {
                    Button(
                        onClick = {
                            Jobs.run("Posting", toast) {
                                if (Engine.postNext(ctx.applicationContext, r.id) != null) "Posted! 🎉" else "Nothing to post."
                            }
                        },
                        enabled = Jobs.busy == null,
                    ) { Text(if (Jobs.busy == "Posting") "Posting…" else "Post now") }
                    Spacer(Modifier.weight(1f))
                }
                IconButton(onClick = { Engine.move(r.id, up = true) }) { Icon(Icons.Filled.KeyboardArrowUp, "Move up") }
                IconButton(onClick = { Engine.move(r.id, up = false) }) { Icon(Icons.Filled.KeyboardArrowDown, "Move down") }
                IconButton(onClick = { editing = r }) { Icon(Icons.Filled.Edit, "Edit caption") }
                IconButton(onClick = { Engine.remove(r.id) }) { Icon(Icons.Filled.Close, "Remove") }
            }
        }

        if (failed.isNotEmpty()) {
            item { SectionTitle("Didn't post") }
            items(failed, key = { "f${it.id}" }) { r ->
                ReelCard(r) {
                    TextButton(onClick = { Engine.remove(r.id) }) { Text("Remove") }
                    OutlinedButton(onClick = { Engine.requeue(r.id) }) { Text("Try again") }
                }
            }
        }

        if (posted.isNotEmpty()) {
            item { SectionTitle("Posted") }
            item {
                Panel {
                    posted.take(15).forEach { r ->
                        Row(Modifier.fillMaxWidth().padding(vertical = 3.dp), horizontalArrangement = Arrangement.SpaceBetween) {
                            Text(r.creator?.let { "@$it" } ?: "reel")
                            Text(fmtTime(r.postedAt), color = MaterialTheme.colorScheme.onSurfaceVariant, style = MaterialTheme.typography.bodySmall)
                        }
                    }
                }
            }
        }

        item { SectionTitle("Activity") }
        item {
            Panel {
                if (d.log.isEmpty()) Text("No activity yet.", color = MaterialTheme.colorScheme.onSurfaceVariant)
                d.log.take(15).forEach { l ->
                    val c = when (l.level) {
                        "error" -> MaterialTheme.colorScheme.error
                        "success" -> Green
                        "warn" -> Orange
                        else -> MaterialTheme.colorScheme.onSurfaceVariant
                    }
                    Text(
                        SimpleDateFormat("d MMM HH:mm", Locale.getDefault()).format(Date(l.at)) + " · " + l.message,
                        color = c, style = MaterialTheme.typography.bodySmall, modifier = Modifier.padding(vertical = 2.dp),
                    )
                }
            }
        }
    }

    editing?.let { r ->
        var text by remember(r.id) { mutableStateOf(r.captionOverride ?: "") }
        AlertDialog(
            onDismissRequest = { editing = null },
            title = { Text("Caption for this reel") },
            text = {
                Column {
                    OutlinedTextField(text, { text = it }, Modifier.fillMaxWidth().heightIn(min = 140.dp),
                        placeholder = { Text("Leave empty to use your caption list") })
                    Text("Use {handle} for the creator's @. Your hashtags are added automatically.",
                        style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant,
                        modifier = Modifier.padding(top = 6.dp))
                }
            },
            confirmButton = {
                Button(onClick = {
                    Engine.setReel(r.id) { it.copy(captionOverride = text.trim().ifBlank { null }) }
                    editing = null
                }) { Text("Save") }
            },
            dismissButton = { TextButton(onClick = { editing = null }) { Text("Cancel") } },
        )
    }
}

// ---------------------------------------------------------------- Hashtags & captions

@Composable
fun CaptionsScreen(toast: (String) -> Unit) {
    val d = Store.data
    val s = d.settings
    var hashtags by remember { mutableStateOf(s.hashtags) }
    var newText by rememberSaveable { mutableStateOf("") }
    val active = d.captions.filter { it.active }
    val nextId = if (active.isEmpty() || s.captionMode != "rotate") null else active[Math.floorMod(s.captionIndex, active.size)].id

    LazyColumn(contentPadding = PaddingValues(16.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
        item { Header("Hashtags & captions", "Added to every post. The creator is always credited.") }
        item {
            Panel {
                Text("Hashtags", fontWeight = FontWeight.SemiBold)
                OutlinedTextField(hashtags, { hashtags = it }, Modifier.fillMaxWidth().heightIn(min = 90.dp).padding(top = 8.dp),
                    placeholder = { Text("#shoutout #reels #explore") })
                Button(
                    onClick = { Store.settings { it.copy(hashtags = hashtags.trim()) }; toast("Hashtags saved.") },
                    enabled = hashtags.trim() != s.hashtags,
                    modifier = Modifier.padding(top = 8.dp),
                ) { Text("Save hashtags") }
            }
        }
        item {
            Row(verticalAlignment = Alignment.CenterVertically, modifier = Modifier.padding(top = 8.dp)) {
                Text("Captions", fontWeight = FontWeight.SemiBold, modifier = Modifier.weight(1f))
                FilterChip(selected = s.captionMode == "rotate", onClick = { Store.settings { it.copy(captionMode = "rotate") } }, label = { Text("One by one") })
                Spacer(Modifier.width(6.dp))
                FilterChip(selected = s.captionMode == "random", onClick = { Store.settings { it.copy(captionMode = "random") } }, label = { Text("Random") })
            }
        }
        item {
            Text("Use {handle} where the creator's @ should go. If you leave it out, “🎥 @creator” is added.",
                style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
        }
        item {
            Panel {
                OutlinedTextField(newText, { newText = it }, Modifier.fillMaxWidth().heightIn(min = 100.dp),
                    label = { Text("New caption") }, placeholder = { Text("Obsessed with this one 😍\n\n🎥 by {handle}") })
                Button(
                    onClick = {
                        val t = newText.trim()
                        if (t.isNotEmpty()) {
                            Store.update { it.copy(captions = it.captions + Caption(Store.newId(), t)) }
                            newText = ""
                            toast("Caption added.")
                        }
                    },
                    modifier = Modifier.padding(top = 8.dp),
                ) { Text("Add caption") }
            }
        }
        itemsIndexed(d.captions, key = { _, c -> c.id }) { i, c ->
            var text by remember(c.id, c.text) { mutableStateOf(c.text) }
            Panel {
                Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                    Pill("#${i + 1}")
                    if (c.id == nextId) Pill("used next", Green)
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
                            toast("Caption saved.")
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
    val s = Store.data.settings

    fun setS(change: (Settings) -> Settings) {
        Store.settings(change)
        PostScheduler.schedule(ctx, ExistingWorkPolicy.REPLACE)
    }

    LazyColumn(contentPadding = PaddingValues(16.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
        item { Header("Settings") }

        item { SectionTitle("When to post") }
        item {
            Panel {
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    FilterChip(selected = s.mode == "daily", onClick = { setS { it.copy(mode = "daily") } }, label = { Text("Once a day") })
                    FilterChip(selected = s.mode == "instant", onClick = { setS { it.copy(mode = "instant") } }, label = { Text("Right after I mark") })
                }
                if (s.mode == "daily") {
                    Row(Modifier.fillMaxWidth().padding(top = 8.dp), verticalAlignment = Alignment.CenterVertically) {
                        Text("Post one reel every day at", Modifier.weight(1f))
                        OutlinedButton(onClick = {
                            TimePickerDialog(ctx, { _, h, m -> setS { it.copy(postHour = h, postMinute = m) } }, s.postHour, s.postMinute, false).show()
                        }) { Text(PostScheduler.timeText(s)) }
                    }
                } else {
                    Text("Each reel is posted as soon as you share it to ReelQueue.",
                        style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant,
                        modifier = Modifier.padding(top = 8.dp))
                }
                ToggleRow("Send the creator a Collab invite", s.addCollaborator) { on -> setS { it.copy(addCollaborator = on) } }
                ToggleRow("Also show reels in my profile grid", s.shareToFeed) { on -> setS { it.copy(shareToFeed = on) } }
            }
        }

        item { SectionTitle("Account") }
        item {
            Panel {
                Text("Logged in as @${s.igUsername}", color = Green)
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp), modifier = Modifier.padding(top = 8.dp)) {
                    OutlinedButton(onClick = onLogin) { Text("Log in again") }
                    TextButton(onClick = {
                        Cookies.clear(ctx)
                        setS { it.copy(accessToken = "", igUserId = "", igUsername = "", tokenTime = 0) }
                        toast("Logged out.")
                    }) { Text("Log out", color = MaterialTheme.colorScheme.error) }
                }
            }
        }

        item { SectionTitle("Seal engine") }
        item {
            Panel {
                Text("ReelQueue fetches reels with Seal's engine (yt-dlp). If fetching starts failing, update it.",
                    style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                OutlinedButton(
                    onClick = { Jobs.run("Updating Seal engine", toast) { SealEngine.update(ctx) } },
                    modifier = Modifier.padding(top = 8.dp),
                ) { Text("Update Seal engine") }
            }
        }
        item { Spacer(Modifier.height(24.dp)) }
    }
}

@Composable
fun ToggleRow(label: String, checked: Boolean, onChange: (Boolean) -> Unit) {
    Row(Modifier.fillMaxWidth().padding(vertical = 4.dp), verticalAlignment = Alignment.CenterVertically) {
        Text(label, Modifier.weight(1f).padding(end = 8.dp))
        Switch(checked = checked, onCheckedChange = onChange)
    }
}
