/*
 * Copyright (C) 2026
 * SPDX-License-Identifier: Apache-2.0
 */
package app.r4llauncher.backup

import android.app.Application
import android.content.Context
import android.content.ContextWrapper
import android.content.SharedPreferences
import android.database.sqlite.SQLiteDatabase
import android.net.Uri
import android.system.Os
import android.system.OsConstants
import app.r4llauncher.drawer.CategoryRepository
import app.r4llauncher.drawer.CategoryState
import app.r4llauncher.icons.IconPackManager
import app.r4llauncher.settings.hiddenapps.HiddenAppsRepository
import app.r4llauncher.widget.search.SearchProvider
import com.android.launcher3.LauncherFiles
import com.android.launcher3.LauncherPrefs
import com.android.launcher3.LauncherSettings
import com.android.launcher3.model.DeviceGridState
import io.airlift.compress.tar.TarEntry
import io.airlift.compress.tar.TarOutputStream
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.Before
import org.junit.rules.TemporaryFolder
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.shadows.ShadowLog
import org.robolectric.annotation.Config
import org.robolectric.annotation.SQLiteMode
import org.robolectric.annotation.Implements
import org.robolectric.annotation.Implementation
import org.robolectric.shadow.api.Shadow
import org.robolectric.util.ReflectionHelpers.ClassParameter
import java.io.File
import java.io.FileDescriptor
import java.io.IOException
import java.nio.channels.FileChannel
import java.nio.file.Files
import java.nio.file.StandardCopyOption
import java.nio.file.StandardOpenOption
import java.util.concurrent.ConcurrentHashMap
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [31], application = Application::class,
    shadows = [RestoreReliabilityTest.DirectoryOsShadow::class])
@SQLiteMode(SQLiteMode.Mode.NATIVE)
class RestoreReliabilityTest {
    @get:Rule val temporary = TemporaryFolder()
    private val prefsName = LauncherFiles.SHARED_PREFERENCES_KEY + ".xml"
    private val allowed = LauncherFiles.GRID_DB_FILES.toSet() + prefsName
    @Before fun logs() {
        ShadowLog.stream = System.out
    }

    // ShadowLinux cannot open directories for fsync.
    @Implements(Os::class)
    class DirectoryOsShadow {
        companion object {
            private val directories = ConcurrentHashMap<FileDescriptor, FileChannel>()

            @JvmStatic @Implementation
            fun open(path: String, flags: Int, mode: Int): FileDescriptor {
                if (File(path).isDirectory && flags == OsConstants.O_RDONLY) {
                    val descriptor = FileDescriptor()
                    directories[descriptor] = FileChannel.open(File(path).toPath(), StandardOpenOption.READ)
                    return descriptor
                }
                return Shadow.directlyOn(Os::class.java, "open",
                    ClassParameter.from(String::class.java, path),
                    ClassParameter.from(Int::class.javaPrimitiveType, flags),
                    ClassParameter.from(Int::class.javaPrimitiveType, mode))
            }

            @JvmStatic @Implementation
            fun fsync(descriptor: FileDescriptor) {
                val directory = directories[descriptor]
                if (directory != null) directory.force(true)
                else Shadow.directlyOn<Void, Os>(Os::class.java, "fsync",
                    ClassParameter.from(FileDescriptor::class.java, descriptor))
            }

            @JvmStatic @Implementation
            fun close(descriptor: FileDescriptor) {
                val directory = directories.remove(descriptor)
                if (directory != null) directory.close()
                else Shadow.directlyOn<Void, Os>(Os::class.java, "close",
                    ClassParameter.from(FileDescriptor::class.java, descriptor))
            }
        }
    }

    private fun move(source: File, target: File) {
        Files.move(source.toPath(), target.toPath(), StandardCopyOption.ATOMIC_MOVE,
            StandardCopyOption.REPLACE_EXISTING)
    }

    private fun database(file: File, title: String = "old") {
        SQLiteDatabase.openOrCreateDatabase(file, null).use { db ->
            LauncherSettings.Favorites.addTableToDb(db, 0, false)
            db.execSQL("INSERT INTO favorites (_id,title,container,itemType,appWidgetId) " +
                "VALUES (1,?,-100,2,-1),(2,?,1,0,-1),(3,?,-100,4,71)",
                arrayOf(title, title, title))
            db.version = 32
        }
    }

