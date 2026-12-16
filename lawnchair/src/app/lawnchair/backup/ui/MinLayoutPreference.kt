/*
 * MIN-LAUNCHER: new file, not upstream. Settings UI for the agent-editable
 * JSON layout config (see MinLayoutConfig). Kept separate so upstream
 * merges touch only one call site in BackupAndRestorePreference.
 */
package app.lawnchair.backup.ui

import android.widget.Toast
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.runtime.Composable
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import app.lawnchair.backup.MinLayoutConfig
import app.lawnchair.ui.preferences.components.controls.ClickablePreference
import app.lawnchair.ui.preferences.components.layout.PreferenceGroup
import app.lawnchair.util.restartLauncher
import com.android.launcher3.R
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

@Composable
fun MinLayoutPreferenceGroup() {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()

    val importLauncher = rememberLauncherForActivityResult(
        ActivityResultContracts.OpenDocument(),
    ) { uri ->
        if (uri == null) return@rememberLauncherForActivityResult
        scope.launch {
            try {
                val result = withContext(Dispatchers.IO) {
                    MinLayoutConfig.import(context, uri)
                }
                var message = if (result.unresolved.isEmpty()) {
                    context.getString(R.string.min_import_success, result.imported)
                } else {
                    context.getString(
                        R.string.min_import_unresolved,
                        result.imported,
                        result.unresolved.joinToString(", "),
                    )
                }
                if (result.appliedSettings > 0) {
                    message += " " + context.getString(
                        R.string.min_import_settings, result.appliedSettings,
                    )
                }
                if (result.unknownSettings.isNotEmpty()) {
                    message += " " + context.getString(
                        R.string.min_import_unknown_settings,
                        result.unknownSettings.joinToString(", "),
                    )
                }
                Toast.makeText(context, message, Toast.LENGTH_LONG).show()
                restartLauncher(context)
            } catch (t: Throwable) {
                Toast.makeText(
                    context,
                    context.getString(R.string.min_import_error) + ": " + t.message,
                    Toast.LENGTH_LONG,
                ).show()
            }
        }
    }

    val exportLauncher = rememberLauncherForActivityResult(
        ActivityResultContracts.CreateDocument("application/json"),
    ) { uri ->
        if (uri == null) return@rememberLauncherForActivityResult
        scope.launch {
            try {
                withContext(Dispatchers.IO) { MinLayoutConfig.export(context, uri) }
                Toast.makeText(
                    context,
                    R.string.min_export_success,
                    Toast.LENGTH_SHORT,
                ).show()
            } catch (t: Throwable) {
                Toast.makeText(
                    context,
                    context.getString(R.string.min_export_error) + ": " + t.message,
                    Toast.LENGTH_LONG,
                ).show()
            }
        }
    }

    val appsLauncher = rememberLauncherForActivityResult(
        ActivityResultContracts.CreateDocument("application/json"),
    ) { uri ->
        if (uri == null) return@rememberLauncherForActivityResult
        scope.launch {
            try {
                val count = withContext(Dispatchers.IO) {
                    MinLayoutConfig.exportInstalledApps(context, uri)
                }
                Toast.makeText(
                    context,
                    context.getString(R.string.min_export_apps_success, count),
                    Toast.LENGTH_LONG,
                ).show()
            } catch (t: Throwable) {
                Toast.makeText(
                    context,
                    context.getString(R.string.min_export_error) + ": " + t.message,
                    Toast.LENGTH_LONG,
                ).show()
            }
        }
    }

    PreferenceGroup {
        ClickablePreference(
            label = stringResource(R.string.min_import_layout),
            subtitle = stringResource(R.string.min_import_layout_description),
            onClick = {
                importLauncher.launch(
                    arrayOf("application/json", "text/plain", "*/*"),
                )
            },
        )
        ClickablePreference(
            label = stringResource(R.string.min_export_layout),
            subtitle = stringResource(R.string.min_export_layout_description),
            onClick = { exportLauncher.launch("min-layout.json") },
        )
        ClickablePreference(
            label = stringResource(R.string.min_export_apps),
            subtitle = stringResource(R.string.min_export_apps_description),
            onClick = { appsLauncher.launch("min-installed-apps.json") },
        )
    }
}
