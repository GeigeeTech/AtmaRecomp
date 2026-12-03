package com.ff6recomp;

import android.content.Context;
import android.content.pm.PackageManager;

final class BuildInfo {
    /** The app's logcat tag. */
    static final String LOG_TAG = "AtmaRecomp";

    private BuildInfo() {}

    static String versionName(Context c) {
        try {
            return c.getPackageManager().getPackageInfo(c.getPackageName(), 0).versionName;
        } catch (PackageManager.NameNotFoundException e) {
            return "?";
        }
    }
}
