package com.yuyan.imemodule.ui.fragment

import android.content.ComponentName
import android.content.Context
import android.content.pm.PackageManager
import androidx.lifecycle.lifecycleScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import android.os.Bundle
import android.view.ViewGroup
import android.widget.CheckBox
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import android.widget.Toast
import androidx.activity.result.ActivityResultLauncher
import androidx.activity.result.contract.ActivityResultContracts
import androidx.appcompat.app.AlertDialog
import com.yuyan.imemodule.R
import com.yuyan.imemodule.application.Launcher
import com.yuyan.imemodule.manager.PrivacyManager
import com.yuyan.imemodule.manager.UserDataBackupManager
import com.yuyan.imemodule.manager.UserDataBackupManager.BackupModule
import com.yuyan.imemodule.manager.UserDataBackupManager.ImportMode
import com.yuyan.imemodule.prefs.AppPrefs
import com.yuyan.imemodule.prefs.behavior.PrivacyMode
import com.yuyan.imemodule.ui.activity.LauncherActivity
import com.yuyan.imemodule.ui.settings.SettingsPage
import com.yuyan.imemodule.ui.settings.SettingsPageFragment
import com.yuyan.imemodule.utils.AppUtil
import com.yuyan.imemodule.utils.importErrorDialog
import com.yuyan.imemodule.utils.queryFileName
import com.yuyan.imemodule.utils.TimeUtils
import com.yuyan.imemodule.view.preference.ManagedPreference
import com.yuyan.imemodule.view.widget.withLoadingDialog
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.NonCancellable
import java.io.File

private val imeHideIcon = AppPrefs.getInstance().other.imeHideIcon

private val switchKeyListener = ManagedPreference.OnChangeListener<Boolean> { _, value ->
    val componentName = ComponentName(Launcher.instance.context.packageName, LauncherActivity::class.java.name)
    Launcher.instance.context.packageManager.setComponentEnabledSetting(componentName, if(value) PackageManager.COMPONENT_ENABLED_STATE_DISABLED else PackageManager.COMPONENT_ENABLED_STATE_ENABLED, PackageManager.DONT_KILL_APP)
}

private val privacyMode = AppPrefs.getInstance().other.privacyMode

private val privacyModeListener = ManagedPreference.OnChangeListener<PrivacyMode> { _, _ ->
    PrivacyManager.applyMode()
}

private const val PENDING_IMPORT_FILE = "pending_import.zip"

class OtherSettingsFragment : SettingsPageFragment() {

    private var exportTimestamp = System.currentTimeMillis()
    private var exportModules: Set<BackupModule> = BackupModule.defaultExport
    private lateinit var exportLauncher: ActivityResultLauncher<String>
    private lateinit var importLauncher: ActivityResultLauncher<String>

    override fun onStart() {
        super.onStart()
        imeHideIcon.registerOnChangeListener(switchKeyListener)
        privacyMode.registerOnChangeListener(privacyModeListener)
    }

    override fun onStop() {
        super.onStop()
        imeHideIcon.unregisterOnChangeListener(switchKeyListener)
        privacyMode.unregisterOnChangeListener(privacyModeListener)
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        importLauncher =
            registerForActivityResult(ActivityResultContracts.GetContent()) { uri ->
                if (uri == null) return@registerForActivityResult
                val ctx = requireContext()
                val cr = ctx.contentResolver
                lifecycleScope.withLoadingDialog(ctx) {
                    withContext(Dispatchers.IO) {
                        val name = cr.queryFileName(uri) ?: return@withContext
                        if (!name.endsWith(".zip")) {
                            ctx.importErrorDialog(R.string.exception_user_data_filename, name)
                            return@withContext
                        }
                        try {
                            val cacheFile = File(ctx.cacheDir, PENDING_IMPORT_FILE).also { it.delete() }
                            cr.openInputStream(uri)!!.use { input ->
                                cacheFile.outputStream().use { output -> input.copyTo(output) }
                            }
                            val info = UserDataBackupManager.inspect(cacheFile.inputStream()).getOrThrow()
                            withContext(Dispatchers.Main) {
                                showImportModuleDialog(ctx, cacheFile, info)
                            }
                        } catch (e: Exception) {
                            ctx.importErrorDialog(e)
                        }
                    }
                }
            }
        exportLauncher =
            registerForActivityResult(ActivityResultContracts.CreateDocument("application/zip")) { uri ->
                if (uri == null) return@registerForActivityResult
                val ctx = requireContext()
                lifecycleScope.withLoadingDialog(requireContext()) {
                    withContext(NonCancellable + Dispatchers.IO) {
                        try {
                            val outputStream = ctx.contentResolver.openOutputStream(uri)!!
                            UserDataBackupManager.export(outputStream, exportModules).getOrThrow()
                        } catch (e: Exception) {
                            ctx.importErrorDialog(e)
                        }
                    }
                }
            }
    }