    private fun backup(): File {
        val directory = temporary.newFolder()
        database(File(directory, "launcher.db"), "restored")
        BackupValidation.writePreferences(File(directory, prefsName), mapOf(
            DeviceGridState.KEY_DB_FILE to "launcher.db",
            DeviceGridState.KEY_WORKSPACE_SIZE to "4,5",
            DeviceGridState.KEY_HOTSEAT_COUNT to 4,
            "boolean" to true, "set" to setOf("a", "b"), "long" to 4L, "float" to 1.5f))
        return directory
    }

    private fun reject(block: () -> Unit) {
        try {
            block()
            fail("Expected validation/I/O failure")
        } catch (_: IOException) {
        } catch (_: IllegalArgumentException) {
        } catch (_: IllegalStateException) {
        } catch (_: org.xmlpull.v1.XmlPullParserException) {
        } catch (_: android.database.sqlite.SQLiteException) {
        }
    }

    @Test fun validTarAndLegacyZipRoundTripRealDatabase() {
        listOf(false, true).forEach { zip ->
            val source = backup()
            val archive = temporary.newFile()
            if (zip) {
                ZipOutputStream(archive.outputStream()).use { output ->
                    source.listFiles()!!.forEach {
                        output.putNextEntry(ZipEntry(it.name))
                        it.inputStream().use { input -> input.copyTo(output) }
                        output.closeEntry()
                    }
                }
            } else {
                TarOutputStream(archive.outputStream()).use { output ->
                    source.listFiles()!!.forEach {
                        output.putNextEntry(TarEntry(it.name, it.length()))
                        it.inputStream().use { input -> input.copyTo(output) }
                        output.closeEntry()
                    }
                }
            }
            val target = temporary.newFolder()
            BackupValidation.extract(archive, target, allowed, zip)
            BackupValidation.validate(target)
            assertEquals(BackupValidation.readPreferences(File(source, prefsName)),
                BackupValidation.readPreferences(File(target, prefsName)))
            SQLiteDatabase.openDatabase(File(target, "launcher.db").path, null, 0).use { db ->
                db.rawQuery("SELECT container,appWidgetId FROM favorites ORDER BY _id", null).use {
                    assertEquals(3, it.count)
                    it.moveToPosition(1)
                    assertEquals(1, it.getInt(0))
                    it.moveToPosition(2)
                    assertEquals(71, it.getInt(1))
                }
            }
        }
    }

    @Test fun corruptAndIncompleteDatabasesAreRejected() {
        val source = backup()
        File(source, "launcher.db").writeText("not SQLite")
        reject { BackupValidation.validate(source) }
        File(source, "launcher.db").delete()
        reject { BackupValidation.validate(source) }
        SQLiteDatabase.openOrCreateDatabase(File(source, "launcher.db"), null).use {
            it.execSQL("CREATE TABLE favorites (_id INTEGER)")
            it.version = 32
        }
        reject { BackupValidation.validate(source) }
    }

    @Test fun wrongActiveGridAndMalformedPreferencesAreRejected() {
        val source = backup()
        val prefs = File(source, prefsName)
        val values = BackupValidation.readPreferences(prefs)
        values[DeviceGridState.KEY_DB_FILE] = "launcher_4_by_4.db"
        BackupValidation.writePreferences(prefs, values)
        reject { BackupValidation.validate(source) }
        listOf("<map><string name=\"x\">unfinished", "<map><boolean name=\"x\" value=\"maybe\"/></map>",
            "<map><int name=\"x\" value=\"1\"/><int name=\"x\" value=\"2\"/></map>",
            "<map/><map/>").forEach {
            prefs.writeText(it)
            reject { BackupValidation.readPreferences(prefs) }
        }
    }

    @Test fun fullColumnSetWithoutRequiredProfileDefaultIsRejectedBeforeApply() {
        val source = backup()
        SQLiteDatabase.openDatabase(File(source, "launcher.db").path, null, 0).use {
            it.execSQL("ALTER TABLE favorites RENAME TO original")
            it.execSQL("CREATE TABLE favorites AS SELECT * FROM original")
        }
        reject { BackupValidation.validate(source) }
    }

