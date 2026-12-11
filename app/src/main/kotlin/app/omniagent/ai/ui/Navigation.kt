package app.omniagent.ai.ui

import android.net.Uri
import androidx.compose.foundation.layout.padding
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Folder
import androidx.compose.material.icons.filled.Home
import androidx.compose.material.icons.filled.Link
import androidx.compose.material.icons.filled.Settings
import androidx.compose.material3.Icon
import androidx.compose.material3.NavigationBar
import androidx.compose.material3.NavigationBarItem
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.navigation.NavGraph.Companion.findStartDestination
import androidx.navigation.NavHostController
import androidx.navigation.NavType
import androidx.navigation.compose.NavHost
import androidx.navigation.compose.composable
import androidx.navigation.compose.currentBackStackEntryAsState
import androidx.navigation.compose.rememberNavController
import androidx.navigation.navArgument
import app.omniagent.ai.ui.screens.AboutScreen
import app.omniagent.ai.ui.screens.ActivityScreen
import app.omniagent.ai.ui.screens.ChatScreen
import app.omniagent.ai.ui.screens.ConnectorsScreen
import app.omniagent.ai.ui.screens.EditorScreen
import app.omniagent.ai.ui.screens.HistoryScreen
import app.omniagent.ai.ui.screens.HomeScreen
import app.omniagent.ai.ui.screens.PermissionsScreen
import app.omniagent.ai.ui.screens.PrivacyScreen
import app.omniagent.ai.ui.screens.ProjectScreen
import app.omniagent.ai.ui.screens.ProjectsScreen
import app.omniagent.ai.ui.screens.ProviderEditScreen
import app.omniagent.ai.ui.screens.ProviderModelsScreen
import app.omniagent.ai.ui.screens.CouncilHomeScreen
import app.omniagent.ai.ui.screens.CouncilTaskScreen
import app.omniagent.ai.ui.screens.GroupEditorScreen
import app.omniagent.ai.ui.screens.ProvidersScreen
import app.omniagent.ai.ui.screens.SettingsScreen
import app.omniagent.ai.ui.screens.UsageScreen

private object Route {
    const val HOME = "home"; const val PROJECTS = "projects"; const val CONNECTORS = "connectors"; const val SETTINGS = "settings"
    const val CHAT = "chat/{id}"; const val PROVIDERS = "providers"; const val PROVIDER_EDIT = "provider_edit/{id}"
    const val MODELS = "provider_models/{id}"; const val PROJECT = "project/{id}"
    const val EDITOR = "editor/{id}?path={path}"; const val HISTORY = "history/{id}?path={path}"
    const val ACTIVITY = "activity"; const val USAGE = "usage"; const val PERMISSIONS = "permissions"
    const val PRIVACY = "privacy"; const val ABOUT = "about"
    const val COUNCIL = "council"; const val COUNCIL_GROUP = "council_group/{id}"; const val COUNCIL_TASK = "council_task/{id}"
}

private data class Tab(val route: String, val label: String, val icon: ImageVector)
private val tabs = listOf(
    Tab(Route.HOME, "Home", Icons.Filled.Home), Tab(Route.PROJECTS, "Projects", Icons.Filled.Folder),
    Tab(Route.CONNECTORS, "Connectors", Icons.Filled.Link), Tab(Route.SETTINGS, "Settings", Icons.Filled.Settings),
)

private fun NavHostController.goTab(route: String) = navigate(route) {
    popUpTo(graph.findStartDestination().id) { saveState = true }
    launchSingleTop = true; restoreState = true
}

