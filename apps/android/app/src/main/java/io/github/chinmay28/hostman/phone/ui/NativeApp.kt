package io.github.chinmay28.hostman.phone.ui

import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyListScope
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.automirrored.filled.List
import androidx.compose.material.icons.filled.Add
import androidx.compose.material.icons.filled.Home
import androidx.compose.material.icons.filled.MoreVert
import androidx.compose.material.icons.filled.Settings
import androidx.compose.material.icons.filled.Share
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FloatingActionButton
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.NavigationBar
import androidx.compose.material3.NavigationBarItem
import androidx.compose.material3.NavigationBarItemDefaults
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Text
import androidx.compose.material3.TopAppBar
import androidx.compose.material3.TopAppBarDefaults
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.navigation.NavHostController
import androidx.navigation.NavType
import androidx.navigation.compose.NavHost
import androidx.navigation.compose.composable
import androidx.navigation.compose.currentBackStackEntryAsState
import androidx.navigation.compose.rememberNavController
import androidx.navigation.navArgument
import io.github.chinmay28.hostman.BuildConfig
import io.github.chinmay28.hostman.R

/** What the native shell needs from its activity: the bits that are Android, not Compose. */
interface Shell {
    val where: String
    val switchLabel: String
    fun switchMode()
    fun devFlash()
    fun runDeployment(id: Long)
    fun cancelDeployment(id: Long)
    fun openUrl(url: String)

    /** The thin client's address, kept while on the phone; the default server to move data to and from. */
    val serverAddress: String

    /** Asks where to save [text] as [name] (the system's file picker), and saves it. */
    fun saveFile(name: String, text: String)

    /** Asks for a file and hands its text to [onText]. */
    fun openFile(onText: (String) -> Unit)
}

private data class Tab(val route: String, val label: String, val icon: androidx.compose.ui.graphics.vector.ImageVector, val fab: String?)

private val tabs = listOf(
    Tab("overview", "Overview", Icons.Filled.Home, null),
    Tab("hosts", "Hosts", Icons.AutoMirrored.Filled.List, "hosts/new"),
    Tab("apps", "Apps", Icons.Filled.Share, "apps/new"),
    Tab("settings", "Settings", Icons.Filled.Settings, null),
)

/**
 * HostMan on this phone: the web client's information architecture — four
 * tabs, Overview, Hosts, Apps and Settings, with a floating add button on
 * Hosts and Apps and pushed screens with a way back — in Compose.
 */
@Composable
fun NativeApp(model: PhoneModel, shell: Shell, startDeployment: Long) {
    val nav = rememberNavController()
    LaunchedEffect(Unit) { model.monitor() }
    LaunchedEffect(startDeployment) { if (startDeployment > 0) nav.navigate("deployment/$startDeployment") }
    val entry by nav.currentBackStackEntryAsState()
    val route = entry?.destination?.route
    val tab = tabs.firstOrNull { it.route == route }

    Scaffold(
        containerColor = LocalHm.current.bg,
        topBar = { if (tab != null) TabHeader(shell) },
        bottomBar = {
            NavigationBar(containerColor = LocalHm.current.surface) {
                for (t in tabs) {
                    NavigationBarItem(
                        selected = route == t.route || (tab == null && route?.startsWith(t.route.removeSuffix("s")) == true && t.route != "overview"),
                        onClick = {
                            nav.navigate(t.route) {
                                popUpTo("overview") { saveState = true }
                                launchSingleTop = true
                                restoreState = true
                            }
                        },
                        icon = { Icon(t.icon, contentDescription = null) },
                        label = { Text(t.label) },
                        colors = NavigationBarItemDefaults.colors(indicatorColor = LocalHm.current.accentSoft),
                    )
                }
            }
        },
        floatingActionButton = {
            tab?.fab?.let { to ->
                FloatingActionButton(onClick = { nav.navigate(to) }, shape = CircleShape, containerColor = LocalHm.current.accent) {
                    Icon(Icons.Filled.Add, contentDescription = if (to == "hosts/new") "Add a host" else "Add an app")
                }
            }
        },
    ) { pad ->
        NavHost(nav, startDestination = "overview", modifier = Modifier.padding(pad)) {
            composable("overview") { OverviewScreen(model, nav, shell) }
            composable("hosts") { HostsScreen(model, nav) }
            composable("hosts/new") { HostFormScreen(model, nav, null) }
            composable("host/{id}", listOf(navArgument("id") { type = NavType.LongType })) { HostDetailScreen(model, nav, it.arguments!!.getLong("id")) }
            composable("host/{id}/edit", listOf(navArgument("id") { type = NavType.LongType })) { HostFormScreen(model, nav, it.arguments!!.getLong("id")) }
            composable("host/{id}/services", listOf(navArgument("id") { type = NavType.LongType })) { ServicesScreen(model, nav, it.arguments!!.getLong("id")) }
            composable(
                "host/{id}/service?name={name}",
                listOf(navArgument("id") { type = NavType.LongType }, navArgument("name") { type = NavType.StringType }),
            ) { ServiceScreen(model, nav, it.arguments!!.getLong("id"), it.arguments!!.getString("name").orEmpty()) }
            composable("apps") { AppsScreen(model, nav, shell) }
            composable("apps/new") { AppFormScreen(model, nav, null) }
            composable("app/{id}", listOf(navArgument("id") { type = NavType.LongType })) { AppDetailScreen(model, nav, shell, it.arguments!!.getLong("id")) }
            composable("app/{id}/edit", listOf(navArgument("id") { type = NavType.LongType })) { AppFormScreen(model, nav, it.arguments!!.getLong("id")) }
            composable(
                "app/{id}/deploy?host={host}",
                listOf(navArgument("id") { type = NavType.LongType }, navArgument("host") { type = NavType.LongType; defaultValue = 0L }),
            ) { DeployScreen(model, nav, shell, it.arguments!!.getLong("id"), it.arguments!!.getLong("host")) }
            composable("deployment/{id}", listOf(navArgument("id") { type = NavType.LongType })) { DeploymentScreen(model, nav, shell, it.arguments!!.getLong("id")) }
            composable("settings") { SettingsScreen(model, shell) }
        }
    }
}