    @Test fun truncatedTarAndZipNeverValidate() {
        listOf(false, true).forEach { zip ->
            val archive = temporary.newFile()
            if (zip) {
                ZipOutputStream(archive.outputStream()).use {
                    it.putNextEntry(ZipEntry(prefsName))
                    it.write("<map/>".toByteArray())
                    it.closeEntry()
                }
            } else {
                TarOutputStream(archive.outputStream()).use {
                    it.putNextEntry(TarEntry(prefsName, 6))
                    it.write("<map/>".toByteArray())
                    it.closeEntry()
                }
            }
            archive.writeBytes(archive.readBytes().copyOf(archive.length().toInt() - 512.coerceAtMost(
                archive.length().toInt() / 2)))
            reject { BackupValidation.extract(archive, temporary.newFolder(), allowed, zip) }
        }
    }

    @Test fun duplicateAndUnsafeArchiveNamesAreRejected() {
        listOf(listOf(prefsName, prefsName), listOf("../$prefsName"), listOf("/$prefsName"),
            listOf(" $prefsName")).forEach {
            val archive = temporary.newFile()
            TarOutputStream(archive.outputStream()).use { tar ->
                it.forEach { name ->
                    tar.putNextEntry(TarEntry(name, 6))
                    tar.write("<map/>".toByteArray())
                    tar.closeEntry()
                }
            }
            reject { BackupValidation.extract(archive, temporary.newFolder(), allowed, false) }
        }
    }

    @Test fun failureAtEveryMoveAndDirectorySyncRestoresExactOriginals() {
        for (failure in 1..24) {
            val root = temporary.newFolder()
            val staging = File(root, "staging").apply { mkdir() }
            val targets = listOf("launcher.db", "launcher.db-wal", "launcher.db-shm",
                "prefs.xml", "prefs.xml.bak", "device-protected.xml", "absent.db")
                .map { File(root, it) }
            targets.dropLast(1).forEachIndexed { index, file -> file.writeText("original-$index") }
            val originals = targets.map { if (it.exists()) it.readBytes() else null }
            val replacement = File(staging, "incoming").apply { writeText("new") }
            var operations = 0
            fun fault() {
                if (++operations == failure) throw IOException("injected")
            }
            val journal = RestoreJournal(staging, targets, { fault() }, { from, to ->
                fault()
                move(from, to)
            })
            try { journal.install(mapOf(targets.first() to replacement, targets.last() to replacement)) }
            catch (_: IOException) { }
            val restarted = RestoreJournal(staging, targets, {}, ::move)
            if (restarted.exists()) {
                restarted.rollback()
                restarted.rollback()
                restarted.cleanup()
            }
            targets.forEachIndexed { index, target ->
                if (originals[index] == null) assertFalse(target.exists())
                else assertArrayEquals(originals[index], target.readBytes())
            }
        }
    }

    @Test fun restartRollbackPreservesRealSqliteFoldersWidgetsAndWal() {
        val root = temporary.newFolder()
        val staging = File(root, "staging").apply { mkdir() }
        val dbFile = File(root, "launcher.db")
        database(dbFile)
        val db = SQLiteDatabase.openDatabase(dbFile.path, null, 0)
        db.enableWriteAheadLogging()
        db.rawQuery("PRAGMA wal_autocheckpoint=0", null).use { it.moveToFirst() }
        db.execSQL("UPDATE favorites SET title='wal-value' WHERE _id=2")
        val wal = File(dbFile.path + "-wal").readBytes()
        val base = dbFile.readBytes()
        db.close()
        dbFile.writeBytes(base)
        File(dbFile.path + "-wal").writeBytes(wal)
        val replacement = File(staging, "incoming.db")
        database(replacement, "new")
        val targets = listOf("", "-wal", "-shm", "-journal").map { File(dbFile.path + it) }
        val journal = RestoreJournal(staging, targets, {}, ::move)
        journal.install(mapOf(dbFile to replacement))
        RestoreJournal(staging, targets, {}, ::move).rollback()
        SQLiteDatabase.openDatabase(dbFile.path, null, 0).use { restored ->
            restored.rawQuery("SELECT title,container,appWidgetId FROM favorites ORDER BY _id",
                null).use {
                assertEquals(3, it.count)
                it.moveToPosition(1)
                assertEquals("wal-value", it.getString(0))
                assertEquals(1, it.getInt(1))
                it.moveToPosition(2)
                assertEquals(71, it.getInt(2))
            }
        }
    }

