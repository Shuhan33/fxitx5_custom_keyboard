/*
 * SPDX-License-Identifier: LGPL-2.1-or-later
 * SPDX-FileCopyrightText: Copyright 2026 Shuhan Lei
 */
package fcitx5.slei.ui

import android.content.Intent
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.widget.Toast
import androidx.activity.result.ActivityResultLauncher
import androidx.activity.result.contract.ActivityResultContracts
import androidx.appcompat.app.AlertDialog
import androidx.documentfile.provider.DocumentFile
import androidx.fragment.app.activityViewModels
import androidx.lifecycle.lifecycleScope
import androidx.preference.Preference
import fcitx5.slei.stats.InputStatsManager
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import org.fcitx.fcitx5.android.R
import org.fcitx.fcitx5.android.daemon.FcitxDaemon
import org.fcitx.fcitx5.android.data.UserDataManager
import org.fcitx.fcitx5.android.ui.common.PaddingPreferenceFragment
import org.fcitx.fcitx5.android.ui.common.withLoadingDialog
import org.fcitx.fcitx5.android.ui.main.MainViewModel
import org.fcitx.fcitx5.android.utils.AppUtil
import org.fcitx.fcitx5.android.utils.addCategory
import org.fcitx.fcitx5.android.utils.addPreference
import org.fcitx.fcitx5.android.utils.buildDocumentsProviderIntent
import org.fcitx.fcitx5.android.utils.buildPrimaryStorageIntent
import org.fcitx.fcitx5.android.utils.formatDateTime
import org.fcitx.fcitx5.android.utils.importErrorDialog
import org.fcitx.fcitx5.android.utils.iso8601UTCDateTime
import org.fcitx.fcitx5.android.utils.queryFileName
import org.fcitx.fcitx5.android.utils.toast
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

/** 「备份与恢复」：设置、词库和输入统计的导出与导入。 */
class SleiBackupFragment : PaddingPreferenceFragment() {

    private val viewModel: MainViewModel by activityViewModels()

    private var exportTimestamp = System.currentTimeMillis()

    private var exportOptions = UserDataManager.ExportOptions()

    private lateinit var userDataExportLauncher: ActivityResultLauncher<String>

    private lateinit var userDataImportLauncher: ActivityResultLauncher<String>

    private var directoryPreference: Preference? = null

    private val prefs by lazy {
        androidx.preference.PreferenceManager.getDefaultSharedPreferences(requireContext())
    }

    private val exportLauncher = registerForActivityResult(
        ActivityResultContracts.CreateDocument("application/json")
    ) { uri -> uri?.let(::exportTo) }

    private val importLauncher = registerForActivityResult(
        ActivityResultContracts.OpenDocument()
    ) { uri ->
        if (uri == null) return@registerForActivityResult
        AlertDialog.Builder(requireContext())
            .setTitle(R.string.slei_stats_import)
            .setItems(arrayOf(getString(R.string.slei_stats_merge), getString(R.string.slei_stats_replace))) { _, which ->
                importFrom(uri, merge = which == 0)
            }
            .setNegativeButton(android.R.string.cancel, null)
            .show()
    }

    private val directoryLauncher = registerForActivityResult(
        ActivityResultContracts.OpenDocumentTree()
    ) { uri ->
        if (uri == null) return@registerForActivityResult
        runCatching {
            requireContext().contentResolver.takePersistableUriPermission(
                uri,
                Intent.FLAG_GRANT_READ_URI_PERMISSION or Intent.FLAG_GRANT_WRITE_URI_PERMISSION
            )
            prefs.edit().putString(BACKUP_TREE_KEY, uri.toString()).apply()
        }.onFailure(::showError)
        refreshDirectorySummary()
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        userDataImportLauncher =
            registerForActivityResult(ActivityResultContracts.GetContent()) { uri ->
                if (uri == null) return@registerForActivityResult
                val ctx = requireContext()
                val cr = ctx.contentResolver
                lifecycleScope.withLoadingDialog(ctx) {
                    val name = cr.queryFileName(uri) ?: return@withLoadingDialog
                    if (!name.endsWith(".zip")) {
                        ctx.importErrorDialog(R.string.exception_user_data_filename, name)
                        return@withLoadingDialog
                    }
                    try {
                        // stop fcitx before overwriting files
                        FcitxDaemon.stopFcitx()
                        val metadata = withContext(Dispatchers.IO) {
                            val inputStream = cr.openInputStream(uri)!!
                            UserDataManager.import(inputStream).getOrThrow()
                        }
                        AppUtil.showRestartNotification(ctx)
                        val exportTime = formatDateTime(metadata.exportTime)
                        ctx.toast(getString(R.string.user_data_imported, exportTime))
                        // delay exit to ensure Notification and Toast has been created
                        lifecycleScope.launch {
                            delay(400L)
                            AppUtil.exit()
                        }
                    } catch (e: Exception) {
                        // restart fcitx in case importing failed
                        FcitxDaemon.startFcitx()
                        ctx.importErrorDialog(e)
                    }
                }
            }
        userDataExportLauncher =
            registerForActivityResult(ActivityResultContracts.CreateDocument("application/zip")) { uri ->
                if (uri == null) return@registerForActivityResult
                val ctx = requireContext()
                lifecycleScope.withLoadingDialog(ctx) {
                    try {
                        withContext(Dispatchers.IO) {
                            val outputStream = ctx.contentResolver.openOutputStream(uri)!!
                            UserDataManager.export(outputStream, exportTimestamp, exportOptions).getOrThrow()
                        }
                    } catch (e: Exception) {
                        e.printStackTrace()
                        ctx.toast(e)
                    }
                }
            }
    }

