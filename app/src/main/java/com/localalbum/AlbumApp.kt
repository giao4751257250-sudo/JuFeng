package com.localalbum

import android.app.Application
import androidx.room.Room
import coil.ImageLoader
import coil.ImageLoaderFactory
import com.localalbum.analysis.AnalyzerPool
import com.localalbum.data.AlbumDatabase
import com.localalbum.data.MediaReader
import com.localalbum.data.ScanConsent
import com.localalbum.scan.ScanScheduler
import com.localalbum.scan.ScanWindow
import kotlinx.coroutines.flow.MutableStateFlow
import com.localalbum.safety.SafeActions
import kotlinx.coroutines.sync.Mutex

open class AlbumApp : Application(), ImageLoaderFactory {
    val database by lazy {
        Room.databaseBuilder(this, AlbumDatabase::class.java, "album.db")
            .addMigrations(AlbumDatabase.MIGRATION_1_2, AlbumDatabase.MIGRATION_2_3).build()
    }
    open val media by lazy { MediaReader(this) }
    val consent by lazy { ScanConsent(this) }
    suspend fun mayIndex() = media.hasAccess() && ScanConsent.permits(consent.approvedLevel(), media.fullAccess())
    val analyzers by lazy { AnalyzerPool(this) }
    // 扫描与文件移动/删除互斥，防止旧快照覆盖已清理的索引。
    val operationMutex = Mutex()
    val scanWindow = MutableStateFlow<ScanWindow?>(null)
    val scheduler by lazy { ScanScheduler(this) }
    val safeActions by lazy { SafeActions(this) }
    override fun onCreate() { super.onCreate(); scheduler.periodic() }
    override fun newImageLoader() = ImageLoader.Builder(this).diskCache(null).build()
}