/**
 * The tabs' shared header, as the web's: the mark, the name over the
 * version, and — native only — where HostMan is running, which is also the
 * switch, since that is the one thing the native shell adds to the page.
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun TabHeader(shell: Shell) {
    val c = LocalHm.current
    var menu by remember { mutableStateOf(false) }
    TopAppBar(
        colors = TopAppBarDefaults.topAppBarColors(containerColor = c.bg),
        title = {
            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                Image(painterResource(R.drawable.hostman_logo), null, Modifier.size(30.dp).clip(RoundedCornerShape(8.dp)))
                Column(Modifier.weight(1f)) {
                    Text("HostMan", fontFamily = Mono, fontWeight = FontWeight.Bold, fontSize = 19.sp)
                    Text(BuildConfig.VERSION_NAME, fontFamily = Mono, fontSize = 11.sp, color = c.textDim)
                }
                ModeChip(shell.where) { menu = true }
            }
        },
        actions = {
            Box {
                IconButton(onClick = { menu = true }) { Icon(Icons.Filled.MoreVert, contentDescription = "More") }
                DropdownMenu(expanded = menu, onDismissRequest = { menu = false }) {
                    DropdownMenuItem(text = { Text(shell.switchLabel) }, onClick = { menu = false; shell.switchMode() })
                }
            }
            Image(
                painterResource(R.drawable.dev_badge), contentDescription = "Show the developer badge",
                modifier = Modifier.padding(end = 12.dp).size(30.dp).clip(CircleShape).background(c.text).clickable { shell.devFlash() },
            )
        },
    )
}

/** "On this phone", always on screen: where HostMan is, and a tap away from the switch. */
@Composable
fun ModeChip(where: String, onClick: () -> Unit) {
    val c = LocalHm.current
    Row(
        Modifier.clip(RoundedCornerShape(999.dp)).background(c.accentSoft).clickable(onClick = onClick).padding(horizontal = 10.dp, vertical = 4.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(6.dp),
    ) {
        Dot(c.accent)
        Text(where, color = c.accent, fontSize = 12.sp, fontWeight = FontWeight.SemiBold, maxLines = 1, overflow = TextOverflow.Ellipsis)
    }
}

/** A pushed screen: its own header with the way back, what it is, and its action. */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun Page(title: String, nav: NavHostController, action: (@Composable () -> Unit)? = null, content: LazyListScope.() -> Unit) {
    Column(Modifier.fillMaxSize()) {
        TopAppBar(
            colors = TopAppBarDefaults.topAppBarColors(containerColor = LocalHm.current.bg),
            navigationIcon = { IconButton(onClick = { nav.popBackStack() }) { Icon(Icons.AutoMirrored.Filled.ArrowBack, contentDescription = "Back") } },
            title = { Text(title, maxLines = 1, overflow = TextOverflow.Ellipsis) },
            actions = { action?.invoke() },
        )
        LazyColumn(contentPadding = PaddingValues(horizontal = 16.dp, vertical = 8.dp), content = content)
    }
}

/** A tab's body: content only, under the shared header. */
@Composable
fun TabPage(content: LazyListScope.() -> Unit) {
    LazyColumn(Modifier.fillMaxSize(), contentPadding = PaddingValues(start = 16.dp, end = 16.dp, top = 8.dp, bottom = 88.dp), content = content)
}

