package lukulent.mindtoss.app

import android.content.Intent
import android.content.pm.ApplicationInfo
import android.net.Uri
import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.lifecycleScope
import androidx.lifecycle.viewmodel.compose.viewModel
import androidx.navigation.compose.NavHost
import androidx.navigation.compose.composable
import androidx.navigation.compose.rememberNavController
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import lukulent.mindtoss.app.data.SettingsRepository
import lukulent.mindtoss.app.data.ShareInbox
import lukulent.mindtoss.app.network.TitleFetcher
import lukulent.mindtoss.app.ui.licenses.LicensesScreen
import lukulent.mindtoss.app.ui.main.MainScreen
import lukulent.mindtoss.app.ui.main.MainViewModel
import lukulent.mindtoss.app.ui.settings.SettingsScreen
import lukulent.mindtoss.app.ui.theme.MindTossTheme
import lukulent.mindtoss.app.update.ReleaseInfo
import lukulent.mindtoss.app.update.fetchLatestRelease
import lukulent.mindtoss.app.update.isNewerVersion

class MainActivity : ComponentActivity() {

    private var returnToMain by mutableStateOf(false)

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        enableEdgeToEdge()

        handleShareIntent(intent)

        val previewSuccess = intent.getBooleanExtra("preview_success", false) &&
            (applicationInfo.flags and ApplicationInfo.FLAG_DEBUGGABLE) != 0

        @Suppress("DEPRECATION")
        val currentVersion = packageManager.getPackageInfo(packageName, 0).versionName ?: "0"

        setContent {
            val settingsRepo = remember { SettingsRepository(applicationContext) }
            val theme by settingsRepo.theme.collectAsStateWithLifecycle(initialValue = "system")
            val navController = rememberNavController()
            var updateInfo by remember { mutableStateOf<ReleaseInfo?>(null) }

            LaunchedEffect(Unit) {
                val release = fetchLatestRelease()
                if (release != null && isNewerVersion(release.tagName, currentVersion)) {
                    updateInfo = release
                }
            }

            MindTossTheme(themeMode = theme) {
                NavHost(navController = navController, startDestination = "main") {
                    composable("main") {
                        val viewModel: MainViewModel = viewModel()
                        MainScreen(
                            onNavigateToSettings = { navController.navigate("settings") },
                            onCloseApp = { finishAndRemoveTask() },
                            viewModel = viewModel,
                            previewSuccessOverlay = previewSuccess,
                        )
                    }
                    composable("settings") {
                        SettingsScreen(
                            onBack = { navController.popBackStack() },
                            onEditEntry = { navController.popBackStack() },
                            onNavigateToLicenses = { navController.navigate("licenses") },
                        )
                    }
                    composable("licenses") {
                        LicensesScreen(onBack = { navController.popBackStack() })
                    }
                }

                LaunchedEffect(returnToMain) {
                    if (returnToMain) {
                        navController.popBackStack("main", inclusive = false)
                        returnToMain = false
                    }
                }

                updateInfo?.let { release ->
                    AlertDialog(
                        onDismissRequest = { updateInfo = null },
                        title = { Text("Update verfügbar") },
                        text = {
                            Text("Version ${release.tagName} ist verfügbar. Jetzt herunterladen?")
                        },
                        confirmButton = {
                            TextButton(
                                onClick = {
                                    startActivity(
                                        Intent(Intent.ACTION_VIEW, Uri.parse(release.downloadUrl)),
                                    )
                                    updateInfo = null
                                },
                            ) {
                                Text("Herunterladen")
                            }
                        },
                        dismissButton = {
                            TextButton(onClick = { updateInfo = null }) {
                                Text("Später")
                            }
                        },
                    )
                }
            }
        }
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        handleShareIntent(intent)
    }

    private fun handleShareIntent(intent: Intent?) {
        if (intent?.action != Intent.ACTION_SEND || intent.type != "text/plain") return
        val sharedText = intent.getStringExtra(Intent.EXTRA_TEXT) ?: return
        val sharedSubject = intent.getStringExtra(Intent.EXTRA_SUBJECT)

        returnToMain = true
        val settingsRepo = SettingsRepository(applicationContext)
        lifecycleScope.launch {
            val shouldFetchTitle = settingsRepo.fetchTitle.first()
            val processedText = if (shouldFetchTitle) {
                processSharedText(sharedText, sharedSubject)
            } else {
                sharedText
            }
            // ViewModel merges into the live draft (and persists). Survives until drained.
            ShareInbox.offer(processedText)
        }
    }

    private suspend fun processSharedText(text: String, subject: String?): String {
        val urlRegex = Regex("https?://\\S+")
        val lines = text.lines()

        // Single line that is just a URL
        if (lines.size == 1 && urlRegex.matches(text.trim())) {
            val url = TitleFetcher.sanitizeUrl(text.trim())
            // Prefer EXTRA_SUBJECT if available, otherwise fetch title
            val title = subject?.takeIf { it.isNotBlank() } ?: TitleFetcher.fetchTitle(url)
            return if (title != null) "$title\n$url" else url
        }

        // Multi-line: first line = subject (don't fetch), rest = body (fetch titles)
        if (lines.size > 1) {
            val subject = lines.first()
            val body = lines.drop(1).joinToString("\n")
            val processedBody = insertTitlesForUrls(body, urlRegex)
            return "$subject\n$processedBody"
        }

        // Single line with URL inside other text
        return insertTitlesForUrls(text, urlRegex)
    }

    private suspend fun insertTitlesForUrls(text: String, urlRegex: Regex): String {
        val matches = urlRegex.findAll(text).toList()
        if (matches.isEmpty()) return text

        var result = text
        for (match in matches.reversed()) {
            val url = TitleFetcher.sanitizeUrl(match.value)
            val title = TitleFetcher.fetchTitle(url)
            if (title != null) {
                result = result.substring(0, match.range.first) +
                    "$title\n$url" +
                    result.substring(match.range.last + 1)
            }
        }
        return result
    }
}
