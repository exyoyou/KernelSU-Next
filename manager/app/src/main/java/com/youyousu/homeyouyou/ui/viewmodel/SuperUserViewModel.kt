package com.youyousu.homeyouyou.ui.viewmodel

import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.content.ServiceConnection
import android.content.pm.ApplicationInfo
import android.content.pm.PackageInfo
import android.os.IBinder
import android.os.Parcelable
import android.os.SystemClock
import android.util.Log
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.core.content.edit
import android.graphics.drawable.Drawable
import androidx.lifecycle.ViewModel
import com.youyousu.homeyouyou.IKsuInterface
import com.youyousu.homeyouyou.Natives
import com.youyousu.homeyouyou.ksuApp
import com.youyousu.homeyouyou.ui.KsuService
import com.youyousu.homeyouyou.ui.util.HanziToPinyin
import com.topjohnwu.superuser.ipc.RootService
import com.topjohnwu.superuser.Shell
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.withContext
import kotlinx.parcelize.Parcelize
import java.text.Collator
import java.util.*
import kotlin.coroutines.resume
import kotlin.coroutines.suspendCoroutine

class SuperUserViewModel : ViewModel() {

    private var ksuConnection: ServiceConnection? = null

    companion object {
        private const val TAG = "SuperUserViewModel"
        const val WEBVIEW_ZYGOTE_UID = 1053
        const val WEBVIEW_ZYGOTE_PROFILE_KEY = "webview_zygote"

        var apps by mutableStateOf<List<AppInfo>>(emptyList())

        @JvmStatic
        fun getAppIconDrawable(context: Context, packageName: String): Drawable? {
            val appDetail = apps.find { it.packageName == packageName }
            return appDetail?.packageInfo?.applicationInfo?.loadIcon(context.packageManager)
        }
        private var profileOverrides by mutableStateOf<Map<String, Natives.Profile>>(emptyMap())

        const val PER_USER_RANGE = 100000

        // 管理器自己所在的用户，没有多用户时只显示它
        val currentUserId: Int = android.os.Process.myUid() / PER_USER_RANGE

        // 设备上的全部用户（id 和名称），由 KsuService 提供
        var users by mutableStateOf<List<UserEntry>>(emptyList())
            private set
    }

    data class UserEntry(val id: Int, val name: String?)

    // 当前选中的用户标签
    var selectedUserId by mutableStateOf(currentUserId)

    @Parcelize
    data class AppInfo(
        val label: String,
        val packageInfo: PackageInfo,
        val profile: Natives.Profile?,
        val profileKey: String = packageInfo.packageName ?: "",
        val special: Boolean = false,
    ) : Parcelable {
        val packageName: String
            get() = packageInfo.packageName ?: ""

        val displayIdentifier: String
            get() = if (special) profileKey else packageName

        val uid: Int
            get() = packageInfo.applicationInfo!!.uid

        val userId: Int
            get() = uid / PER_USER_RANGE

        val isWebViewZygote: Boolean
            get() = special && uid == WEBVIEW_ZYGOTE_UID

        val allowSu: Boolean
            get() = !isWebViewZygote && profile != null && profile.allowSu

        val hasCustomProfile: Boolean
            get() {
                if (profile == null) {
                    return false
                }

                return if (isWebViewZygote) {
                    !profile.nonRootUseDefault
                } else if (profile.allowSu) {
                    !profile.rootUseDefault
                } else {
                    !profile.nonRootUseDefault
                }
            }
    }

    private val prefs = ksuApp.getSharedPreferences("settings", Context.MODE_PRIVATE)!!

    var search by mutableStateOf("")
    var showSystemApps by mutableStateOf(prefs.getBoolean("show_system_apps", false))
        private set
    var isRefreshing by mutableStateOf(false)
        private set

    fun updateShowSystemApps(newValue: Boolean) {
        showSystemApps = newValue
        prefs.edit { putBoolean("show_system_apps", newValue) }
    }

    private val sortedList by derivedStateOf {
        val comparator = compareBy<AppInfo> {
            when {
                it.profile != null && it.profile.allowSu -> 0
                it.profile != null && (
                        if (it.profile.allowSu) !it.profile.rootUseDefault else !it.profile.nonRootUseDefault
                        ) -> 1

                else -> 2
            }
        }.then(compareBy(Collator.getInstance(Locale.getDefault()), AppInfo::label))
        apps.sortedWith(comparator).also {
            isRefreshing = false
        }
    }

