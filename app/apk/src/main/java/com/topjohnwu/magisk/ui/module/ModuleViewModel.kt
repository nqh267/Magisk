package com.topjohnwu.magisk.ui.module

import android.net.Uri
import androidx.databinding.Bindable
import androidx.lifecycle.MutableLiveData
import com.topjohnwu.magisk.BR
import com.topjohnwu.magisk.MainDirections
import com.topjohnwu.magisk.R
import com.topjohnwu.magisk.arch.AsyncLoadViewModel
import com.topjohnwu.magisk.core.Const
import com.topjohnwu.magisk.core.Info
import com.topjohnwu.magisk.core.base.ContentResultCallback
import com.topjohnwu.magisk.core.model.module.LocalModule
import com.topjohnwu.magisk.core.model.module.OnlineModule
import com.topjohnwu.magisk.databinding.MergeObservableList
import com.topjohnwu.magisk.databinding.RvItem
import com.topjohnwu.magisk.databinding.bindExtra
import com.topjohnwu.magisk.databinding.diffList
import com.topjohnwu.magisk.databinding.set
import com.topjohnwu.magisk.dialog.LocalModuleInstallDialog
import com.topjohnwu.magisk.dialog.OnlineModuleInstallDialog
import com.topjohnwu.magisk.events.GetContentEvent
import com.topjohnwu.magisk.events.SnackbarEvent
import androidx.lifecycle.viewModelScope
import com.topjohnwu.magisk.core.AppContext
import com.topjohnwu.magisk.core.di.ServiceLocator
import com.topjohnwu.superuser.Shell
import java.io.File
import com.topjohnwu.magisk.utils.AutoHideRootHelper
import com.topjohnwu.magisk.view.TextItem
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import org.json.JSONObject
import java.net.HttpURLConnection
import java.net.URL
import kotlinx.coroutines.withContext
import kotlinx.parcelize.Parcelize
import com.topjohnwu.magisk.core.R as CoreR

class ModuleViewModel : AsyncLoadViewModel() {

    val bottomBarBarrierIds = intArrayOf(R.id.module_update, R.id.module_remove)

    private val itemsInstalled = diffList<LocalModuleRvItem>()

    val items = MergeObservableList<RvItem>()
    val extraBindings = bindExtra {
        it.put(BR.viewModel, this)
    }

    val data get() = uri

    @get:Bindable
    var loading = true
        private set(value) = set(value, field, { field = it }, BR.loading)

    override suspend fun doLoadWork() {
        loading = true
        val moduleLoaded = Info.env.isActive &&
                withContext(Dispatchers.IO) { LocalModule.loaded() }
        if (moduleLoaded) {
            loadInstalled()
            if (items.isEmpty()) {
                items.insertItem(InstallModule)
                    .insertItem(TextItem(CoreR.string.auto_hide_section_title))
                    .insertItem(AutoHideSyncItem(isAutoHideSuiteInstalled()))
                    .insertItem(
                        AutoHideModuleItem(
                            "rezygisk",
                            "ReZygisk (Auto Hide Root)",
                            "Zygisk mở nguồn - Android 7+ & arm64/v7a",
                            "PerformanC/ReZygisk"
                        )
                    )
                    .insertItem(
                        AutoHideModuleItem(
                            "hma-oss",
                            "HMA-OSS (Hide My Applist)",
                            "Ẩn danh sách app cấp root qua Zygisk",
                            "frknkrc44/HMA-OSS"
                        )
                    )
                    .insertItem(
                        AutoHideModuleItem(
                            "integrity-box",
                            "Integrity-Box",
                            "Hỗ trợ Play Integrity & TrickyStore",
                            "MeowDump/Integrity-Box"
                        )
                    )
                    .insertList(itemsInstalled)
            }
        }
        loading = false
        loadUpdateInfo()
    }

    override fun onNetworkChanged(network: Boolean) = startLoading()

    private suspend fun loadInstalled() {
        withContext(Dispatchers.Default) {
            val installed = LocalModule.installed().map { LocalModuleRvItem(it) }
            itemsInstalled.update(installed)
        }
    }

    private suspend fun loadUpdateInfo() {
        withContext(Dispatchers.IO) {
            itemsInstalled.forEach {
                if (it.item.fetch())
                    it.fetchedUpdateInfo()
            }
        }
    }



    private val autoHideRepos = listOf(
        "rezygisk" to "PerformanC/ReZygisk",
        "hma_oss" to "frknkrc44/HMA-OSS",
        "integrity_box" to "MeowDump/Integrity-Box"
    )

    private fun isAutoHideSuiteInstalled(): Boolean {
        val ids = itemsInstalled.map { it.item.id.lowercase() }
        return ids.any { it.contains("rezygisk") || it.contains("zygisk") } ||
            ids.any { it.contains("hma") } ||
            ids.any { it.contains("integrity") }
    }

