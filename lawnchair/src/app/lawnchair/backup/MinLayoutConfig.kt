/*
 * Min Launcher addition (fork of Lawnchair, Apache-2.0).
 * Agent-editable JSON layout config: import/export.
 *
 * Schema v1:
 * {
 *   "version": 1,
 *   "name": "João layout",
 *   "grid": {"columns": 5, "rows": 6, "showLabels": true, "iconScale": 1.0},
 *   "dock": [{"type": "app", "package": "com.whatsapp", "label": "WhatsApp"}],
 *   (export also writes "component": "pkg/activity" for exact round-trip)
 *   "pages": [{"items": [
 *     {"type": "app", "package": "...", "label": "...", "cellX": 0, "cellY": 0},
 *     {"type": "folder", "label": "Finance", "cellX": 0, "cellY": 1,
 *      "items": [{"package": "...", "label": "..."}]}
 *   ]}]
 * }
 * App resolution order: exact package, exact label (case-insensitive),
 * label-contains. Unresolved apps are still inserted with their guessed
 * package intent and reported back, never silently dropped.
 */
package app.lawnchair.backup

import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.content.pm.LauncherApps
import android.database.sqlite.SQLiteDatabase
import android.net.Uri
import android.os.Process
import app.lawnchair.DeviceProfileOverrides
import app.lawnchair.preferences.PreferenceManager
import com.android.launcher3.GridType
import com.android.launcher3.InvariantDeviceProfile
import com.android.launcher3.LauncherAppState
import com.android.launcher3.LauncherSettings.Favorites
import com.android.launcher3.model.DatabaseHelper
import com.android.launcher3.model.DeviceGridState
import com.android.launcher3.model.ModelDbController
import com.android.launcher3.pm.UserCache
import com.android.launcher3.provider.RestoreDbTask
import java.io.File
import org.json.JSONArray
import org.json.JSONObject

object MinLayoutConfig {

    data class ImportResult(val imported: Int, val unresolved: List<String>)

    private data class ResolvedApp(val component: ComponentName, val label: String)