    val appList by derivedStateOf {
        sortedList.map { app ->
            profileOverrides["${app.displayIdentifier}#${app.uid}"]?.let { app.copy(profile = it) } ?: app
        }.filter {
            // 只有一个用户时不分标签，全部显示
            users.size <= 1 || it.userId == selectedUserId
        }.filter {
            it.label.contains(search, true) || it.displayIdentifier.contains(
                search,
                true
            ) || HanziToPinyin.getInstance()
                .toPinyinString(it.label).contains(search, true)
        }.filter {
            it.uid == 2000 // Always show shell
                    || it.special
                    || showSystemApps || it.packageInfo.applicationInfo!!.flags.and(ApplicationInfo.FLAG_SYSTEM) == 0
        }
    }

    // 同一个包可能装在多个用户里（uid 不同），缓存按“包名#uid”区分
    fun updateAppProfile(packageName: String, uid: Int, newProfile: Natives.Profile) {
        profileOverrides = profileOverrides.toMutableMap().apply {
            put("$packageName#$uid", newProfile)
        }
    }

    private suspend inline fun connectKsuService(
        crossinline onDisconnect: () -> Unit = {}
    ): Pair<IBinder, ServiceConnection> = suspendCancellableCoroutine { cont ->
        val connection = object : ServiceConnection {
            override fun onServiceDisconnected(name: ComponentName?) {
                onDisconnect()
            }

            override fun onServiceConnected(name: ComponentName?, binder: IBinder?) {
                if (cont.isActive) {
                    cont.resume(binder as IBinder to this)
                }
            }
        }

        ksuConnection = connection

        val intent = Intent(ksuApp, KsuService::class.java)

        val task = RootService.bindOrTask(
            intent,
            Shell.EXECUTOR,
            connection,
        )
        task?.let { it1 -> Shell.getShell().execTask(it1) }
    }

    private fun stopKsuService() {
        val intent = Intent(ksuApp, KsuService::class.java)
        ksuConnection?.let { RootService.unbind(it) }
        ksuConnection = null
        RootService.stop(intent)
    }

    val fetchMutex = Mutex()
    suspend fun fetchAppList() {
        fetchMutex.withLock {

            isRefreshing = true

            try {
                if (!Shell.getShell().isRoot) {
                    throw IllegalStateException("Root access is required")
                }

                val start = SystemClock.elapsedRealtime()

                val (binder, _) = connectKsuService {
                    Log.w(TAG, "KsuService disconnected")
                }

                withContext(Dispatchers.IO) {
                    val pm = ksuApp.packageManager
                    val service = IKsuInterface.Stub.asInterface(binder)
                    val allPackages = service.getPackages(0)

                    users = try {
                        val ids = service.userIds
                        val names = service.userNames
                        ids.mapIndexed { i, id -> UserEntry(id, names.getOrNull(i)?.ifEmpty { null }) }
                    } catch (e: Exception) {
                        Log.w(TAG, "get users failed", e)
                        emptyList()
                    }
                    if (users.isNotEmpty() && users.none { it.id == selectedUserId }) {
                        selectedUserId = currentUserId
                    }

                    val packages = allPackages.list

                    apps = packages.filter {
                        val ai = it.applicationInfo ?: return@filter false
                        ai.uid != WEBVIEW_ZYGOTE_UID
                    }.map {
                        val appInfo = it.applicationInfo!!
                        val uid = appInfo.uid
                        val profile = Natives.getAppProfile(it.packageName, uid)
                        AppInfo(
                            label = appInfo.loadLabel(pm).toString(),
                            packageInfo = it,
                            profile = profile,
                        )
                    }.toMutableList().apply {
                        val systemInfo = ApplicationInfo(pm.getApplicationInfo("android", 0)).apply {
                            uid = WEBVIEW_ZYGOTE_UID
                        }
                        val placeholder = PackageInfo().apply {
                            packageName = ""
                            applicationInfo = systemInfo
                        }
                        add(
                            AppInfo(
                                label = "WebView Zygote",
                                packageInfo = placeholder,
                                profile = Natives.getAppProfile(
                                    WEBVIEW_ZYGOTE_PROFILE_KEY,
                                    WEBVIEW_ZYGOTE_UID
                                ),
                                profileKey = WEBVIEW_ZYGOTE_PROFILE_KEY,
                                special = true,
                            )
                        )
                    }
                }
                Log.i(TAG, "load cost: ${SystemClock.elapsedRealtime() - start}")
            } catch (e: Exception) {
                Log.e(TAG, "fetchAppList failed", e)
                isRefreshing = false
            } finally {
                withContext(Dispatchers.Main) { stopKsuService() }
            }
        }
    }
}