    override fun onBuildPage(page: SettingsPage) {
        val ctx = requireContext()
        page.sectionTitle(R.string.section_privacy)
        page.card(
            page.choiceRow(
                title = R.string.setting_privacy_mode,
                pref = privacyMode,
                options = listOf(PrivacyMode.normal, PrivacyMode.privacy, PrivacyMode.incognito),
                labels = listOf(
                    R.string.setting_privacy_mode_normal,
                    R.string.setting_privacy_mode_privacy,
                    R.string.setting_privacy_mode_incognito
                ),
                optionSummaries = listOf(
                    R.string.setting_privacy_mode_summary_normal,
                    R.string.setting_privacy_mode_summary_privacy,
                    R.string.setting_privacy_mode_summary_incognito
                )
            )
        )
        page.sectionTitle(R.string.section_backup)
        page.card(
            page.navRow(R.string.export_user_data, R.string.export_user_data_summary) {
                showExportModuleDialog(ctx) { selected ->
                    exportModules = selected
                    exportTimestamp = System.currentTimeMillis()
                    exportLauncher.launch("yuyanIme_${TimeUtils.iso8601UTCDateTime(exportTimestamp)}.zip")
                }
            },
            page.navRow(R.string.import_user_data, R.string.import_user_data_summary) {
                importLauncher.launch("application/zip")
            }
        )
        page.sectionTitle(R.string.section_system)
        page.card(
            page.switchRow(
                title = R.string.ime_hide_icon,
                pref = imeHideIcon,
                summary = R.string.ime_hide_icon_tips
            )
        )
    }

    private fun moduleLabel(ctx: Context, module: BackupModule, count: Int?): String {
        val name = ctx.getString(module.labelRes)
        return if (count == null) name else ctx.getString(R.string.backup_module_with_count, name, count)
    }