    override fun onCreatePreferences(savedInstanceState: Bundle?, rootKey: String?) {
        val ctx = requireContext()
        preferenceScreen = preferenceManager.createPreferenceScreen(ctx).apply {
            addCategory(R.string.settings_section_all_data) {
                addPreference(R.string.export_user_data) {
                    val labels = arrayOf(
                        getString(R.string.export_include_clipboard),
                        getString(R.string.export_include_emails),
                        getString(R.string.export_include_sync_credentials)
                    )
                    val checked = BooleanArray(labels.size)
                    AlertDialog.Builder(ctx)
                        .setTitle(R.string.export_include_title)
                        .setMultiChoiceItems(labels, checked) { _, which, isChecked ->
                            checked[which] = isChecked
                        }
                        .setPositiveButton(R.string.export_user_data) { _, _ ->
                            startExport(
                                UserDataManager.ExportOptions(
                                    clipboard = checked[0],
                                    learnedEmails = checked[1],
                                    syncCredentials = checked[2]
                                )
                            )
                        }
                        .setNegativeButton(android.R.string.cancel, null)
                        .show()
                }
                addPreference(R.string.import_user_data) {
                    AlertDialog.Builder(ctx)
                        .setIconAttribute(android.R.attr.alertDialogIcon)
                        .setTitle(R.string.import_user_data)
                        .setMessage(R.string.confirm_import_user_data)
                        .setPositiveButton(android.R.string.ok) { _, _ ->
                            userDataImportLauncher.launch("application/zip")
                        }
                        .setNegativeButton(android.R.string.cancel, null)
                        .show()
                }
                addPreference(
                    R.string.browse_user_data_dir,
                    onClick = {
                        try {
                            ctx.startActivity(buildDocumentsProviderIntent())
                        } catch (e: Exception) {
                            ctx.toast(e)
                        }
                    },
                    onLongClick = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) ({
                        try {
                            ctx.startActivity(buildPrimaryStorageIntent())
                        } catch (e: Exception) {
                            ctx.toast(e)
                        }
                    }) else null
                )
            }
            addCategory(R.string.settings_stats) {
                addPreference(R.string.slei_stats_export) { exportStats() }
                addPreference(R.string.slei_stats_import) {
                    importLauncher.launch(arrayOf("application/json", "text/json", "text/plain"))
                }
                directoryPreference = Preference(ctx).apply {
                    setTitle(R.string.slei_backup_directory)
                    setOnPreferenceClickListener {
                        directoryLauncher.launch(selectedTreeUri())
                        true
                    }
                }.also { addPreference(it) }
            }
        }
        refreshDirectorySummary()
    }

    private fun startExport(options: UserDataManager.ExportOptions) {
        lifecycleScope.withLoadingDialog(requireContext()) {
            viewModel.fcitx.runOnReady {
                save()
            }
            exportOptions = options
            exportTimestamp = System.currentTimeMillis()
            userDataExportLauncher.launch("fcitx5-android_${iso8601UTCDateTime(exportTimestamp)}.zip")
        }
    }

    private fun exportStats() {
        val tree = selectedTreeUri()?.let { DocumentFile.fromTreeUri(requireContext(), it) }
        if (tree?.canWrite() == true) {
            val name = exportFileName()
            val file = tree.createFile("application/json", name)
            if (file != null) exportTo(file.uri) else showError(IllegalStateException(getString(R.string.slei_export_failed)))
        } else {
            exportLauncher.launch(exportFileName())
        }
    }

    private fun exportTo(uri: Uri) {
        lifecycleScope.launch {
            runCatching {
                requireContext().contentResolver.openOutputStream(uri, "wt")!!.use {
                    InputStatsManager.exportTo(it)
                }
            }.onSuccess {
                Toast.makeText(requireContext(), R.string.slei_export_done, Toast.LENGTH_SHORT).show()
            }.onFailure(::showError)
        }
    }

    private fun importFrom(uri: Uri, merge: Boolean) {
        lifecycleScope.launch {
            runCatching {
                requireContext().contentResolver.openInputStream(uri)!!.use {
                    InputStatsManager.importFrom(it, merge)
                }
            }.onSuccess {
                Toast.makeText(requireContext(), R.string.slei_import_done, Toast.LENGTH_SHORT).show()
            }.onFailure(::showError)
        }
    }

    private fun selectedTreeUri(): Uri? = prefs.getString(BACKUP_TREE_KEY, null)?.let(Uri::parse)

    private fun refreshDirectorySummary() {
        directoryPreference?.summary = selectedTreeUri()?.toString()
            ?: getString(R.string.slei_backup_directory_summary)
    }

    private fun showError(error: Throwable) {
        Toast.makeText(requireContext(), error.message ?: getString(R.string.unknown_error), Toast.LENGTH_LONG).show()
    }

    private fun exportFileName() = "slei-input-stats-${SimpleDateFormat("yyyyMMdd-HHmmss", Locale.ROOT).format(Date())}.json"

    private companion object {
        const val BACKUP_TREE_KEY = "slei_backup_tree_uri"
    }
}