    suspend fun import(context: Context, uri: Uri): ImportResult {
        val text = context.contentResolver.openInputStream(uri)?.bufferedReader()?.readText()
            ?: error("Could not read config file")
        val root = JSONObject(text)
        require(root.optInt("version", 1) == 1) { "Unsupported config version" }

        val grid = root.optJSONObject("grid") ?: JSONObject()
        val columns = grid.optInt("columns", 5).coerceIn(4, 8)
        val rows = grid.optInt("rows", 6).coerceIn(4, 10)
        val dock = root.optJSONArray("dock") ?: JSONArray()
        val hotseatCount = dock.length().coerceIn(1, 8)
        val pages = root.optJSONArray("pages") ?: JSONArray()

        val apps = installedApps(context)
        val unresolved = mutableListOf<String>()
        var imported = 0
        var nextId = 1

        val staged = File(context.cacheDir, "min_layout_workspace.db")
        staged.delete()
        val profileId = UserCache.INSTANCE.get(context)
            .getSerialNumberForUser(Process.myUserHandle())

        val db = SQLiteDatabase.openOrCreateDatabase(staged, null)
        db.use {
            it.version = DatabaseHelper.SCHEMA_VERSION
            Favorites.addTableToDb(it, profileId, false)
            it.beginTransaction()
            try {
                fun insert(
                    title: String,
                    intentUri: String?,
                    container: Int,
                    screen: Int,
                    cellX: Int,
                    cellY: Int,
                    itemType: Int,
                    rank: Int,
                ): Int {
                    val id = nextId++
                    it.execSQL(
                        """INSERT INTO favorites (
                            _id, title, intent, container, screen, cellX, cellY,
                            spanX, spanY, itemType, appWidgetId, icon,
                            appWidgetProvider, modified, restored, profileId,
                            rank, options, appWidgetSource
                        ) VALUES (?, ?, ?, ?, ?, ?, ?, 1, 1, ?, -1, NULL, NULL, ?, 0, ?, ?, 0, -1)""",
                        arrayOf<Any?>(
                            id, title, intentUri, container, screen, cellX, cellY,
                            itemType, System.currentTimeMillis(), profileId, rank,
                        ),
                    )
                    return id
                }

                fun appIntent(item: JSONObject): Pair<String, String> {
                    val label = item.optString("label")
                    val pkg = item.optString("package")
                    val component = item.optString("component")
                    val resolved = apps.firstOrNull {
                        it.component.flattenToString() == component ||
                            it.component.flattenToShortString() == component
                    } ?: resolve(apps, pkg, label)
                    if (resolved == null) {
                        unresolved += label.ifEmpty { pkg }
                        val guessPkg = pkg.ifEmpty { "unknown.minlauncher" }
                        val intent = Intent(Intent.ACTION_MAIN)
                            .addCategory(Intent.CATEGORY_LAUNCHER)
                            .setComponent(ComponentName(guessPkg, "$guessPkg.MainActivity"))
                            .addFlags(
                                Intent.FLAG_ACTIVITY_NEW_TASK or
                                    Intent.FLAG_ACTIVITY_RESET_TASK_IF_NEEDED,
                            )
                        return label to intent.toUri(0)
                    }
                    val intent = Intent(Intent.ACTION_MAIN)
                        .addCategory(Intent.CATEGORY_LAUNCHER)
                        .setComponent(resolved.component)
                        .addFlags(
                            Intent.FLAG_ACTIVITY_NEW_TASK or
                                Intent.FLAG_ACTIVITY_RESET_TASK_IF_NEEDED,
                        )
                    return label.ifEmpty { resolved.label } to intent.toUri(0)
                }

                // Dock / hotseat: screen = slot index.
                for (i in 0 until dock.length()) {
                    val item = dock.getJSONObject(i)
                    val (title, intentUri) = appIntent(item)
                    insert(
                        title, intentUri, Favorites.CONTAINER_HOTSEAT,
                        i, i, 0, Favorites.ITEM_TYPE_APPLICATION, i,
                    )
                    imported++
                }

                for (p in 0 until pages.length()) {
                    val items = pages.getJSONObject(p).optJSONArray("items") ?: JSONArray()
                    for (i in 0 until items.length()) {
                        val item = items.getJSONObject(i)
                        val cellX = item.optInt("cellX", i % columns).coerceIn(0, columns - 1)
                        val cellY = item.optInt("cellY", i / columns).coerceIn(0, rows - 1)
                        if (item.optString("type") == "folder") {
                            val folderId = insert(
                                item.optString("label", "Folder"), null,
                                Favorites.CONTAINER_DESKTOP, p, cellX, cellY,
                                Favorites.ITEM_TYPE_FOLDER, 0,
                            )
                            val children = item.optJSONArray("items") ?: JSONArray()
                            for (c in 0 until children.length()) {
                                val (title, intentUri) = appIntent(children.getJSONObject(c))
                                insert(
                                    title, intentUri, folderId, 0,
                                    c % columns, c / columns,
                                    Favorites.ITEM_TYPE_APPLICATION, c,
                                )
                                imported++
                            }
                        } else {
                            val (title, intentUri) = appIntent(item)
                            insert(
                                title, intentUri, Favorites.CONTAINER_DESKTOP,
                                p, cellX, cellY, Favorites.ITEM_TYPE_APPLICATION, 0,
                            )
                            imported++
                        }
                    }
                }
                it.setTransactionSuccessful()
            } finally {
                it.endTransaction()
            }
        }

        // Automatic backup of the previous layout DB before replacing it.
        runCatching {
            val currentDb = context.getDatabasePath(LauncherAppState.getIDP(context).dbFile)
            if (currentDb.exists()) {
                val backup = File(
                    context.filesDir,
                    "min-layout-backup-${System.currentTimeMillis()}.db",
                )
                currentDb.copyTo(backup, overwrite = true)
            }
        }

        val gridInfo = DeviceProfileOverrides.DBGridInfo(
            numHotseatColumns = hotseatCount,
            numRows = rows,
            numColumns = columns,
        )
        val gridState = DeviceGridState(
            columns,
            rows,
            hotseatCount,
            InvariantDeviceProfile.TYPE_PHONE,
            gridInfo.dbFile,
            GridType.GRID_TYPE_ANY,
        )
        gridState.writeToPrefs(context, true)
        gridState.writeToPrefs(context)
        InvariantDeviceProfile.INSTANCE.get(context).dbFile = gridInfo.dbFile

        val prefs = PreferenceManager.getInstance(context)
        prefs.sp.edit().apply {
            putInt(prefs.workspaceColumns.key, columns)
            putInt(prefs.workspaceRows.key, rows)
            putInt(prefs.hotseatColumns.key, hotseatCount)
        }.commit()

        val restoredDbFile = context.getDatabasePath(LawnchairBackup.RESTORED_DB_FILE_NAME)
        restoredDbFile.parentFile?.mkdirs()
        staged.copyTo(restoredDbFile, overwrite = true)
        RestoreDbTask.performRestore(context, ModelDbController(context))

        return ImportResult(imported, unresolved)
    }