    private fun showModuleSelectionDialog(
        ctx: Context,
        titleRes: Int,
        message: String,
        labels: List<String>,
        checked: BooleanArray,
        onCancel: (() -> Unit)? = null,
        onConfirm: (BooleanArray) -> Unit,
    ) {
        val density = ctx.resources.displayMetrics.density
        val container = LinearLayout(ctx).apply {
            orientation = LinearLayout.VERTICAL
            setPadding((24 * density).toInt(), (8 * density).toInt(), (24 * density).toInt(), (8 * density).toInt())
        }
        container.addView(TextView(ctx).apply {
            text = message
            textSize = 14f
            setPadding(0, 0, 0, (8 * density).toInt())
        })
        labels.forEachIndexed { index, label ->
            container.addView(CheckBox(ctx).apply {
                text = label
                layoutParams = LinearLayout.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT,
                    ViewGroup.LayoutParams.WRAP_CONTENT
                )
                isChecked = checked[index]
                setOnCheckedChangeListener { _, isChecked -> checked[index] = isChecked }
            })
        }
        AlertDialog.Builder(ctx)
            .setTitle(titleRes)
            .setView(ScrollView(ctx).apply { addView(container) })
            .setPositiveButton(android.R.string.ok) { _, _ -> onConfirm(checked) }
            .setNegativeButton(android.R.string.cancel) { _, _ -> onCancel?.invoke() }
            .setOnCancelListener { onCancel?.invoke() }
            .show()
    }

    private fun showExportModuleDialog(ctx: Context, onConfirm: (Set<BackupModule>) -> Unit) {
        val modules = BackupModule.entries
        val checked = BooleanArray(modules.size) { modules[it] in BackupModule.defaultExport }
        showModuleSelectionDialog(
            ctx = ctx,
            titleRes = R.string.export_user_data,
            message = ctx.getString(R.string.export_user_data_tips),
            labels = modules.map { moduleLabel(ctx, it, null) },
            checked = checked,
        ) { result ->
            val selected = modules.filterIndexed { index, _ -> result[index] }.toSet()
            if (selected.isEmpty()) {
                Toast.makeText(ctx, R.string.backup_module_none_selected, Toast.LENGTH_SHORT).show()
            } else {
                onConfirm(selected)
            }
        }
    }

    private fun showImportModuleDialog(ctx: Context, cacheFile: File, info: UserDataBackupManager.BackupInfo) {
        val available = BackupModule.entries.filter { it in info.modules }
        if (available.isEmpty()) {
            cacheFile.delete()
            lifecycleScope.launch {
                ctx.importErrorDialog(R.string.import_empty_backup)
            }
            return
        }
        val checked = BooleanArray(available.size) { available[it] in BackupModule.defaultImport }
        val labels = available.map { module ->
            moduleLabel(ctx, module, info.modules[module])
        }.toTypedArray()
        val tips = ctx.getString(R.string.import_choose_modules_tips) +
            if (info.legacy) "\n" + ctx.getString(R.string.import_legacy_tips) else ""
        showModuleSelectionDialog(
            ctx = ctx,
            titleRes = R.string.import_choose_modules,
            message = tips,
            labels = labels.toList(),
            checked = checked,
            onCancel = { cacheFile.delete() },
        ) { result ->
            val selected = available.filterIndexed { index, _ -> result[index] }.toSet()
            if (selected.isEmpty()) {
                Toast.makeText(ctx, R.string.backup_module_none_selected, Toast.LENGTH_SHORT).show()
                cacheFile.delete()
            } else {
                showImportModeDialog(ctx, cacheFile, selected)
            }
        }
    }

    private fun showImportModeDialog(ctx: Context, cacheFile: File, modules: Set<BackupModule>) {
        val modeLabels = arrayOf(
            ctx.getString(R.string.import_mode_merge),
            ctx.getString(R.string.import_mode_overwrite)
        )
        var choice = 0
        AlertDialog.Builder(ctx)
            .setTitle(R.string.import_mode_title)
            .setSingleChoiceItems(modeLabels, choice) { _, which -> choice = which }
            .setPositiveButton(R.string.import_confirm) { _, _ ->
                val mode = if (choice == 0) ImportMode.MERGE else ImportMode.OVERWRITE
                performImport(ctx, cacheFile, modules, mode)
            }
            .setNegativeButton(android.R.string.cancel) { _, _ -> cacheFile.delete() }
            .setOnCancelListener { cacheFile.delete() }
            .show()
    }

    private fun performImport(
        ctx: Context,
        cacheFile: File,
        modules: Set<BackupModule>,
        mode: ImportMode,
    ) {
        lifecycleScope.withLoadingDialog(ctx) {
            withContext(NonCancellable + Dispatchers.IO) {
                try {
                    UserDataBackupManager.import(cacheFile.inputStream(), modules, mode).getOrThrow()
                    cacheFile.delete()
                    lifecycleScope.launch(NonCancellable + Dispatchers.Main) {
                        delay(400L)
                        AppUtil.exit()
                    }
                    withContext(Dispatchers.Main) {
                        AppUtil.showRestartNotification(ctx)
                        Toast.makeText(ctx, R.string.user_data_imported, Toast.LENGTH_SHORT).show()
                    }
                } catch (e: Exception) {
                    ctx.importErrorDialog(e)
                }
            }
        }
    }
}
