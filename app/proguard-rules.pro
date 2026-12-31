-keepattributes SourceFile,LineNumberTable,Signature,*Annotation*,InnerClasses,EnclosingMethod

-keep @kotlinx.serialization.Serializable class io.github.soramaru.gitdock.** { *; }
-keep class io.github.soramaru.gitdock.**$$serializer { *; }
-if @kotlinx.serialization.Serializable class io.github.soramaru.gitdock.**
-keep class io.github.soramaru.gitdock.<1>$Companion { *; }

-keep @androidx.room.Database class io.github.soramaru.gitdock.** { *; }
-keep @androidx.room.Dao interface io.github.soramaru.gitdock.** { *; }
-keep @androidx.room.Entity class io.github.soramaru.gitdock.** { *; }
-keep class io.github.soramaru.gitdock.data.local.GitDockDatabase_Impl { *; }

-keep class io.github.soramaru.gitdock.data.worker.UpdateCheckWorker {
    public <init>(android.content.Context, androidx.work.WorkerParameters);
}
-keep class io.github.soramaru.gitdock.data.install.ShizukuInstallerService { *; }
-keep interface io.github.soramaru.gitdock.data.install.IShizukuInstaller { *; }
-keep class io.github.soramaru.gitdock.data.install.IShizukuInstaller$* { *; }
-keep class rikka.shizuku.** { *; }

-dontwarn org.conscrypt.**
-dontwarn org.bouncycastle.**
-dontwarn org.openjsse.**
-dontwarn javax.annotation.**
