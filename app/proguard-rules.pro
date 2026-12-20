# 已安装的 1.0 版 WorkManager 任务会持久化 Worker 类名。升级后仍要能反射创建。
-keep class com.localalbum.scan.** extends androidx.work.ListenableWorker {
    public <init>(android.content.Context, androidx.work.WorkerParameters);
}