@Composable
fun AppNav() {
    val nav = rememberNavController()
    val entry by nav.currentBackStackEntryAsState()
    val route = entry?.destination?.route
    val showBar = tabs.any { it.route == route }
    val idArg = listOf(navArgument("id") { type = NavType.StringType })
    val idPath = idArg + navArgument("path") { type = NavType.StringType; defaultValue = "" }
    fun chat(id: String) = nav.navigate("chat/${Uri.encode(id)}")
    fun project(id: String) = nav.navigate("project/${Uri.encode(id)}")
    fun editor(pid: String, path: String = "") = nav.navigate("editor/${Uri.encode(pid)}?path=${Uri.encode(path)}")
    fun history(pid: String, path: String) = nav.navigate("history/${Uri.encode(pid)}?path=${Uri.encode(path)}")
    val back: () -> Unit = { nav.popBackStack() }

    Scaffold(bottomBar = {
        if (showBar) NavigationBar {
            tabs.forEach { t -> NavigationBarItem(selected = route == t.route, onClick = { nav.goTab(t.route) }, icon = { Icon(t.icon, null) }, label = { Text(t.label) }) }
        }
    }) { pad ->
        NavHost(nav, startDestination = Route.HOME, modifier = Modifier.padding(pad)) {
            composable(Route.HOME) { HomeScreen(::chat, { nav.navigate(Route.PROVIDERS) }, ::project, { nav.goTab(Route.PROJECTS) }, { nav.navigate(Route.COUNCIL) }) }
            composable(Route.PROJECTS) { ProjectsScreen(::project) }
            composable(Route.CONNECTORS) { ConnectorsScreen(null) }
            composable(Route.SETTINGS) {
                SettingsScreen({ nav.navigate(Route.PROVIDERS) }, { nav.navigate(Route.PERMISSIONS) }, { nav.navigate(Route.USAGE) }, { nav.navigate(Route.ACTIVITY) }, { nav.navigate(Route.PRIVACY) }, { nav.navigate(Route.ABOUT) }, { nav.navigate(Route.COUNCIL) })
            }
            composable(Route.CHAT, idArg) { ChatScreen(it.arguments!!.getString("id")!!, back, { nav.navigate(Route.PROVIDERS) }, ::project) }
            composable(Route.PROVIDERS) {
                ProvidersScreen(back, { nav.navigate("provider_edit/new") }, { nav.navigate("provider_edit/${Uri.encode(it)}") }, { nav.navigate("provider_models/${Uri.encode(it)}") })
            }
            composable(Route.PROVIDER_EDIT, idArg) {
                val id = it.arguments!!.getString("id")!!
                ProviderEditScreen(id.takeIf { v -> v != "new" }, back) { saved -> nav.popBackStack(); nav.navigate("provider_models/${Uri.encode(saved)}") }
            }
            composable(Route.MODELS, idArg) { ProviderModelsScreen(it.arguments!!.getString("id")!!, back) }
            composable(Route.PROJECT, idArg) {
                val pid = it.arguments!!.getString("id")!!
                ProjectScreen(pid, back, ::chat, { p -> editor(pid, p) }, { p -> history(pid, p) }, { nav.goTab(Route.CONNECTORS) }, { nav.navigate(Route.ACTIVITY) })
            }
            composable(Route.EDITOR, idPath) {
                val pid = it.arguments!!.getString("id")!!
                EditorScreen(pid, it.arguments!!.getString("path").orEmpty(), back, { p -> history(pid, p) }, ::chat)
            }
            composable(Route.HISTORY, idPath) { HistoryScreen(it.arguments!!.getString("id")!!, it.arguments!!.getString("path").orEmpty(), back) }
            composable(Route.ACTIVITY) { ActivityScreen(back) }
            composable(Route.USAGE) { UsageScreen(back) }
            composable(Route.PERMISSIONS) { PermissionsScreen(back) }
            composable(Route.PRIVACY) { PrivacyScreen(back) }
            composable(Route.ABOUT) { AboutScreen(back) }
            composable(Route.COUNCIL) { CouncilHomeScreen(back, { id -> nav.navigate("council_group/${Uri.encode(id)}") }, { id -> nav.navigate("council_task/${Uri.encode(id)}") }) }
            composable(Route.COUNCIL_GROUP, idArg) { GroupEditorScreen(it.arguments!!.getString("id")!!, back, { id -> nav.navigate("council_task/${Uri.encode(id)}") }, { nav.navigate(Route.PROVIDERS) }) }
            composable(Route.COUNCIL_TASK, idArg) { CouncilTaskScreen(it.arguments!!.getString("id")!!, back) { id -> nav.navigate("council_task/${Uri.encode(id)}") } }
        }
    }
}