    fun oneTapAutoHidePressed(item: AutoHideSyncItem) {
        if (item.busy) return
        if (item.installed) {
            item.busy = true
            viewModelScope.launch {
                withContext(Dispatchers.IO) {
                    for (mod in itemsInstalled) {
                        val id = mod.item.id.lowercase()
                        if (id.contains("rezygisk") || id.contains("hma") || id.contains("integrity")) {
                            mod.item.remove = true
                        }
                    }
                    Shell.cmd(
                        "rm -rf /data/adb/modules/rezygisk /data/adb/modules/hma_oss /data/adb/modules/HMA-OSS /data/adb/modules/integrity_box /data/adb/modules/Integrity-Box"
                    ).exec()
                }
                loadInstalled()
                item.installed = false
                item.busy = false
                SnackbarEvent(CoreR.string.auto_hide_removed_done).publish()
            }
            return
        }

        if (Info.isConnected.value != true) {
            SnackbarEvent(CoreR.string.no_connection).publish()
            return
        }
        item.busy = true
        SnackbarEvent(CoreR.string.auto_hide_installing).publish()
        viewModelScope.launch {
            val ok = withContext(Dispatchers.IO) {
                AutoHideRootHelper.ensureAntiBootloop()
                var allOk = true
                for ((id, repo) in autoHideRepos) {
                    val zipFile = downloadLatestReleaseZip(id, repo)
                    if (zipFile != null) {
                        val res = Shell.cmd("magisk --install-module '${zipFile.absolutePath}'").exec()
                        zipFile.delete()
                        if (!res.isSuccess) allOk = false
                    } else {
                        allOk = false
                    }
                }
                AutoHideRootHelper.syncHmaConfig(ServiceLocator.policyDB)
                allOk
            }
            loadInstalled()
            item.installed = isAutoHideSuiteInstalled()
            item.busy = false
            SnackbarEvent(if (ok) CoreR.string.auto_hide_installed_done else CoreR.string.auto_hide_fetch_failed).publish()
        }
    }

    private fun downloadLatestReleaseZip(id: String, githubRepo: String): File? {
        return runCatching {
            val conn = URL("https://api.github.com/repos/$githubRepo/releases/latest")
                .openConnection() as HttpURLConnection
            conn.setRequestProperty("Accept", "application/vnd.github+json")
            conn.setRequestProperty("User-Agent", "MagiskCustom")
            conn.connectTimeout = 10000
            conn.readTimeout = 15000
            val body = conn.inputStream.bufferedReader().use { it.readText() }
            val json = JSONObject(body)
            val assets = json.optJSONArray("assets") ?: return null
            var zipUrl: String? = null
            for (i in 0 until assets.length()) {
                val asset = assets.getJSONObject(i)
                val name = asset.optString("name")
                if (name.endsWith(".zip", ignoreCase = true)) {
                    zipUrl = asset.getString("browser_download_url")
                    break
                }
            }
            zipUrl ?: return null
            val outFile = File(AppContext.cacheDir, "${id}_autohide.zip")
            URL(zipUrl).openStream().use { input ->
                outFile.outputStream().use { output -> input.copyTo(output) }
            }
            outFile
        }.getOrNull()
    }

    fun syncAutoHidePressed() {
        viewModelScope.launch {
            AutoHideRootHelper.ensureAntiBootloop()
            AutoHideRootHelper.syncHmaConfig(ServiceLocator.policyDB)
            SnackbarEvent(CoreR.string.auto_hide_sync_done).publish()
        }
    }

    fun installAutoHideModule(item: AutoHideModuleItem) {
        if (Info.isConnected.value != true) {
            SnackbarEvent(CoreR.string.no_connection).publish()
            return
        }
        SnackbarEvent(CoreR.string.auto_hide_fetching).publish()
        viewModelScope.launch {
            val module = withContext(Dispatchers.IO) {
                runCatching {
                    val conn = URL("https://api.github.com/repos/${item.githubRepo}/releases/latest")
                        .openConnection() as HttpURLConnection
                    conn.setRequestProperty("Accept", "application/vnd.github+json")
                    conn.setRequestProperty("User-Agent", "HideMagisk")
                    conn.connectTimeout = 10000
                    conn.readTimeout = 10000
                    val body = conn.inputStream.bufferedReader().use { it.readText() }
                    val json = JSONObject(body)
                    val tag = json.optString("tag_name", "latest")
                    val assets = json.optJSONArray("assets") ?: return@runCatching null
                    var zipUrl: String? = null
                    for (i in 0 until assets.length()) {
                        val asset = assets.getJSONObject(i)
                        val name = asset.optString("name")
                        if (name.endsWith(".zip", ignoreCase = true)) {
                            zipUrl = asset.getString("browser_download_url")
                            break
                        }
                    }
                    zipUrl?.let {
                        OnlineModule(
                            id = item.id,
                            name = item.title,
                            version = tag,
                            versionCode = 1,
                            zipUrl = it,
                            changelog = ""
                        )
                    }
                }.getOrNull()
            }
            if (module != null) {
                withExternalRW { OnlineModuleInstallDialog(module).show() }
            } else {
                SnackbarEvent(CoreR.string.auto_hide_fetch_failed).publish()
            }
        }
    }

    fun downloadPressed(item: OnlineModule?) =
        if (item != null && Info.isConnected.value == true) {
            withExternalRW { OnlineModuleInstallDialog(item).show() }
        } else {
            SnackbarEvent(CoreR.string.no_connection).publish()
        }

    fun installPressed() = withExternalRW {
        GetContentEvent("application/zip", UriCallback()).publish()
    }

    fun requestInstallLocalModule(uri: Uri, displayName: String) {
        LocalModuleInstallDialog(this, uri, displayName).show()
    }

    @Parcelize
    class UriCallback : ContentResultCallback {
        override fun onActivityResult(result: Uri) {
            uri.value = result
        }
    }

    fun runAction(id: String, name: String) {
        MainDirections.actionActionFragment(id, name).navigate()
    }

    companion object {
        private val uri = MutableLiveData<Uri?>()
    }
}
