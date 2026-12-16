package app.lawnchair.ui.preferences.destinations

import android.widget.Toast
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.runtime.Composable
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import app.lawnchair.backup.MinLayoutConfig
import app.lawnchair.backup.ui.restoreBackupOpener
import app.lawnchair.backup.ui.restoreNovaBackupOpener
import app.lawnchair.ui.preferences.LocalIsExpandedScreen
import app.lawnchair.ui.preferences.components.NavigationActionPreference
import app.lawnchair.ui.preferences.components.controls.ClickablePreference
import app.lawnchair.ui.preferences.components.layout.PreferenceGroup
import app.lawnchair.ui.preferences.components.layout.PreferenceLayout
import app.lawnchair.ui.preferences.navigation.CreateBackup
import app.lawnchair.util.restartLauncher
import com.android.launcher3.R
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

@Composable
fun BackupAndRestorePreference(
    modifier: Modifier = Modifier,
) {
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
                val message = if (result.unresolved.isEmpty()) {
                    context.getString(R.string.min_import_success, result.imported)
                } else {
                    context.getString(
                        R.string.min_import_unresolved,
                        result.imported,
                        result.unresolved.joinToString(", "),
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

    PreferenceLayout(
        label = stringResource(R.string.backup_and_restore_label),
        backArrowVisible = !LocalIsExpandedScreen.current,
        modifier = modifier,
    ) {
        PreferenceGroup {
            NavigationActionPreference(
                label = stringResource(R.string.create_backup),
                subtitle = stringResource(R.string.create_backup_description),
                destination = CreateBackup,
            )
            ClickablePreference(
                label = stringResource(R.string.restore_backup),
                subtitle = stringResource(R.string.restore_backup_description),
                onClick = restoreBackupOpener(),
            )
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
        }
        PreferenceGroup {
            ClickablePreference(
                label = stringResource(R.string.restore_nova_backup),
                subtitle = stringResource(R.string.restore_nova_backup_description),
                onClick = restoreNovaBackupOpener(),
            )
        }
    }
}