    @Test fun successfulCommitRetainsReplacementAndCanCleanTwice() {
        val root = temporary.newFolder()
        val staging = File(root, "staging").apply { mkdir() }
        val target = File(root, "live").apply { writeText("old") }
        val incoming = File(staging, "incoming").apply { writeText("new") }
        val journal = RestoreJournal(staging, listOf(target), {}, ::move)
        journal.install(mapOf(target to incoming))
        assertTrue(File(target.path + ".restore-old").exists())
        journal.commit()
        journal.cleanup()
        journal.cleanup()
        assertEquals("new", target.readText())
        assertFalse(File(target.path + ".restore-old").exists())
        assertTrue(incoming.exists())
    }

    private fun context(): Context {
        val root = temporary.newFolder()
        val device = temporary.newFolder()
        fun wrapped(directory: File) = object : ContextWrapper(RuntimeEnvironment.getApplication()) {
            override fun getDataDir() = directory
            override fun getFilesDir() = File(directory, "files").apply { mkdirs() }
            override fun getCacheDir() = File(directory, "cache").apply { mkdirs() }
            override fun getDatabasePath(name: String) =
                File(directory, "databases/$name").also { it.parentFile!!.mkdirs() }
        }
        return object : ContextWrapper(wrapped(root)) {
            override fun createDeviceProtectedStorageContext(): Context = wrapped(device)
        }
    }

    private fun prepareStaging(context: Context) {
        val staged = File(context.filesDir, "r4l_restore_staging").apply { mkdir() }
        backup().listFiles()!!.forEach { it.copyTo(File(staged, it.name)) }
    }

    @Test fun startupApplyAndRestartRecoveryPreservePreferencesAndWidgetDatabase() {
        val context = context()
        val live = context.getDatabasePath("launcher.db")
        database(live)
        val prefs = File(context.dataDir, "shared_prefs/$prefsName")
        prefs.parentFile!!.mkdirs()
        prefs.writeText("<map><string name=\"original\">current</string></map>")
        val oldBak = File(prefs.path + ".bak")
        oldBak.writeText("<map><string name=\"original\">backup</string></map>")
        val boot = File(context.createDeviceProtectedStorageContext().dataDir,
            "shared_prefs/boot_aware_prefs.xml")
        boot.parentFile!!.mkdirs()
        boot.writeText("<map><boolean name=\"original\" value=\"true\"/></map>")
        val originals = listOf(live, prefs, oldBak, boot).associateWith { it.readBytes() }
        prepareStaging(context)
        BackupHelper.applyStagedRestoreIfNeeded(context)
        assertTrue(BackupHelper.isRestoreActive())
        assertFalse(oldBak.exists())
        assertFalse(boot.exists())
        assertEquals("launcher.db",
            BackupValidation.readPreferences(prefs)[DeviceGridState.KEY_DB_FILE])
        BackupHelper.applyStagedRestoreIfNeeded(context)
        assertFalse(BackupHelper.isRestoreActive())
        assertFalse(BackupHelper.isRestoreBlocked())
        originals.forEach { (file, bytes) -> assertArrayEquals(bytes, file.readBytes()) }
        BackupHelper.applyStagedRestoreIfNeeded(context)
        originals.forEach { (file, bytes) -> assertArrayEquals(bytes, file.readBytes()) }
    }

    @Test fun failedRollbackBlocksDataAccessWithoutThrowingFromStartup() {
        val context = context()
        database(context.getDatabasePath("launcher.db"))
        prepareStaging(context)
        BackupHelper.applyStagedRestoreIfNeeded(context)
        assertTrue(BackupHelper.isRestoreActive())
        val old = File(context.getDatabasePath("launcher.db").path + ".restore-old")
        val unavailable = File(old.path + ".unavailable")
        move(old, unavailable)
        BackupHelper.applyStagedRestoreIfNeeded(context)
        assertTrue(BackupHelper.isRestoreBlocked())
        assertTrue(unavailable.exists())
        assertTrue(File(context.filesDir, "r4l_restore_staging/state").exists())
        move(unavailable, old)
        BackupHelper.applyStagedRestoreIfNeeded(context)
        assertFalse(BackupHelper.isRestoreBlocked())
    }

