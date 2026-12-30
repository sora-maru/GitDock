package io.github.soramaru.gitdock.data.install;

import android.os.ParcelFileDescriptor;

interface IShizukuInstaller {
    String installApk(in ParcelFileDescriptor apkFd, long apkSize) = 1;
    void destroy() = 16777114;
}
