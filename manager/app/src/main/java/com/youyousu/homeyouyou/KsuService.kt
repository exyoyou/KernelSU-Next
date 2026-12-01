package com.youyousu.homeyouyou.ui;

import android.content.Intent
import android.content.pm.PackageInfo
import android.content.pm.PackageManager
import android.os.IBinder
import android.os.UserHandle
import android.os.UserManager
import android.util.Log
import com.topjohnwu.superuser.ipc.RootService
import com.youyousu.homeyouyou.IKsuInterface
import rikka.parcelablelist.ParcelableListSlice

/**
 * @author weishu
 * @date 2023/4/18.
 */

class KsuService : RootService() {

    companion object {
        private const val TAG = "KsuService"
    }

    override fun onBind(intent: Intent): IBinder {
        return Stub()
    }

    // userProfiles 只含当前用户和它的工作资料，不含“设置 → 用户”里的次要用户（如用户 10）。
    // RootService 以 root 运行，可以调用隐藏 API 列出全部用户；失败时退回 userProfiles。
    // 做法同上游 tiann/KernelSU#3232（getAliveUsers，API 31+），旧系统再试 getUsers。
    // 返回 用户 id → 用户名（取不到名字时为 null），按 id 排序
    private fun getAllUsers(): Map<Int, String?> {
        val result = sortedMapOf<Int, String?>()
        val um = getSystemService(USER_SERVICE) as UserManager
        for (name in arrayOf("getAliveUsers", "getUsers")) {
            try {
                val users = um.javaClass.getMethod(name).invoke(um) as List<*>
                users.forEach { u ->
                    if (u == null) return@forEach
                    val id = u.javaClass.getField("id").getInt(u)
                    result[id] = u.javaClass.getField("name").get(u) as String?
                }
                break
            } catch (e: Throwable) {
                Log.w(TAG, "$name failed", e)
            }
        }
        for (userProfile: UserHandle in um.userProfiles) {
            result.putIfAbsent(userProfile.hashCode(), null)
        }
        return result
    }

    private fun getInstalledPackagesAll(flags: Int): ArrayList<PackageInfo> {
        val packages = ArrayList<PackageInfo>()
        for (userId in getAllUsers().keys) {
            Log.i(TAG, "getInstalledPackagesAll: $userId")
            packages.addAll(getInstalledPackagesAsUser(flags, userId))
        }
        return packages
    }

    @Suppress("UNCHECKED_CAST")
    private fun getInstalledPackagesAsUser(flags: Int, userId: Int): List<PackageInfo> {
        return try {
            val pm: PackageManager = packageManager
            val method = pm.javaClass.getDeclaredMethod(
                "getInstalledPackagesAsUser",
                Int::class.javaPrimitiveType,
                Int::class.javaPrimitiveType
            )
            method.invoke(pm, flags, userId) as List<PackageInfo>
        } catch (e: Throwable) {
            Log.e(TAG, "err", e)
            ArrayList()
        }
    }

    private inner class Stub : IKsuInterface.Stub() {
        override fun getPackages(flags: Int): ParcelableListSlice<PackageInfo> {
            val list = getInstalledPackagesAll(flags)
            Log.i(TAG, "getPackages: ${list.size}")
            return ParcelableListSlice(list)
        }

        override fun getUserIds(): IntArray = getAllUsers().keys.toIntArray()

        override fun getUserNames(): Array<String> =
            getAllUsers().values.map { it ?: "" }.toTypedArray()
    }
}