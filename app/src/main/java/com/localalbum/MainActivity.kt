package com.localalbum

import android.Manifest
import android.app.Activity
import android.content.Intent
import android.database.ContentObserver
import android.os.Build
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.provider.MediaStore
import android.provider.Settings
import androidx.core.net.toUri
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.activity.result.IntentSenderRequest
import androidx.activity.result.contract.ActivityResultContracts
import androidx.activity.viewModels
import androidx.compose.runtime.*
import androidx.lifecycle.lifecycleScope
import coil.imageLoader
import com.localalbum.ui.AlbumScreen
import com.localalbum.data.ScanConsent
import com.localalbum.ui.AlbumViewModel
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

class MainActivity : ComponentActivity() {
    private val model: AlbumViewModel by viewModels()
    private val app get() = application as AlbumApp
    private var hasAccess by mutableStateOf(false)
    private var fullAccess by mutableStateOf(false)
    private var systemAccess by mutableStateOf(false)
    private var level by mutableIntStateOf(ScanConsent.NONE)
    private var initialized by mutableStateOf(false)
    private var loadingScope: Job? = null
    private var observerRegistered = false
    private var refreshJob: Job? = null
    private val permission = registerForActivityResult(ActivityResultContracts.RequestMultiplePermissions()) {
        if (app.media.hasAccess()) approveCurrentScope(it[Manifest.permission.READ_MEDIA_IMAGES] == true)
        else refreshAccess()
    }
    private val consent = registerForActivityResult(ActivityResultContracts.StartIntentSenderForResult()) {
        model.result(it.resultCode == Activity.RESULT_OK)
    }
    private val observer = object : ContentObserver(Handler(Looper.getMainLooper())) {
        override fun onChange(selfChange: Boolean) {
            refreshJob?.cancel()
            refreshJob = lifecycleScope.launch {
                delay(800)
                if (model.busy.value || model.pending() != null) return@launch
                if (!fullAccess || !app.media.fullAccess()) refreshAccess()
                if (!hasAccess) return@launch
                // 应用移动/恢复后的主动同步可能已经完成。跳过滞后的同代通知，避免刚显示的
                // 重复组又闪回扫描状态。部分授权的可见集合可独立于代号更改，必须重新核对。
                val current = fullAccess && withContext(Dispatchers.IO) {
                    val version = app.media.checkpoint()
                    version != null && version.full && version == app.database.dao().checkpoint()
                }
                if (!current && hasAccess) app.scheduler.changed()
            }
        }
    }
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        // 多任务切换界面不要保留照片和文档预览。
        setRecentsScreenshotEnabled(false)
        enableEdgeToEdge()
        setContent {
            if (!initialized) return@setContent
            AlbumScreen(model, hasAccess, fullAccess, systemAccess,
                managePermission = {
                    startActivity(Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS, "package:$packageName".toUri()))
                },
                requestPermission = {
                    if (systemAccess && !hasAccess) approveCurrentScope(fullAccess)
                    else permission.launch(if (Build.VERSION.SDK_INT >= 34)
                            arrayOf(Manifest.permission.READ_MEDIA_IMAGES, Manifest.permission.READ_MEDIA_VISUAL_USER_SELECTED)
                        else arrayOf(Manifest.permission.READ_MEDIA_IMAGES))
                },
                execute = { request -> model.prepare(request) { intent ->
                    consent.launch(IntentSenderRequest.Builder(intent).build())
                } })
        }
    }
    override fun onStart() {
        super.onStart()
        if (!initialized) {
            loadingScope = lifecycleScope.launch {
                level = app.consent.approvedLevel()
                initialized = true
                enter()
            }
        } else enter()
    }
    private fun approveCurrentScope(requestedFull: Boolean) {
        // 权限若在点击与写盘之间扩大，必须由用户重新确认，不能默认为完整授权。
        val full = requestedFull && app.media.fullAccess()
        loadingScope?.cancel()
        loadingScope = lifecycleScope.launch {
            level = app.consent.approve(full)
            initialized = true
            enter()
        }
    }
    private fun enter() {
        refreshAccess()
        // 回到前台同步权限变化、新图和外部删除；已分析图片不会重复推理。
        if (hasAccess && model.pending() == null) lifecycleScope.launch { app.scheduler.foreground() }
        registerObserver()
    }
    private fun registerObserver() {
        if (hasAccess && !observerRegistered) {
            contentResolver.registerContentObserver(MediaStore.Images.Media.EXTERNAL_CONTENT_URI, true, observer)
            observerRegistered = true
        }
    }
    private fun refreshAccess() {
        fullAccess = app.media.fullAccess()
        systemAccess = fullAccess || app.media.hasAccess()
        hasAccess = systemAccess && ScanConsent.permits(level, fullAccess)
        if ((!fullAccess && level == ScanConsent.FULL) || (!systemAccess && level != ScanConsent.NONE)) {
            val lower = if (systemAccess) ScanConsent.SELECTED else ScanConsent.NONE
            level = lower
            lifecycleScope.launch { app.consent.limitTo(lower) }
        }
        // 系统相册选择可能已经变小。新一轮白名单就绪之前不渲染旧的标签、文件名或封面。
        if (!fullAccess) app.imageLoader.memoryCache?.clear()
        if (hasAccess) model.refreshScope(fullAccess)
        else {
            model.clearSelection()
            if (observerRegistered) {
                contentResolver.unregisterContentObserver(observer)
                observerRegistered = false
            }
        }
    }
    override fun onStop() {
        loadingScope?.cancel()
        refreshJob?.cancel()
        if (observerRegistered) { contentResolver.unregisterContentObserver(observer); observerRegistered = false }
        super.onStop()
    }
}
