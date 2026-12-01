package com.youyousu.homeyouyou

import android.app.Application
import android.system.Os
import androidx.lifecycle.ViewModelProvider
import androidx.lifecycle.ViewModelStore
import androidx.lifecycle.ViewModelStoreOwner
import coil.Coil
import coil.ImageLoader
import coil.map.Mapper
import coil.request.Options
import android.content.pm.ApplicationInfo
import android.content.pm.PackageInfo
import android.os.Build
import android.os.Process
import com.youyousu.homeyouyou.ui.util.LocaleHelper
import com.youyousu.homeyouyou.ui.util.createRootShellBuilder
import com.youyousu.homeyouyou.ui.viewmodel.ModuleViewModel
import com.youyousu.homeyouyou.ui.viewmodel.SuperUserViewModel
import com.topjohnwu.superuser.Shell
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import me.zhanghai.android.appiconloader.coil.AppIconFetcher
import me.zhanghai.android.appiconloader.coil.AppIconKeyer
import okhttp3.Cache
import okhttp3.OkHttpClient
import java.io.File
import java.util.*

lateinit var ksuApp: KernelSUApplication

class KernelSUApplication : Application(), ViewModelStoreOwner {

    lateinit var okhttpClient: OkHttpClient
    private val appViewModelStore by lazy { ViewModelStore() }

    override fun onCreate() {
        super.onCreate()
        LocaleHelper.migrateLegacyLocale(this)
        ksuApp = this
        Shell.setDefaultBuilder(createRootShellBuilder(true))
        Shell.enableVerboseLogging = BuildConfig.DEBUG

        val context = this
        val iconSize = resources.getDimensionPixelSize(android.R.dimen.app_icon_size)
        Coil.setImageLoader(
            ImageLoader.Builder(context)
                .components {
                    add(OtherUserIconMapper())
                    add(AppIconKeyer())
                    add(AppIconFetcher.Factory(iconSize, false, context))
                }
                .build()
        )

        val webroot = File(dataDir, "webroot")
        if (!webroot.exists()) {
            webroot.mkdir()
        }

        // Provide working env for rust's temp_dir()
        Os.setenv("TMPDIR", cacheDir.absolutePath, true)

        okhttpClient =
            OkHttpClient.Builder().cache(Cache(File(cacheDir, "okhttp"), 10 * 1024 * 1024))
                .addInterceptor { block ->
                    block.proceed(
                        block.request().newBuilder()
                            .header("User-Agent", "KernelSU-Next/${BuildConfig.VERSION_CODE}")
                            .header("Accept-Language", Locale.getDefault().toLanguageTag()).build()
                    )
                }.build()
    }

    override val viewModelStore: ViewModelStore
        get() = appViewModelStore


}

/**
 * 其他用户（如用户 10）的应用，图标改用当前用户的 uid 加载。
 * AppIconLoader 会按 uid 查用户序列号、加用户角标，管理器对不在同一个 profile 组的
 * 用户没有权限，图标就加载失败（同 tiann/KernelSU#3240）。同一个 apk 在各用户里图标一样，
 * 用户由超级用户页的标签区分。
 */
private class OtherUserIconMapper : Mapper<PackageInfo, PackageInfo> {
    private val currentUser = Process.myUid() / 100000

    override fun map(data: PackageInfo, options: Options): PackageInfo? {
        val ai = data.applicationInfo ?: return null
        if (ai.uid / 100000 == currentUser) return null
        return PackageInfo().apply {
            packageName = data.packageName
            @Suppress("DEPRECATION")
            versionCode = data.versionCode
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) longVersionCode = data.longVersionCode
            applicationInfo = ApplicationInfo(ai).apply {
                uid = currentUser * 100000 + ai.uid % 100000
            }
        }
    }
}