    @Test fun failedPreferenceCommitKeepsRollbackSource() {
        val context = context()
        val live = context.getDatabasePath("launcher.db")
        database(live)
        val original = live.readBytes()
        prepareStaging(context)
        BackupHelper.applyStagedRestoreIfNeeded(context)
        val realPreferences = RuntimeEnvironment.getApplication()
            .getSharedPreferences("fault", Context.MODE_PRIVATE)
        val failing = object : SharedPreferences by realPreferences {
            override fun edit(): SharedPreferences.Editor {
                val realEditor = realPreferences.edit()
                return object : SharedPreferences.Editor by realEditor {
                    override fun commit() = false
                }
            }
        }
        val failingContext = object : ContextWrapper(context) {
            override fun getSharedPreferences(name: String, mode: Int) = failing
        }
        reject { BackupHelper.commitRestore(failingContext) }
        assertEquals("loading",
            File(context.filesDir, "r4l_restore_staging/state").readText())
        assertTrue(File(live.path + ".restore-old").exists())
        BackupHelper.applyStagedRestoreIfNeeded(context)
        assertArrayEquals(original, live.readBytes())
    }

    @Test fun invalidSelectedArchiveDoesNotChangeExistingFiles() {
        val context = context()
        val live = context.getDatabasePath("launcher.db")
        database(live)
        val original = live.readBytes()
        val archive = temporary.newFile().apply { writeText("not an archive") }
        BackupHelper.applyStagedRestoreIfNeeded(context)
        assertFalse(BackupHelper.stageRestore(context, Uri.fromFile(archive)))
        assertArrayEquals(original, live.readBytes())
        assertFalse(File(context.filesDir, "r4l_restore_staging").exists())
    }

    @Test fun newerSchemaMissingPreferencesAndTruncatedSqliteAreRejected() {
        val source = backup()
        val db = File(source, "launcher.db")
        SQLiteDatabase.openDatabase(db.path, null, 0).use { it.version = 33 }
        reject { BackupValidation.validate(source) }
        SQLiteDatabase.openDatabase(db.path, null, 0).use { it.version = 32 }
        val prefs = File(source, prefsName)
        val values = prefs.readBytes()
        prefs.delete()
        reject { BackupValidation.validate(source) }
        prefs.writeBytes(values)
        db.writeBytes(db.readBytes().copyOf(100))
        reject { BackupValidation.validate(source) }
    }

    @Test fun interruptedRollbackAlwaysRetainsItsSourceForRetry() {
        for (failure in 1..10) {
            val root = temporary.newFolder()
            val staging = File(root, "staging").apply { mkdir() }
            val targets = (1..3).map { File(root, "$it.db").apply { writeText("old-$it") } }
            val incoming = File(staging, "incoming").apply { writeText("new") }
            RestoreJournal(staging, targets, {}, ::move).install(
                targets.associateWith { incoming })
            var step = 0
            fun fault() {
                if (++step == failure) throw IOException("injected")
            }
            try {
                RestoreJournal(staging, targets, { fault() }, { from, to ->
                    fault()
                    move(from, to)
                }).rollback()
            } catch (_: IOException) { }
            targets.forEach { assertTrue(File(it.path + ".restore-old").exists()) }
            val recovery = RestoreJournal(staging, targets, {}, ::move)
            recovery.rollback()
            recovery.cleanup()
            targets.forEachIndexed { index, file -> assertEquals("old-${index + 1}", file.readText()) }
        }
    }

    @Test fun failedCommitRenameDoesNotDiscardRollbackData() {
        val root = temporary.newFolder()
        val staging = File(root, "staging").apply { mkdir() }
        val live = File(root, "live").apply { writeText("old") }
        val incoming = File(staging, "incoming").apply { writeText("new") }
        RestoreJournal(staging, listOf(live), {}, ::move).install(mapOf(live to incoming))
        val failure = RestoreJournal(staging, listOf(live), {}, { _, _ ->
            throw IOException("rename failed")
        })
        reject { failure.commit() }
        assertEquals("loading", failure.phase())
        RestoreJournal(staging, listOf(live), {}, ::move).rollback()
        assertEquals("old", live.readText())
    }

