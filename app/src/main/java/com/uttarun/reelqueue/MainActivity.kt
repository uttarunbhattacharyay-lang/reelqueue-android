@file:OptIn(ExperimentalMaterial3Api::class)

package com.uttarun.reelqueue

import android.annotation.SuppressLint
import android.app.TimePickerDialog
import android.os.Bundle
import android.webkit.CookieManager
import android.webkit.WebView
import android.webkit.WebViewClient
import androidx.activity.ComponentActivity
import androidx.activity.compose.BackHandler
import androidx.activity.compose.setContent
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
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
    Profiles("Profiles", Icons.Filled.Person),
    Captions("Captions", Icons.Filled.Create),
    Settings("Settings", Icons.Filled.Settings),
}

private fun fmtTime(ms: Long?): String =
    if (ms == null) "never" else SimpleDateFormat("d MMM, h:mm a", Locale.getDefault()).format(Date(ms))

@Composable
fun AppRoot() {
    var tab by rememberSaveable { mutableStateOf(Tab.Queue) }
    var openProfile by rememberSaveable { mutableStateOf<Long?>(null) }
    var showLogin by rememberSaveable { mutableStateOf(false) }
    val snackbar = remember { SnackbarHostState() }
    val scope = rememberCoroutineScope()
    val toast: (String) -> Unit = { msg -> scope.launch { snackbar.showSnackbar(msg) } }

    if (showLogin) {
        BackHandler { showLogin = false }
        LoginScreen(onDone = { msg -> showLogin = false; toast(msg) })
        return
    }

    Scaffold(
        containerColor = MaterialTheme.colorScheme.background,
        snackbarHost = { SnackbarHost(snackbar) },
        bottomBar = {
            NavigationBar(containerColor = MaterialTheme.colorScheme.surface) {
                Tab.entries.forEach { t ->
                    NavigationBarItem(
                        selected = tab == t && openProfile == null,
                        onClick = { tab = t; openProfile = null },
                        icon = { Icon(t.icon, contentDescription = null) },
                        label = { Text(t.label) },
                    )
                }
            }
        },
    ) { pad ->
        Box(Modifier.padding(pad).fillMaxSize()) {
            val pid = openProfile
            when {
                pid != null -> {
                    BackHandler { openProfile = null }
                    ProfileDetailScreen(pid, onBack = { openProfile = null }, toast = toast)
                }
                tab == Tab.Queue -> QueueScreen(toast)
                tab == Tab.Profiles -> ProfilesScreen(toast, onOpen = { openProfile = it })
                tab == Tab.Captions -> CaptionsScreen(toast)
                else -> SettingsScreen(toast, onLogin = { showLogin = true })
            }
            Jobs.busy?.let {
                LinearProgressIndicator(Modifier.fillMaxWidth().align(Alignment.TopCenter))
            }
        }
    }
}

// ---------------------------------------------------------------- Queue