    suspend fun export(context: Context, uri: Uri) {
        val dbFile = context.getDatabasePath(LauncherAppState.getIDP(context).dbFile)
        val prefs = PreferenceManager.getInstance(context)
        val root = JSONObject()
        root.put("version", 1)
        root.put("name", "Min Launcher layout")
        root.put(
            "grid",
            JSONObject()
                .put("columns", prefs.workspaceColumns.get())
                .put("rows", prefs.workspaceRows.get())
                .put("showLabels", true)
                .put("iconScale", 1.0),
        )

        val dock = JSONArray()
        val pagesMap = sortedMapOf<Int, JSONArray>()
        val folderChildren = mutableMapOf<Int, JSONArray>()
        val folders = mutableListOf<Triple<Int, Int, JSONObject>>()
        var skipped = 0

        if (dbFile.exists()) {
            val db = SQLiteDatabase.openDatabase(
                dbFile.absolutePath,
                null,
                SQLiteDatabase.OPEN_READONLY,
            )
            db.use {
                it.rawQuery(
                    "SELECT _id, title, intent, container, screen, cellX, cellY, itemType, rank " +
                        "FROM favorites ORDER BY container, screen, rank, cellY, cellX",
                    null,
                ).use { cursor ->
                    while (cursor.moveToNext()) {
                        val id = cursor.getInt(0)
                        val title = cursor.getString(1) ?: ""
                        val intentUri = cursor.getString(2)
                        val container = cursor.getInt(3)
                        val screen = cursor.getInt(4)
                        val cellX = cursor.getInt(5)
                        val cellY = cursor.getInt(6)
                        val itemType = cursor.getInt(7)
                        val comp = intentUri?.let { u ->
                            runCatching { Intent.parseUri(u, 0).component }.getOrNull()
                        }
                        val pkg = comp?.packageName ?: ""
                        val compStr = comp?.flattenToString() ?: ""
                        when {
                            container == Favorites.CONTAINER_HOTSEAT -> dock.put(
                                JSONObject().put("type", "app")
                                    .put("package", pkg).put("component", compStr).put("label", title),
                            )
                            container == Favorites.CONTAINER_DESKTOP &&
                                itemType == Favorites.ITEM_TYPE_FOLDER -> {
                                val folder = JSONObject().put("type", "folder")
                                    .put("label", title)
                                    .put("cellX", cellX).put("cellY", cellY)
                                folders += Triple(id, screen, folder)
                            }
                            container == Favorites.CONTAINER_DESKTOP &&
                                itemType == Favorites.ITEM_TYPE_APPLICATION -> {
                                val page = pagesMap.getOrPut(screen) { JSONArray() }
                                page.put(
                                    JSONObject().put("type", "app")
                                        .put("package", pkg).put("component", compStr)
                                        .put("label", title)
                                        .put("cellX", cellX).put("cellY", cellY),
                                )
                            }
                            container == Favorites.CONTAINER_DESKTOP -> skipped++
                            container >= 0 -> {
                                val children = folderChildren.getOrPut(container) { JSONArray() }
                                children.put(
                                    JSONObject().put("package", pkg).put("component", compStr).put("label", title),
                                )
                            }
                        }
                    }
                }
            }
        }
        folders.forEach { (id, screen, folder) ->
            folder.put("items", folderChildren[id] ?: JSONArray())
            pagesMap.getOrPut(screen) { JSONArray() }.put(folder)
        }
        root.put("dock", dock)
        val pages = JSONArray()
        val maxScreen = pagesMap.keys.maxOrNull() ?: 0
        for (screen in 0..maxScreen) {
            pages.put(JSONObject().put("items", pagesMap[screen] ?: JSONArray()))
        }
        root.put("pages", pages)
        if (skipped > 0) root.put("_skippedWidgetsOrShortcuts", skipped)

        context.contentResolver.openOutputStream(uri, "wt")?.use { out ->
            out.write(root.toString(2).toByteArray())
        } ?: error("Could not write config file")
    }

    private fun installedApps(context: Context): List<ResolvedApp> {
        val launcherApps = context.getSystemService(LauncherApps::class.java)
            ?: return emptyList()
        return launcherApps.getActivityList(null, Process.myUserHandle()).map {
            ResolvedApp(it.componentName, it.label.toString())
        }
    }

    private fun resolve(
        apps: List<ResolvedApp>,
        pkg: String,
        label: String,
    ): ResolvedApp? {
        if (pkg.isNotEmpty()) {
            apps.firstOrNull { it.component.packageName == pkg }?.let { return it }
        }
        if (label.isNotEmpty()) {
            apps.firstOrNull { it.label.equals(label, ignoreCase = true) }?.let { return it }
            apps.firstOrNull {
                it.label.contains(label, ignoreCase = true) ||
                    label.contains(it.label, ignoreCase = true)
            }?.let { return it }
        }
        return null
    }
}