    @Test
    @Config(sdk = [31, 35])
    fun actualExporterAndStagerRoundTripAndRejectTruncatedZstd() {
        val context = RuntimeEnvironment.getApplication()
        BackupHelper.applyStagedRestoreIfNeeded(context)
        val live = context.getDatabasePath("launcher.db")
        live.parentFile!!.mkdirs()
        database(live)
        context.getSharedPreferences(LauncherFiles.SHARED_PREFERENCES_KEY, 0).edit()
            .putString(DeviceGridState.KEY_DB_FILE, "launcher.db")
            .putString(DeviceGridState.KEY_WORKSPACE_SIZE, "4,5")
            .putInt(DeviceGridState.KEY_HOTSEAT_COUNT, 4)
            .commit()
        val archive = temporary.newFile()
        assertTrue(BackupHelper.backup(context, Uri.fromFile(archive)))
        val truncated = temporary.newFile().apply {
            writeBytes(archive.readBytes().dropLast(1).toByteArray())
        }
        assertFalse(BackupHelper.stageRestore(context, Uri.fromFile(truncated)))
        assertTrue(BackupHelper.stageRestore(context, Uri.fromFile(archive)))
        BackupValidation.validate(File(context.filesDir, "r4l_restore_staging"))
        SQLiteDatabase.openDatabase(live.path, null, 0).use {
            it.rawQuery("SELECT appWidgetId FROM favorites WHERE _id=3", null).use { cursor ->
                cursor.moveToFirst()
                assertEquals(71, cursor.getInt(0))
            }
        }
    }

