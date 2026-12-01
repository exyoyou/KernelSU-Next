// IKsuInterface.aidl
package com.youyousu.homeyouyou;

import android.content.pm.PackageInfo;
import rikka.parcelablelist.ParcelableListSlice;

interface IKsuInterface {
    ParcelableListSlice<PackageInfo> getPackages(int flags);
    // 全部用户的 id 和名称（两个数组按下标对应），供超级用户页按用户分标签
    int[] getUserIds();
    String[] getUserNames();
}