@Composable
fun QueueScreen(toast: (String) -> Unit) {
    val d = Store.data
    val s = d.settings
    val ctx = LocalContext.current
    val configured = s.accessToken.isNotBlank() && s.igUserId.isNotBlank()
    val next = Engine.pickNext(d)
    val queue = Engine.queueList(d)
    val failed = d.reels.filter { it.status == "failed" }.sortedByDescending { it.id }.take(10)
    val posted = d.reels.filter { it.status == "posted" }.sortedByDescending { it.postedAt ?: 0 }
    var editing by remember { mutableStateOf<Reel?>(null) }

    LazyColumn(contentPadding = PaddingValues(16.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
        item { Header("Queue", "One reel a day, credited to its creator.") }
        if (!configured) item { Notice("Connect your Instagram account in Settings to start posting.") }
        item {
            Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                Stat("Next post", PostScheduler.nextRunText(s) ?: "Auto-post off", Modifier.weight(1.4f))
                Stat("Queued", queue.size.toString(), Modifier.weight(1f))
                Stat("Posted", posted.size.toString(), Modifier.weight(1f))
            }
        }

        item { SectionTitle("Up next") }
        item {
            if (next == null) {
                EmptyPanel("Nothing to post yet.\nMark a creator in Profiles to get started.")
            } else {
                ReelCard(next, d, caption = Engine.buildCaption(d, next), badge = if (next.status == "found") "auto-picked" else "next") {
                    Button(
                        onClick = {
                            Jobs.run("Posting", toast) {
                                if (Engine.postNext(ctx.applicationContext, next.id) != null) "Posted! 🎉" else "Nothing to post."
                            }
                        },
                        enabled = configured && Jobs.busy == null,
                    ) { Text(if (Jobs.busy == "Posting") "Posting…" else "Post now") }
                }
            }
        }

        if (queue.isNotEmpty()) {
            item { SectionTitle("Queue order") }
            itemsIndexed(queue, key = { _, r -> "q${r.id}" }) { i, r ->
                ReelCard(r, d, caption = Engine.buildCaption(d, r), badge = "#${i + 1}") {
                    IconButton(onClick = { Engine.move(r.id, up = true) }) { Icon(Icons.Filled.KeyboardArrowUp, "Move up") }
                    IconButton(onClick = { Engine.move(r.id, up = false) }) { Icon(Icons.Filled.KeyboardArrowDown, "Move down") }
                    IconButton(onClick = { editing = r }) { Icon(Icons.Filled.Edit, "Edit caption") }
                    IconButton(onClick = { Engine.setReel(r.id) { it.copy(status = "found", queuePos = null) } }) {
                        Icon(Icons.Filled.Close, "Remove from queue")
                    }
                }
            }
        }

        if (failed.isNotEmpty()) {
            item { SectionTitle("Failed") }
            items(failed, key = { "f${it.id}" }) { r ->
                ReelCard(r, d) {
                    TextButton(onClick = { Engine.setReel(r.id) { it.copy(status = "skipped", error = null) } }) { Text("Skip") }
                    OutlinedButton(onClick = { Engine.queue(r.id) }) { Text("Retry") }
                }
            }
        }

        item { SectionTitle("Recently posted") }
        item {
            Panel {
                if (posted.isEmpty()) Text("Nothing posted yet.", color = MaterialTheme.colorScheme.onSurfaceVariant)
                posted.take(10).forEach { r ->
                    Row(Modifier.fillMaxWidth().padding(vertical = 3.dp), horizontalArrangement = Arrangement.SpaceBetween) {
                        Text("@" + (d.profiles.firstOrNull { it.id == r.profileId }?.username ?: "?"))
                        Text(fmtTime(r.postedAt), color = MaterialTheme.colorScheme.onSurfaceVariant, style = MaterialTheme.typography.bodySmall)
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
                        "success" -> androidx.compose.ui.graphics.Color(0xFF3ECF8E)
                        "warn" -> Orange
                        else -> MaterialTheme.colorScheme.onSurfaceVariant
                    }
                    Text(
                        SimpleDateFormat("d MMM HH:mm", Locale.getDefault()).format(Date(l.at)) + " · " + l.message,
                        color = c,
                        style = MaterialTheme.typography.bodySmall,
                        modifier = Modifier.padding(vertical = 2.dp),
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
                        placeholder = { Text("Leave empty to use your caption templates") })
                    Text("Placeholders: {handle} {username} {name} {link}", style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant, modifier = Modifier.padding(top = 6.dp))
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

// ---------------------------------------------------------------- Profiles

@Composable
fun ProfilesScreen(toast: (String) -> Unit, onOpen: (Long) -> Unit) {
    val d = Store.data
    var single by rememberSaveable { mutableStateOf(false) }
    var link by rememberSaveable { mutableStateOf("") }
    var username by rememberSaveable { mutableStateOf("") }
    var note by rememberSaveable { mutableStateOf("") }
    var confirmed by rememberSaveable { mutableStateOf(false) }

    LazyColumn(contentPadding = PaddingValues(16.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
        item { Header("Profiles", "Mark a creator's whole profile, or just one reel or post they said yes to.") }
        item {
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                FilterChip(selected = !single, onClick = { single = false }, label = { Text("Whole profile") })
                FilterChip(selected = single, onClick = { single = true }, label = { Text("Single reel or post") })
            }
        }
        item {
            Panel {
                if (single) {
                    OutlinedTextField(link, { link = it }, Modifier.fillMaxWidth(), singleLine = true,
                        label = { Text("Reel or post link") }, placeholder = { Text("instagram.com/reel/… or /p/…") })
                    OutlinedTextField(username, { username = it }, Modifier.fillMaxWidth().padding(top = 8.dp), singleLine = true,
                        label = { Text("Creator's username") }, placeholder = { Text("@creator") })
                } else {
                    OutlinedTextField(username, { username = it }, Modifier.fillMaxWidth(), singleLine = true,
                        label = { Text("Username or profile link") }, placeholder = { Text("@creator") })
                }
                OutlinedTextField(note, { note = it }, Modifier.fillMaxWidth().padding(top = 8.dp), singleLine = true,
                    label = { Text("Permission note") }, placeholder = { Text("Said yes in DM, 26 Nov") })
                Row(verticalAlignment = Alignment.CenterVertically, modifier = Modifier.padding(top = 6.dp).clickable { confirmed = !confirmed }) {
                    Checkbox(confirmed, { confirmed = it })
                    Text(
                        if (single) "This creator has given me permission to repost this with credit"
                        else "This creator has given me permission to repost their reels with credit",
                        style = MaterialTheme.typography.bodySmall,
                    )
                }
                Button(
                    onClick = {
                        if (!confirmed) {
                            toast("Tick the box confirming you have this creator's permission.")
                            return@Button
                        }
                        if (single) {
                            try {
                                val (pid, _) = Engine.markItem(link, username, note.trim())
                                link = ""; username = ""; note = ""; confirmed = false
                                Jobs.run("Checking post", toast) {
                                    try { Engine.refreshProfile(pid) } catch (e: Exception) { }
                                    "Added to queue ✓"
                                }
                            } catch (e: Exception) {
                                toast(e.message ?: "Couldn't add that link.")
                            }
                        } else {
                            val u = Engine.normalizeUsername(username)
                            if (u.isBlank()) {
                                toast("Enter a username.")
                                return@Button
                            }
                            val existing = d.profiles.firstOrNull { it.username == u }
                            val id = Engine.addProfile(u, note.trim())
                            if (existing?.itemsOnly == true) Engine.updateProfile(id) { it.copy(itemsOnly = false) }
                            username = ""; note = ""; confirmed = false
                            Jobs.run("Fetching reels", toast) {
                                try {
                                    Engine.refreshProfile(id)
                                    "Marked @$u ✓"
                                } catch (e: Exception) {
                                    "Marked @$u, but couldn't fetch reels (${e.message}). You can paste reel links on their page."
                                }
                            }
                        }
                    },
                    modifier = Modifier.padding(top = 8.dp),
                ) { Text(if (single) "Add to queue" else "Mark profile") }
            }
        }
        item { SectionTitle("Marked (${d.profiles.size})") }
        if (d.profiles.isEmpty()) item { EmptyPanel("No profiles marked yet.") }
        items(d.profiles.sortedByDescending { it.addedAt }, key = { it.id }) { p ->
            val mine = d.reels.filter { it.profileId == p.id }
            Panel(Modifier.clickable { onOpen(p.id) }) {
                Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    Text("@${p.username}", fontWeight = FontWeight.SemiBold)
                    p.displayName?.let { Text(it, color = MaterialTheme.colorScheme.onSurfaceVariant, style = MaterialTheme.typography.bodySmall) }
                    if (!p.active) Pill("paused")
                    if (p.itemsOnly) Pill("selected posts")
                }
                Text(
                    listOfNotNull(
                        p.followers?.let { "%,d followers".format(it) },
                        "${mine.count { it.status == "found" }} ready",
                        "${mine.count { it.status == "queued" }} queued",
                        "${mine.count { it.status == "posted" }} posted",
                    ).joinToString(" · "),
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
                if (p.permissionNote.isNotBlank()) {
                    Text("✓ ${p.permissionNote}", style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                }
            }
        }
    }
}

@Composable
fun ProfileDetailScreen(pid: Long, onBack: () -> Unit, toast: (String) -> Unit) {
    val d = Store.data
    val p = d.profiles.firstOrNull { it.id == pid }
    if (p == null) {
        LaunchedEffect(Unit) { onBack() }
        return
    }
    var show by rememberSaveable { mutableStateOf("found") }
    var note by remember(pid) { mutableStateOf(p.permissionNote) }
    var url by remember { mutableStateOf("") }
    var confirmRemove by remember { mutableStateOf(false) }
    val reels = d.reels.filter { it.profileId == pid && it.status == show }.sortedByDescending { Engine.score(it) }

    LazyColumn(contentPadding = PaddingValues(16.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
        item {
            Row(verticalAlignment = Alignment.CenterVertically) {
                IconButton(onClick = onBack) { Icon(Icons.Filled.ArrowBack, "Back") }
                Header("@${p.username}", listOfNotNull(
                    p.followers?.let { "%,d followers".format(it) },
                    "refreshed ${fmtTime(p.lastRefreshed)}",
                ).joinToString(" · "))
            }
        }
        item {
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                Button(onClick = { Jobs.run("Refreshing", toast) { Engine.refreshProfile(pid); "Reels refreshed." } }) {
                    Icon(Icons.Filled.Refresh, null); Spacer(Modifier.width(6.dp)); Text("Refresh")
                }
                OutlinedButton(onClick = { Engine.updateProfile(pid) { it.copy(active = !it.active) } }) {
                    Text(if (p.active) "Pause" else "Resume")
                }
                TextButton(onClick = { confirmRemove = true }) { Text("Remove", color = MaterialTheme.colorScheme.error) }
            }
        }
        if (p.itemsOnly) {
            item {
                Panel {
                    Text(
                        "Only the reels and posts you marked are used for this creator. Auto-pick never chooses from their profile.",
                        style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                    OutlinedButton(
                        onClick = {
                            Engine.updateProfile(pid) { it.copy(itemsOnly = false) }
                            Jobs.run("Fetching reels", toast) { Engine.refreshProfile(pid); "Whole profile approved ✓" }
                        },
                        modifier = Modifier.padding(top = 8.dp),
                    ) { Text("They approved their whole profile") }
                }
            }
        }
        item {
            Panel {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    OutlinedTextField(note, { note = it }, Modifier.weight(1f), singleLine = true, label = { Text("Permission note") })
                    TextButton(onClick = { Engine.updateProfile(pid) { it.copy(permissionNote = note.trim()) }; toast("Note saved.") }) { Text("Save") }
                }
                Row(verticalAlignment = Alignment.CenterVertically, modifier = Modifier.padding(top = 8.dp)) {
                    OutlinedTextField(url, { url = it }, Modifier.weight(1f), singleLine = true,
                        label = { Text("Add a reel or post by link") }, placeholder = { Text("instagram.com/reel/… or /p/…") })
                    TextButton(onClick = {
                        try { Engine.addReelUrl(pid, url); url = ""; toast("Added — tap Queue to schedule it.") } catch (e: Exception) { toast(e.message ?: "Invalid link") }
                    }) { Text("Add") }
                }
            }
        }
        item {
            Row(horizontalArrangement = Arrangement.spacedBy(6.dp), modifier = Modifier.padding(top = 4.dp)) {
                listOf("found" to "Ready", "queued" to "Queued", "posted" to "Posted", "skipped" to "Skipped", "failed" to "Failed").forEach { (k, label) ->
                    FilterChip(selected = show == k, onClick = { show = k }, label = { Text(label) })
                }
            }
        }
        if (reels.isEmpty()) item { EmptyPanel("No reels here.") }
        items(reels, key = { it.id }) { r ->
            ReelCard(r, d) {
                when (r.status) {
                    "found", "failed" -> {
                        TextButton(onClick = { Engine.setReel(r.id) { it.copy(status = "skipped", queuePos = null) } }) { Text("Skip") }
                        Button(onClick = { Engine.queue(r.id); toast("Added to queue.") }) { Text("Queue") }
                    }
                    "queued" -> OutlinedButton(onClick = { Engine.setReel(r.id) { it.copy(status = "found", queuePos = null) } }) { Text("Unqueue") }
                    "skipped" -> OutlinedButton(onClick = { Engine.setReel(r.id) { it.copy(status = "found", error = null) } }) { Text("Restore") }
                }
            }
        }
    }

    if (confirmRemove) {
        AlertDialog(
            onDismissRequest = { confirmRemove = false },
            title = { Text("Remove @${p.username}?") },
            text = { Text("Their reels will be removed from ReelQueue too. Nothing on Instagram is affected.") },
            confirmButton = { Button(onClick = { confirmRemove = false; Engine.removeProfile(pid); onBack() }) { Text("Remove") } },
            dismissButton = { TextButton(onClick = { confirmRemove = false }) { Text("Cancel") } },
        )
    }
}

// ---------------------------------------------------------------- Captions

@Composable
fun CaptionsScreen(toast: (String) -> Unit) {
    val d = Store.data
    val s = d.settings
    var newText by rememberSaveable { mutableStateOf("") }
    val active = d.captions.filter { it.active }
    val nextId = if (active.isEmpty() || s.captionMode != "rotate") null else active[Math.floorMod(s.captionIndex, active.size)].id

    LazyColumn(contentPadding = PaddingValues(16.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
        item {
            Header("Captions", if (s.captionMode == "rotate") "Used one by one, in order." else "Picked at random.")
        }
        item {
            Text(
                "Placeholders: {handle} → @creator, {username}, {name}, {link}. If a caption doesn't mention the creator, “🎥 @creator” is added automatically.",
                style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }
        item {
            Panel {
                OutlinedTextField(newText, { newText = it }, Modifier.fillMaxWidth().heightIn(min = 110.dp),
                    label = { Text("New caption") }, placeholder = { Text("Obsessed with this one 😍\n\n🎥 by {handle}") })
                Button(
                    onClick = {
                        if (newText.isBlank()) return@Button
                        val t = newText.trim()
                        Store.update { it.copy(captions = it.captions + Caption(Store.newId(), t)) }
                        newText = ""
                        toast("Caption added.")
                    },
                    modifier = Modifier.padding(top = 8.dp),
                ) { Text("Add caption") }
            }
        }
        item { SectionTitle("Your captions (${d.captions.size})") }
        itemsIndexed(d.captions, key = { _, c -> c.id }) { i, c ->
            var text by remember(c.id, c.text) { mutableStateOf(c.text) }
            Panel {
                Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                    Pill("#${i + 1}")
                    if (c.id == nextId) Pill("used next", androidx.compose.ui.graphics.Color(0xFF3ECF8E))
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
    var token by remember { mutableStateOf(s.accessToken) }
    var userId by remember { mutableStateOf(s.igUserId) }
    var version by remember { mutableStateOf(s.apiVersion) }
    var hashtags by remember { mutableStateOf(s.hashtags) }
    var accounts by remember { mutableStateOf<List<InstagramApi.LinkedAccount>>(emptyList()) }
    val loggedIn = remember(Jobs.busy) { Cookies.loggedIn(ctx) }

    fun setS(change: (Settings) -> Settings) {
        Store.update { it.copy(settings = change(it.settings)) }
        PostScheduler.schedule(ctx, ExistingWorkPolicy.REPLACE)
    }

    fun saveConnection() = setS {
        it.copy(accessToken = token.trim(), igUserId = userId.trim(), apiVersion = version.trim().ifBlank { "v23.0" })
    }

    LazyColumn(contentPadding = PaddingValues(16.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
        item { Header("Settings", "Everything is stored only on this phone.") }

        item { SectionTitle("Instagram connection") }
        item {
            Panel {
                OutlinedTextField(token, { token = it }, Modifier.fillMaxWidth(), singleLine = true,
                    label = { Text("Long-lived access token") }, visualTransformation = PasswordVisualTransformation())
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp), modifier = Modifier.padding(top = 8.dp)) {
                    OutlinedTextField(userId, { userId = it }, Modifier.weight(1.6f), singleLine = true, label = { Text("Instagram user id") })
                    OutlinedTextField(version, { version = it }, Modifier.weight(1f), singleLine = true, label = { Text("API version") })
                }
                Text("Don't know your user id? Paste the token, leave the id empty, and tap Test — your linked accounts will appear.",
                    style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant, modifier = Modifier.padding(top = 6.dp))
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp), modifier = Modifier.padding(top = 8.dp)) {
                    Button(onClick = { saveConnection(); toast("Saved.") }) { Text("Save") }
                    OutlinedButton(onClick = {
                        saveConnection()
                        Jobs.run("Testing", toast) {
                            val cur = Store.data.settings
                            if (cur.igUserId.isBlank()) {
                                accounts = InstagramApi.findAccounts(cur)
                                if (accounts.isEmpty()) "Token works, but no Facebook Pages were found." else "Tap your page below to use it."
                            } else {
                                "Connected as @${InstagramApi.whoami(cur)} ✓"
                            }
                        }
                    }) { Text("Test connection") }
                }
                accounts.forEach { a ->
                    Row(
                        Modifier.fillMaxWidth().padding(top = 8.dp).clickable(enabled = a.igId != null) {
                            userId = a.igId ?: ""
                            saveConnection()
                            accounts = emptyList()
                            toast("Using @${a.igUsername}.")
                        },
                        horizontalArrangement = Arrangement.SpaceBetween,
                    ) {
                        Text(a.pageName + (a.igUsername?.let { " → @$it" } ?: ""))
                        Text(a.igId ?: "no Instagram linked", color = MaterialTheme.colorScheme.onSurfaceVariant, style = MaterialTheme.typography.bodySmall)
                    }
                }
            }
        }

        item { SectionTitle("Posting") }
        item {
            Panel {
                ToggleRow("Post automatically once a day", s.autopost) { on -> setS { it.copy(autopost = on) } }
                Row(Modifier.fillMaxWidth().padding(vertical = 6.dp), verticalAlignment = Alignment.CenterVertically) {
                    Text("Time", Modifier.weight(1f))
                    OutlinedButton(onClick = {
                        TimePickerDialog(ctx, { _, h, m -> setS { it.copy(postHour = h, postMinute = m) } }, s.postHour, s.postMinute, false).show()
                    }) { Text(PostScheduler.timeText(s)) }
                }
                Row(Modifier.fillMaxWidth().padding(vertical = 6.dp), verticalAlignment = Alignment.CenterVertically) {
                    Text("Caption order", Modifier.weight(1f))
                    FilterChip(selected = s.captionMode == "rotate", onClick = { setS { it.copy(captionMode = "rotate") } }, label = { Text("One by one") })
                    Spacer(Modifier.width(6.dp))
                    FilterChip(selected = s.captionMode == "random", onClick = { setS { it.copy(captionMode = "random") } }, label = { Text("Random") })
                }
                ToggleRow("When the queue is empty, pick the best unposted reel automatically", s.autoPick) { on -> setS { it.copy(autoPick = on) } }
                if (s.autoPick) {
                    ToggleRow("…and photo / carousel posts too", s.autoPickPosts) { on -> setS { it.copy(autoPickPosts = on) } }
                }
                ToggleRow("Send the creator a Collab invite", s.addCollaborator) { on -> setS { it.copy(addCollaborator = on) } }
                ToggleRow("Also show reels in the main feed grid", s.shareToFeed) { on -> setS { it.copy(shareToFeed = on) } }
                Row(verticalAlignment = Alignment.CenterVertically, modifier = Modifier.padding(top = 6.dp)) {
                    OutlinedTextField(hashtags, { hashtags = it }, Modifier.weight(1f), singleLine = true,
                        label = { Text("Hashtags on every post") }, placeholder = { Text("#shoutout #reels") })
                    TextButton(onClick = { setS { it.copy(hashtags = hashtags.trim()) }; toast("Saved.") }) { Text("Save") }
                }
            }
        }

        item { SectionTitle("Downloading") }
        item {
            Panel {
                Text(
                    if (loggedIn) "Download account connected ✓" else "Instagram needs a logged-in account to download reels. Use a spare account — not your shoutout page.",
                    style = MaterialTheme.typography.bodyMedium,
                    color = if (loggedIn) androidx.compose.ui.graphics.Color(0xFF3ECF8E) else MaterialTheme.colorScheme.onSurfaceVariant,
                )
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp), modifier = Modifier.padding(top = 8.dp)) {
                    Button(onClick = onLogin) { Text(if (loggedIn) "Log in again" else "Log in") }
                    if (loggedIn) TextButton(onClick = { Cookies.clear(ctx); toast("Logged out.") }) { Text("Log out") }
                }
                OutlinedButton(
                    onClick = { Jobs.run("Updating download engine", toast) { Downloader.updateEngine(ctx) } },
                    modifier = Modifier.padding(top = 8.dp),
                ) { Text("Update download engine") }
                Text("Run this if downloads start failing — Instagram changes often.",
                    style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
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

// ---------------------------------------------------------------- Download login

@SuppressLint("SetJavaScriptEnabled")
@Composable
fun LoginScreen(onDone: (String) -> Unit) {
    val ctx = LocalContext.current
    Column(Modifier.fillMaxSize().background(MaterialTheme.colorScheme.background).systemBarsPadding()) {
        Row(Modifier.fillMaxWidth().padding(12.dp), verticalAlignment = Alignment.CenterVertically) {
            Column(Modifier.weight(1f)) {
                Text("Log in with a spare account", fontWeight = FontWeight.SemiBold)
                Text("Then tap Done", style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
            }
            TextButton(onClick = { onDone("Cancelled.") }) { Text("Cancel") }
            Button(onClick = { onDone(Cookies.save(ctx)) }) { Text("Done") }
        }
        AndroidView(
            factory = { c ->
                WebView(c).apply {
                    settings.javaScriptEnabled = true
                    settings.domStorageEnabled = true
                    CookieManager.getInstance().setAcceptCookie(true)
                    CookieManager.getInstance().setAcceptThirdPartyCookies(this, true)
                    webViewClient = WebViewClient()
                    loadUrl("https://www.instagram.com/accounts/login/")
                }
            },
            modifier = Modifier.weight(1f).fillMaxWidth(),
        )
    }
}