    @Test
    fun preUpdateConfigAndLegacyKeysSurviveInPlaceLoadAndBackupRestore() {
        val context = RuntimeEnvironment.getApplication()
        BackupHelper.applyStagedRestoreIfNeeded(context)
        val live = context.getDatabasePath("launcher.db")
        live.parentFile!!.mkdirs()
        database(live)

        val expectedCategoryState = CategoryState().apply {
            select(listOf("games", "messaging", "music", "productivity", "tools"))
            rename("tools", "Utilities")
            setIcon("tools", "folder")
            move("tools", -1)
            assign("personal/com.example.chat", "messaging")
            setOrder("messaging", listOf("personal/com.example.chat", "personal/com.whatsapp"))
        }
        val savedCategoryJson = expectedCategoryState.encode()

        val hiddenComponents = setOf("com.example.secret/.MainActivity")
        val legacyMainPrefs = context.getSharedPreferences(
            LauncherFiles.SHARED_PREFERENCES_KEY,
            Context.MODE_PRIVATE,
        )
        assertTrue(
            legacyMainPrefs.edit()
                .putString(DeviceGridState.KEY_DB_FILE, "launcher.db")
                .putString(DeviceGridState.KEY_WORKSPACE_SIZE, "4,5")
                .putInt(DeviceGridState.KEY_HOTSEAT_COUNT, 4)
                // Legacy removed backed-up keys from pre-update installs
                .putBoolean("pref_drawer_categories", true)
                .putBoolean("pref_drawer_bottom_search", true)
                .putString("voice_search_mode", "OFFLINE")
                .putString("voice_search_language", "en")
                // Drawer & category preferences
                .putString("pref_drawer_category_state", savedCategoryJson)
                .putString("pref_drawer_last_category", "messaging")
                .putInt("pref_drawer_padding", 120)
                .putInt("pref_grid_size_width_drawer_override", 5)
                .putBoolean("pref_drawer_search_autofocus", true)
                // Hidden apps preferences
                .putStringSet("hidden_app_components", hiddenComponents)
                .putBoolean("search_within_hidden_apps", true)
                // QSB preferences
                .putString("qsb_search_provider", SearchProvider.CUSTOM.name)
                .putString("qsb_search_provider_custom", "https://kagi.com/search?q=%s")
                .putString("qsb_search_history", "[\"weather\",\"maps\"]")
                .putInt("qsb_bar_alpha", 85)
                .commit()
        )

        val legacyDevicePrefs = context.getSharedPreferences(
            LauncherFiles.DEVICE_PREFERENCES_KEY,
            Context.MODE_PRIVATE,
        )
        assertTrue(
            legacyDevicePrefs.edit()
                .putString("pref_drawer_profile_scope", "scope-keep-123")
                // Legacy removed non-restorable keys from pre-update installs
                .putString("voice_search_model", "ggml-tiny.bin")
                .putBoolean("voice_search_mic_asked", true)
                .commit()
        )

        val iconOverrides = context.getSharedPreferences(
            IconPackManager.PREFS_DB_ICON_OVERRIDE,
            Context.MODE_PRIVATE,
        )
        assertTrue(
            iconOverrides.edit()
                .putString("com.example.app/.Main", "com.example.pack/ic_custom")
                .commit()
        )

        val launcherPrefs = LauncherPrefs.get(context)
        assertEquals(SearchProvider.CUSTOM, launcherPrefs.get(LauncherPrefs.QSB_SEARCH_PROVIDER))
        assertEquals("https://kagi.com/search?q=%s", launcherPrefs.get(LauncherPrefs.QSB_SEARCH_PROVIDER_CUSTOM))
        assertEquals("[\"weather\",\"maps\"]", launcherPrefs.get(LauncherPrefs.QSB_SEARCH_HISTORY))
        assertEquals(85, launcherPrefs.get(LauncherPrefs.QSB_ALPHA))
        assertEquals(120, launcherPrefs.get(LauncherPrefs.DRAWER_PADDING))
        assertEquals(5, launcherPrefs.get(LauncherPrefs.DRAWER_GRID_WIDTH_OVERRIDE))
        assertTrue(launcherPrefs.get(LauncherPrefs.DRAWER_SEARCH_AUTOFOCUS))
        assertEquals("messaging", launcherPrefs.get(LauncherPrefs.DRAWER_LAST_CATEGORY))
        assertEquals("scope-keep-123", launcherPrefs.get(LauncherPrefs.DRAWER_PROFILE_SCOPE))
        assertEquals(savedCategoryJson, launcherPrefs.get(LauncherPrefs.DRAWER_CATEGORY_STATE))

        val loadedCategoryState = CategoryRepository(context).state()
        assertTrue(loadedCategoryState.confirmed)
        assertEquals(
            listOf("games", "messaging", "music", "productivity", "tools"),
            loadedCategoryState.selected,
        )
        val toolsCategory = loadedCategoryState.categories.first { it.id == "tools" }
        assertEquals("Utilities", toolsCategory.name)
        assertEquals("folder", toolsCategory.icon)
        val shownIds = loadedCategoryState.shown.map { it.id }
        assertTrue(shownIds.indexOf("tools") < shownIds.indexOf("productivity"))
        assertEquals("messaging", loadedCategoryState.assignments["personal/com.example.chat"])
        assertEquals(
            listOf("personal/com.example.chat", "personal/com.whatsapp"),
            loadedCategoryState.order("messaging"),
        )
        assertEquals(savedCategoryJson, launcherPrefs.get(LauncherPrefs.DRAWER_CATEGORY_STATE))

        assertEquals(hiddenComponents, HiddenAppsRepository.getHiddenComponents(context))
        assertTrue(HiddenAppsRepository.isSearchHiddenAppsEnabled(context))
        assertEquals(
            "com.example.pack/ic_custom",
            context.getSharedPreferences(IconPackManager.PREFS_DB_ICON_OVERRIDE, Context.MODE_PRIVATE)
                .getString("com.example.app/.Main", null),
        )

        val archive = temporary.newFile()
        assertTrue(BackupHelper.backup(context, Uri.fromFile(archive)))
        assertTrue(BackupHelper.stageRestore(context, Uri.fromFile(archive)))
        val staging = File(context.filesDir, "r4l_restore_staging")
        BackupValidation.validate(staging)

        val stagedMainPrefs = BackupValidation.readPreferences(File(staging, prefsName))
        assertEquals(savedCategoryJson, stagedMainPrefs["pref_drawer_category_state"])
        assertEquals(hiddenComponents, stagedMainPrefs["hidden_app_components"])
        assertEquals(true, stagedMainPrefs["search_within_hidden_apps"])
        assertEquals(SearchProvider.CUSTOM.name, stagedMainPrefs["qsb_search_provider"])
        assertEquals("https://kagi.com/search?q=%s", stagedMainPrefs["qsb_search_provider_custom"])
        assertEquals("[\"weather\",\"maps\"]", stagedMainPrefs["qsb_search_history"])
        assertEquals(85, stagedMainPrefs["qsb_bar_alpha"])
        assertEquals(true, stagedMainPrefs["pref_drawer_categories"])
        assertEquals(true, stagedMainPrefs["pref_drawer_bottom_search"])
        assertEquals("OFFLINE", stagedMainPrefs["voice_search_mode"])
        assertEquals("en", stagedMainPrefs["voice_search_language"])

        assertEquals(
            "scope-keep-123",
            context.getSharedPreferences(LauncherFiles.DEVICE_PREFERENCES_KEY, Context.MODE_PRIVATE)
                .getString("pref_drawer_profile_scope", null),
        )

        val stagedIconOverrides = BackupValidation.readPreferences(
            File(staging, IconPackManager.PREFS_DB_ICON_OVERRIDE + ".xml")
        )
        assertEquals("com.example.pack/ic_custom", stagedIconOverrides["com.example.app/.Main"])
    }

