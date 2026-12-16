/*
 * Min Launcher addition (fork of Lawnchair, Apache-2.0).
 * Agent-editable JSON layout config: import/export.
 *
 * Schema v2 (v1 still accepted):
 * {
 *   "version": 2,
 *   "name": "João layout",
 *   "grid": {"columns": 7, "rows": 9, "showLabels": true, "iconScale": 0.85},
 *   "settings": {
 *     // friendly aliases (see SETTING_ALIASES) plus raw maps for EVERY
 *     // Lawnchair definition: "datastore": {rawKey: value},
 *     // "sharedPrefs": {rawKey: value}. Unknown/blocked keys are
 *     // reported on import, never silently dropped. Export writes all
 *     // currently-set known keys, so export->edit->import round-trips
 *     // the whole launcher configuration.
 *   },
 *   "dock": [{"type": "app", "package": "com.whatsapp", "label": "WhatsApp"}],
 *   (export also writes "component": "pkg/activity" for exact round-trip)
 *   "pages": [{"items": [
 *     {"type": "app", "package": "...", "label": "...", "cellX": 0, "cellY": 0},
 *     {"type": "widget", "package": "com.google.android.calendar",
 *      "labelContains": "schedule", "providerContains": "calendar",
 *      "cellX": 0, "cellY": 0, "spanX": 7, "spanY": 2},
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
import android.appwidget.AppWidgetManager
import android.content.pm.LauncherApps
import android.database.sqlite.SQLiteDatabase
import android.net.Uri
import android.os.Process
import app.lawnchair.DeviceProfileOverrides
import app.lawnchair.preferences.PreferenceManager
import app.lawnchair.preferences2.PreferenceManager2
import androidx.datastore.preferences.core.booleanPreferencesKey
import androidx.datastore.preferences.core.edit
import androidx.datastore.preferences.core.floatPreferencesKey
import androidx.datastore.preferences.core.intPreferencesKey
import androidx.datastore.preferences.core.stringPreferencesKey
import androidx.datastore.preferences.core.stringSetPreferencesKey
import kotlinx.coroutines.flow.first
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

    data class ImportResult(
        val imported: Int,
        val unresolved: List<String>,
        val appliedSettings: Int = 0,
        val unknownSettings: List<String> = emptyList(),
    )

    private data class ResolvedApp(val component: ComponentName, val label: String)

    suspend fun import(context: Context, uri: Uri): ImportResult {
        val text = context.contentResolver.openInputStream(uri)?.bufferedReader()?.readText()
            ?: error("Could not read config file")
        val root = JSONObject(text)
        require(root.optInt("version", 1) in 1..2) { "Unsupported config version" }

        val grid = root.optJSONObject("grid") ?: JSONObject()
        val columns = grid.optInt("columns", 7).coerceIn(4, 10)
        val rows = grid.optInt("rows", 9).coerceIn(4, 12)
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
                    spanX: Int = 1,
                    spanY: Int = 1,
                    appWidgetProvider: String? = null,
                ): Int {
                    val id = nextId++
                    it.execSQL(
                        """INSERT INTO favorites (
                            _id, title, intent, container, screen, cellX, cellY,
                            spanX, spanY, itemType, appWidgetId, icon,
                            appWidgetProvider, modified, restored, profileId,
                            rank, options, appWidgetSource
                        ) VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?, ?, -1, NULL, ?, ?, 0, ?, ?, 0, -1)""",
                        arrayOf<Any?>(
                            id, title, intentUri, container, screen, cellX, cellY,
                            spanX, spanY, itemType, appWidgetProvider,
                            System.currentTimeMillis(), profileId, rank,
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
                        if (item.optString("type") == "widget") {
                            // MIN-LAUNCHER: restored-widget row (Nova pattern);
                            // RestoreDbTask flags it, tap binds/configures.
                            val provider = resolveWidget(context, item)
                            if (provider == null) {
                                unresolved += "widget:" + item.optString("label", item.optString("package"))
                            } else {
                                insert(
                                    item.optString("label", provider.second), null,
                                    Favorites.CONTAINER_DESKTOP, p, cellX, cellY,
                                    Favorites.ITEM_TYPE_APPWIDGET, 0,
                                    item.optInt("spanX", 2).coerceIn(1, columns),
                                    item.optInt("spanY", 2).coerceIn(1, rows),
                                    provider.first,
                                )
                                imported++
                            }
                        } else if (item.optString("type") == "folder") {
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

        // MIN-LAUNCHER v2: grid iconScale/showLabels + full settings map.
        val settings = root.optJSONObject("settings") ?: JSONObject()
        if (grid.has("iconScale") && !settings.has("homeIconSizeFactor")) {
            settings.put("homeIconSizeFactor", grid.optDouble("iconScale", 1.0))
        }
        if (grid.has("showLabels") && !settings.has("showIconLabels")) {
            settings.put("showIconLabels", grid.optBoolean("showLabels", true))
        }
        val (applied, unknown) = applySettings(context, settings)
        return ImportResult(imported, unresolved, applied, unknown)
    }

    suspend fun export(context: Context, uri: Uri) {
        val dbFile = context.getDatabasePath(LauncherAppState.getIDP(context).dbFile)
        val prefs = PreferenceManager.getInstance(context)
        val root = JSONObject()
        root.put("version", 2)
        root.put("name", "Min Launcher layout")
        root.put(
            "grid",
            JSONObject()
                .put("columns", prefs.workspaceColumns.get())
                .put("rows", prefs.workspaceRows.get())
                .put("showLabels", true)
                .put("iconScale", 1.0), // overwritten below from settings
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
                    "SELECT _id, title, intent, container, screen, cellX, cellY, itemType, rank, spanX, spanY, appWidgetProvider " +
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
                            container == Favorites.CONTAINER_DESKTOP &&
                                itemType == Favorites.ITEM_TYPE_APPWIDGET -> {
                                val page = pagesMap.getOrPut(screen) { JSONArray() }
                                page.put(
                                    JSONObject().put("type", "widget")
                                        .put("package", (cursor.getString(11) ?: "").substringBefore('/'))
                                        .put("provider", cursor.getString(11) ?: "")
                                        .put("label", title)
                                        .put("cellX", cellX).put("cellY", cellY)
                                        .put("spanX", cursor.getInt(9)).put("spanY", cursor.getInt(10)),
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
        val settingsExport = exportSettings(context)
        root.put("settings", settingsExport)
        val dsExport = settingsExport.optJSONObject("datastore")
        if (dsExport != null && dsExport.has("home_icon_size_factor")) {
            root.getJSONObject("grid").put(
                "iconScale", dsExport.optDouble("home_icon_size_factor", 1.0),
            )
        }
        if (dsExport != null && dsExport.has("show_icon_labels_on_home_screen")) {
            root.getJSONObject("grid").put(
                "showLabels", dsExport.optBoolean("show_icon_labels_on_home_screen", true),
            )
        }

        context.contentResolver.openOutputStream(uri, "wt")?.use { out ->
            out.write(root.toString(2).toByteArray())
        } ?: error("Could not write config file")
    }


    // ---- MIN-LAUNCHER v2: full Lawnchair settings via JSON ----
    // Registries extracted from PreferenceManager2 (DataStore) and
    // PreferenceManager (SharedPreferences) at fork time. Regenerate on
    // upstream merge if new prefs appear; unknown keys are reported.
    private val BLOCKED_SETTINGS = setOf(
        "pref_autoLaunchRoot", "pref_enableDebugMenu",
        "enable_nightly_auto_updater", "legacy_popup_options_migrated",
        "pref_lawnchairMajorVersion", "pref_hasOpenedSettings",
    )

    // Friendly alias -> (store, rawKey). store: "ds" DataStore, "sp" SharedPrefs.
    private val SETTING_ALIASES = mapOf(
        "homeIconSizeFactor" to ("ds" to "home_icon_size_factor"),
        "drawerIconSizeFactor" to ("ds" to "drawer_icon_size_factor"),
        "homeIconLabelSizeFactor" to ("ds" to "home_icon_label_size_factor"),
        "drawerIconLabelSizeFactor" to ("ds" to "drawer_icon_label_size_factor"),
        "showIconLabels" to ("ds" to "show_icon_labels_on_home_screen"),
        "showFolderLabels" to ("ds" to "show_icon_labels_on_home_screen_folder"),
        "showDrawerLabels" to ("ds" to "show_icon_labels_in_drawer"),
        "dockLabels" to ("ds" to "enable_label_dock"),
        "drawerColumns" to ("ds" to "drawer_columns"),
        "folderColumns" to ("ds" to "folder_columns"),
        "folderRows" to ("sp" to "pref_folderRows"),
        "hotseatColumns" to ("sp" to "pref_hotseatColumns"),
        "hotseatRows" to ("sp" to "pref_hotseatRows"),
        "dockPages" to ("sp" to "pref_dockPages"),
        "workspaceColumns" to ("sp" to "pref_workspaceColumns"),
        "workspaceRows" to ("sp" to "pref_workspaceRows"),
        "themedIcons" to ("sp" to "themed_icons"),
        "drawerThemedIcons" to ("sp" to "drawer_themed_icons"),
        "iconPack" to ("sp" to "pref_iconPackPackage"),
        "wallpaperScrolling" to ("sp" to "pref_wallpaperScrolling"),
        "infiniteScrolling" to ("sp" to "pref_infiniteScrolling"),
        "allowRotation" to ("sp" to "pref_allowRotation"),
        "lockHomeScreen" to ("ds" to "lock_home_screen"),
        "defaultHomePage" to ("ds" to "default_home_page"),
        "enableSmartspace" to ("ds" to "enable_smartspace"),
        "enableFeed" to ("ds" to "enable_feed"),
        "showStatusBar" to ("ds" to "show_status_bar"),
        "drawerList" to ("sp" to "pref_drawerList"),
        "drawerOpacity" to ("sp" to "pref_drawerOpacity"),
        "gestureDoubleTap" to ("ds" to "double_tap_gesture_handler"),
        "gestureSwipeUp" to ("ds" to "swipe_up_gesture_handler"),
        "gestureSwipeDown" to ("ds" to "swipe_down_gesture_handler"),
        "gestureTwoFingerSwipeUp" to ("ds" to "two_finger_swipe_up_gesture_handler"),
        "gestureTwoFingerSwipeDown" to ("ds" to "two_finger_swipe_down_gesture_handler"),
        "gestureHomePress" to ("ds" to "home_press_gesture_handler"),
        "gestureBackPress" to ("ds" to "back_press_gesture_handler"),
    )

    private val DATASTORE_KEYS = mapOf(
        "accent_color" to "string",
        "additional_fonts" to "string",
        "all_apps_remember_position" to "boolean",
        "all_apps_search_bar_background" to "boolean",
        "all_apps_show_scrollbar" to "boolean",
        "allow_widget_overlap" to "boolean",
        "always_reload_icons" to "boolean",
        "always_use_default_home_page" to "boolean",
        "app_drawer_bg_color" to "string",
        "app_drawer_haptic_feedback" to "boolean",
        "auto_show_keyboard_in_drawer" to "boolean",
        "back_press_gesture_handler" to "string",
        "closing_app_overlay" to "string",
        "color_style" to "string",
        "custom_folder_shape" to "string",
        "custom_icon_shape" to "string",
        "dark_status_bar" to "boolean",
        "default_home_page" to "int",
        "dock_search_bar_force_website" to "boolean",
        "dock_search_bar_provider" to "string",
        "double_tap_gesture_handler" to "string",
        "drawer_cell_height_factor" to "float",
        "drawer_columns" to "int",
        "drawer_columns_unfolded" to "int",
        "drawer_icon_label_size_factor" to "float",
        "drawer_icon_size_factor" to "float",
        "drawer_left_right_factor" to "float",
        "drawer_padding_top" to "float",
        "edit_home_screen_on_popup" to "boolean",
        "enable_feed" to "boolean",
        "enable_font_selection" to "boolean",
        "enable_fuzzy_search" to "boolean",
        "enable_global_prediction" to "boolean",
        "enable_label_dock" to "boolean",
        "enable_lawn_deck" to "boolean",
        "enable_nightly_auto_updater" to "boolean",
        "enable_smartspace" to "boolean",
        "enable_smartspace_aag_widget" to "boolean",
        "enable_smartspace_battery_status" to "boolean",
        "enable_smartspace_now_playing" to "boolean",
        "enable_smartspace_onboarding" to "boolean",
        "enable_smartspace_torch" to "boolean",
        "enable_taskbar_on_phone" to "boolean",
        "enable_wallpaper_depth_effect" to "boolean",
        "folder_animation_speed" to "string",
        "folder_background_opacity" to "float",
        "folder_color" to "string",
        "folder_columns" to "int",
        "folder_preview_background_opacity" to "float",
        "folder_shape" to "string",
        "force_widget_resize" to "boolean",
        "hidden_apps" to "stringSet",
        "hidden_apps_in_search" to "string",
        "hide_app_drawer_search_bar" to "boolean",
        "home_icon_label_folder_size_factor" to "float",
        "home_icon_label_size_factor" to "float",
        "home_icon_size_factor" to "float",
        "home_press_gesture_handler" to "string",
        "hotseat_bg_color" to "string",
        "hotseat_bg_corner_radius" to "float",
        "hotseat_bottom_factor" to "float",
        "hotseat_mode" to "string",
        "icon_shape" to "string",
        "launcher_popup_order" to "string",
        "lawnchair_prediction_use_weighted_usage" to "boolean",
        "legacy_popup_options_migrated" to "boolean",
        "lock_home_screen" to "boolean",
        "lock_home_screen_on_popup" to "boolean",
        "max_files_result_count" to "int",
        "max_people_result_count" to "int",
        "max_recent_result_count" to "int",
        "max_search_result_count" to "int",
        "max_settings_entry_result_count" to "int",
        "max_suggestion_result_count" to "int",
        "max_web_suggestion_delay" to "int",
        "notification_dot_color" to "string",
        "notification_dot_text_color" to "string",
        "page_indicator_height_factor" to "float",
        "prediction_mode" to "string",
        "pref_show_hotseat" to "boolean",
        "rounded_widgets" to "boolean",
        "search_algorithm" to "string",
        "show_component_names" to "boolean",
        "show_deck_layout" to "boolean",
        "show_icon_labels_in_drawer" to "boolean",
        "show_icon_labels_on_home_screen" to "boolean",
        "show_icon_labels_on_home_screen_folder" to "boolean",
        "show_notification_count" to "boolean",
        "show_status_bar" to "boolean",
        "show_suggested_apps_at_drawer_top" to "boolean",
        "show_system_settings_entry_on_popup" to "boolean",
        "show_top_shadow" to "boolean",
        "sleep_mode" to "string",
        "smartspace_calendar" to "string",
        "smartspace_max_count" to "int",
        "smartspace_mode" to "string",
        "smartspace_show_date" to "boolean",
        "smartspace_show_time" to "boolean",
        "smartspace_time_format" to "string",
        "status_bar_clock" to "boolean",
        "stroke_color" to "string",
        "swipe_down_gesture_handler" to "string",
        "swipe_up_gesture_handler" to "string",
        "themed_hotseat_qsb" to "boolean",
        "two_finger_swipe_down_gesture_handler" to "string",
        "two_finger_swipe_up_gesture_handler" to "string",
        "two_line_all_apps" to "boolean",
        "use_drawer_search_icon" to "boolean",
        "web_suggestion_provider" to "string",
        "web_suggestion_provider_name" to "string",
        "web_suggestion_provider_url" to "string",
        "web_suggestions_provider_suggestions_url" to "string",
        "widget_padding_factor" to "float",
        "widget_unlimited_size" to "boolean",
        "work_profile_tab_background_color" to "string",
        "work_profile_tab_container_background" to "boolean",
        "workspace_padding_horizontal" to "float",
        "workspace_padding_vertical" to "float",
        "workspace_text_color" to "string",
    )
    private val SHARED_PREF_KEYS = mapOf(
        "device_search" to "bool",
        "drawer_themed_icons" to "bool",
        "pref_add_icon_to_home" to "bool",
        "pref_allowRotation" to "bool",
        "pref_autoLaunchRoot" to "bool",
        "pref_clearAllAsAction" to "bool",
        "pref_coloredBackgroundLightness" to "float",
        "pref_dockPages" to "int",
        "pref_drawerList" to "bool",
        "pref_drawerOpacity" to "float",
        "pref_enableDebugMenu" to "bool",
        "pref_enableGnc" to "bool",
        "pref_enableWallpaperBlur" to "bool",
        "pref_feedProvider" to "string",
        "pref_folderRows" to "int",
        "pref_fontBody" to "string",
        "pref_fontBodyMedium" to "string",
        "pref_fontHeading" to "string",
        "pref_fontHeadingMedium" to "string",
        "pref_forceIconMonochrome" to "bool",
        "pref_hasOpenedSettings" to "bool",
        "pref_hideFolderApps" to "bool",
        "pref_hideSingleAppFolders" to "bool",
        "pref_hideVersionInfo" to "bool",
        "pref_hotseatBG" to "bool",
        "pref_hotseatBGHRinsetLeft" to "int",
        "pref_hotseatBGHRinsetRight" to "int",
        "pref_hotseatBGTransparency" to "int",
        "pref_hotseatBGVRinsetBottom" to "int",
        "pref_hotseatBGVRinsetTop" to "int",
        "pref_hotseatColumns" to "int",
        "pref_hotseatColumnsUnfolded" to "int",
        "pref_hotseatQsbCornerRadius" to "float",
        "pref_hotseatRows" to "int",
        "pref_iconPackPackage" to "string",
        "pref_ignoreFeedWhitelist" to "bool",
        "pref_infiniteScrolling" to "bool",
        "pref_launcherTheme" to "string",
        "pref_lockedAsAction" to "bool",
        "pref_motionEnabled" to "bool",
        "pref_overrideWindowCornerRadius" to "bool",
        "pref_panToMoveEnabled" to "bool",
        "pref_panToMoveSensitivity" to "float",
        "pref_pseudonymVersion" to "string",
        "pref_recentActionOrder" to "string",
        "pref_recentTranslucentBackgroundAlpha" to "float",
        "pref_recentsActionLens" to "bool",
        "pref_recentsActionScreenshot" to "bool",
        "pref_recentsActionShare" to "bool",
        "pref_recentsTranslucentBackground" to "bool",
        "pref_searchHotseatTranparency" to "int",
        "pref_searchResultAllFiles" to "bool",
        "pref_searchResultApps" to "bool",
        "pref_searchResultAudio" to "bool",
        "pref_searchResultCalculator" to "bool",
        "pref_searchResultFiles" to "bool",
        "pref_searchResultPeople" to "bool",
        "pref_searchResultPixelTips" to "bool",
        "pref_searchResultRecentSuggestion" to "bool",
        "pref_searchResultSettings" to "bool",
        "pref_searchResultSettingsEntry" to "bool",
        "pref_searchResultShortcuts" to "bool",
        "pref_searchResultStartPageSuggestion" to "bool",
        "pref_searchResultVisualMedia" to "bool",
        "pref_searchStrokeWidth" to "float",
        "pref_shadowBGIcons" to "bool",
        "pref_themedIconPackPackage" to "string",
        "pref_vibrationFeedbackLevel" to "int",
        "pref_wallpaperBlur" to "int",
        "pref_wallpaperBlurFactor" to "float",
        "pref_wallpaperScrolling" to "bool",
        "pref_windowCornerRadius" to "int",
        "pref_workspaceColumns" to "int",
        "pref_workspaceFont" to "string",
        "pref_workspaceRows" to "int",
        "pref_workspace_increase_max_grid_size" to "bool",
        "prefs_transparentIconBackground" to "bool",
        "prefs_wrapAdaptive" to "bool",
        "themed_icons" to "bool",
    )

    private suspend fun applySettings(
        context: Context,
        settings: JSONObject,
    ): Pair<Int, List<String>> {
        val unknown = mutableListOf<String>()
        val dsValues = mutableMapOf<String, Any>()
        val spValues = mutableMapOf<String, Any>()
        fun collect(store: String, key: String, value: Any, label: String) {
            val registry = if (store == "ds") DATASTORE_KEYS else SHARED_PREF_KEYS
            val type = registry[key]
            if (type == null || key in BLOCKED_SETTINGS) {
                unknown += label
                return
            }
            val coerced: Any? = when (type) {
                "boolean", "bool" -> value as? Boolean
                "int" -> (value as? Number)?.toInt()
                "float" -> (value as? Number)?.toFloat()
                "string" -> when (value) {
                    is String -> value
                    is JSONObject, is JSONArray -> value.toString()
                    else -> null
                }
                "stringSet" -> (value as? JSONArray)?.let { arr ->
                    (0 until arr.length()).map { arr.optString(it) }.toSet()
                }
                else -> null
            }
            if (coerced == null) unknown += "$label (wrong type)"
            else if (store == "ds") dsValues[key] = coerced else spValues[key] = coerced
        }
        val names = settings.keys()
        while (names.hasNext()) {
            val name = names.next()
            when (name) {
                "datastore", "sharedPrefs" -> {
                    val map = settings.optJSONObject(name) ?: continue
                    val store = if (name == "datastore") "ds" else "sp"
                    val inner = map.keys()
                    while (inner.hasNext()) {
                        val key = inner.next()
                        collect(store, key, map.get(key), key)
                    }
                }
                else -> {
                    val alias = SETTING_ALIASES[name]
                    if (alias == null) unknown += name
                    else collect(alias.first, alias.second, settings.get(name), name)
                }
            }
        }
        if (dsValues.isNotEmpty()) {
            PreferenceManager2.getInstance(context).preferencesDataStore.edit { prefs ->
                dsValues.forEach { (key, value) ->
                    when (value) {
                        is Boolean -> prefs[booleanPreferencesKey(key)] = value
                        is Int -> prefs[intPreferencesKey(key)] = value
                        is Float -> prefs[floatPreferencesKey(key)] = value
                        is String -> prefs[stringPreferencesKey(key)] = value
                        is Set<*> -> prefs[stringSetPreferencesKey(key)] =
                            value.filterIsInstance<String>().toSet()
                    }
                }
            }
        }
        if (spValues.isNotEmpty()) {
            val editor = PreferenceManager.getInstance(context).sp.edit()
            spValues.forEach { (key, value) ->
                when (value) {
                    is Boolean -> editor.putBoolean(key, value)
                    is Int -> editor.putInt(key, value)
                    is Float -> editor.putFloat(key, value)
                    is String -> editor.putString(key, value)
                }
            }
            editor.commit()
        }
        return (dsValues.size + spValues.size) to unknown
    }

    private suspend fun exportSettings(context: Context): JSONObject {
        val ds = JSONObject()
        val current = PreferenceManager2.getInstance(context)
            .preferencesDataStore.data.first()
        current.asMap().forEach { (key, value) ->
            if (key.name in DATASTORE_KEYS && key.name !in BLOCKED_SETTINGS) {
                ds.put(
                    key.name,
                    if (value is Set<*>) JSONArray(value.toList()) else value,
                )
            }
        }
        val sp = JSONObject()
        PreferenceManager.getInstance(context).sp.all.forEach { (key, value) ->
            if (key in SHARED_PREF_KEYS && key !in BLOCKED_SETTINGS && value != null) {
                sp.put(key, if (value is Set<*>) JSONArray(value.toList()) else value)
            }
        }
        return JSONObject().put("datastore", ds).put("sharedPrefs", sp)
    }

    /** MIN-LAUNCHER: list every launchable installed app for categorisation. */
    fun exportInstalledApps(context: Context, uri: Uri): Int {
        val apps = installedApps(context).sortedBy { it.label.lowercase() }
        val arr = JSONArray()
        apps.forEach {
            arr.put(
                JSONObject()
                    .put("label", it.label)
                    .put("package", it.component.packageName)
                    .put("component", it.component.flattenToString()),
            )
        }
        val widgets = JSONArray()
        AppWidgetManager.getInstance(context).installedProviders.forEach {
            widgets.put(
                JSONObject()
                    .put("label", it.loadLabel(context.packageManager).toString())
                    .put("package", it.provider.packageName)
                    .put("provider", it.provider.flattenToString()),
            )
        }
        val root = JSONObject()
            .put("version", 2)
            .put("count", apps.size)
            .put("apps", arr)
            .put("widgets", widgets)
        context.contentResolver.openOutputStream(uri, "wt")?.use { out ->
            out.write(root.toString(2).toByteArray())
        } ?: error("Could not write apps file")
        return apps.size
    }

    /** MIN-LAUNCHER: resolve widget provider by exact provider, else
     *  package + providerContains/labelContains, else first of package. */
    private fun resolveWidget(context: Context, item: JSONObject): Pair<String, String>? {
        val providers = AppWidgetManager.getInstance(context).installedProviders
        val exact = item.optString("provider")
        val pkg = item.optString("package")
        val pContains = item.optString("providerContains")
        val lContains = item.optString("labelContains")
        val match = providers.firstOrNull {
            it.provider.flattenToString() == exact ||
                it.provider.flattenToShortString() == exact
        } ?: providers.filter { it.provider.packageName == pkg }.let { cands ->
            cands.firstOrNull {
                pContains.isNotEmpty() &&
                    it.provider.className.contains(pContains, ignoreCase = true)
            } ?: cands.firstOrNull {
                lContains.isNotEmpty() &&
                    it.loadLabel(context.packageManager)
                        .contains(lContains, ignoreCase = true)
            } ?: cands.firstOrNull()
        } ?: return null
        return match.provider.flattenToString() to
            match.loadLabel(context.packageManager).toString()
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