    @Test
    fun legacyMurineArchiveMigratesIconOverridesSmartspaceAndCustomWidgets() {
        val context = context()
        val source = temporary.newFolder()
        val dbFile = File(source, "launcher.db")
        SQLiteDatabase.openOrCreateDatabase(dbFile, null).use { db ->
            LauncherSettings.Favorites.addTableToDb(db, 0, false)
            db.execSQL(
                "INSERT INTO favorites (_id,title,container,itemType,appWidgetId,appWidgetProvider) VALUES " +
                    "(1,'clock',-100,4,10,'io.github.rafaeltj13.murine.debug/#custom-widget-app.murinelauncher.widget.smartspace.MurineClockWidgetPlugin')," +
                    "(2,'glance',-100,4,11,'io.github.rafaeltj13.murine.debug/#custom-widget-app.murinelauncher.widget.smartspace.GlanceWidgetPlugin')"
            )
            db.version = 32
        }
        BackupValidation.writePreferences(
            File(source, prefsName),
            mapOf(
                DeviceGridState.KEY_DB_FILE to "launcher.db",
                DeviceGridState.KEY_WORKSPACE_SIZE to "4,5",
                DeviceGridState.KEY_HOTSEAT_COUNT to 4,
                "pref_smartspace_mode" to "MURINE_CLOCK",
                "idp_grid_name" to "murine_grid",
            ),
        )
        val legacyIconOverridesName = "${IconPackManager.LEGACY_PREFS_DB_ICON_OVERRIDE}.xml"
        BackupValidation.writePreferences(
            File(source, legacyIconOverridesName),
            mapOf("com.example.app/.Main" to "com.example.pack/ic_legacy"),
        )
        val archive = temporary.newFile()
        TarOutputStream(archive.outputStream()).use { tar ->
            source.listFiles()!!.forEach { file ->
                tar.putNextEntry(TarEntry(file.name, file.length()))
                file.inputStream().use { input -> input.copyTo(tar) }
                tar.closeEntry()
            }
        }
        assertTrue(BackupHelper.stageRestore(context, Uri.fromFile(archive)))
        BackupHelper.applyStagedRestoreIfNeeded(context)
        assertTrue(BackupHelper.isRestoreActive())

        val restoredOverrides = BackupValidation.readPreferences(
            File(context.dataDir, "shared_prefs/${IconPackManager.PREFS_DB_ICON_OVERRIDE}.xml")
        )
        assertEquals("com.example.pack/ic_legacy", restoredOverrides["com.example.app/.Main"])

        val restoredMain = BackupValidation.readPreferences(
            File(context.dataDir, "shared_prefs/$prefsName")
        )
        assertEquals("CLOCK", restoredMain["pref_smartspace_mode"])

        SQLiteDatabase.openDatabase(context.getDatabasePath("launcher.db").path, null, 0).use { db ->
            db.rawQuery(
                "SELECT appWidgetProvider FROM favorites ORDER BY _id",
                null,
            ).use { cursor ->
                assertEquals(2, cursor.count)
                assertTrue(cursor.moveToFirst())
                assertEquals(
                    "${context.packageName}/#custom-widget-app.r4llauncher.widget.smartspace.R4lClockWidgetPlugin",
                    cursor.getString(0),
                )
                assertTrue(cursor.moveToNext())
                assertEquals(
                    "${context.packageName}/#custom-widget-app.r4llauncher.widget.smartspace.GlanceWidgetPlugin",
                    cursor.getString(0),
                )
            }
        }
    }
}
