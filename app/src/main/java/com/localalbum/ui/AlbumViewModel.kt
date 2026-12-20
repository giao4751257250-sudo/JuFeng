package com.localalbum.ui

import android.app.Application
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.SavedStateHandle
import androidx.lifecycle.viewModelScope
import androidx.work.WorkInfo
import androidx.room.withTransaction
import com.localalbum.AlbumApp
import com.localalbum.analysis.DuplicateGroup
import com.localalbum.analysis.ExactCopies
import com.localalbum.analysis.CollectionIndex
import com.localalbum.analysis.Collections
import com.localalbum.analysis.TagRules
import com.localalbum.analysis.Similarity
import com.localalbum.analysis.DateRange
import com.localalbum.analysis.Weekdays
import com.localalbum.data.Photo
import com.localalbum.data.Quarantined
import com.localalbum.data.ScanStatus
import com.localalbum.safety.ActionKind
import com.localalbum.safety.ActionRequest
import com.localalbum.scan.ScanWindow
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.delay
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.*
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlinx.coroutines.yield
import kotlinx.coroutines.sync.withLock

data class BrowseOptions(
    val range: DateRange? = null,
    val oldest: Boolean = false,
    val primaryOnly: Boolean = true,
    val weekdays: Weekdays = Weekdays.ANY
) {
    val filtering get() = range != null || weekdays != Weekdays.ANY
}
data class AlbumContent(val index: CollectionIndex = CollectionIndex(), val groups: List<DuplicateGroup> = emptyList(),
    val options: BrowseOptions = BrowseOptions(), val filtered: CollectionIndex = index,
    val groupsReady: Boolean = false, val loaded: Boolean = false, val scopeId: Long = 0L,
    val quarantine: List<Quarantined> = emptyList(), val scopeFailed: Boolean = false)
data class ScanUi(val status: ScanStatus = ScanStatus(), val active: Boolean = false)
private data class PhotoScope(val id: Long, val visible: Map<String, Long>? = null, val failed: Boolean = false)

@OptIn(ExperimentalCoroutinesApi::class)
class AlbumViewModel(application: Application, private val saved: SavedStateHandle) : AndroidViewModel(application) {
    private val app = application as AlbumApp
    private val requestedScope = MutableStateFlow(0L)
    val scopeId = requestedScope.asStateFlow()
    private val browse = MutableStateFlow(BrowseOptions(
        saved.get<Long>("fromDay")?.let { day ->
            DateRange(java.time.LocalDate.ofEpochDay(day), java.time.LocalDate.ofEpochDay(saved["toDay"] ?: day))
        }, saved["oldest"] ?: false, saved["primaryOnly"] ?: true,
        Weekdays.restore(saved["weekdays"]).normalized()))
    fun browse(options: BrowseOptions) {
        saved["fromDay"] = options.range?.start?.toEpochDay()
        saved["toDay"] = options.range?.end?.toEpochDay()
        saved["weekdays"] = options.weekdays.bits
        saved["oldest"] = options.oldest
        saved["primaryOnly"] = options.primaryOnly
        browse.value = options
    }
    private val showingDuplicates = MutableStateFlow(false)
    fun requestGroups(visible: Boolean) { showingDuplicates.value = visible }
    fun refreshScope(full: Boolean) {
        requestedScope.value = if (full) 0L else System.nanoTime()
    }
    private val scope = requestedScope.mapLatest { id ->
        if (id == 0L) PhotoScope(id) else try {
            val visible = app.media.snapshot(includeQuarantine = true).associate { it.uri to it.generation }
            PhotoScope(id, visible)
        } catch (e: CancellationException) { throw e }
        catch (_: Exception) { PhotoScope(id, emptyMap(), failed = true) }
    }.flowOn(Dispatchers.IO)
    val scan = combine(app.database.dao().observeScan(), app.scheduler.observe()) { status, work ->
        ScanUi(status ?: ScanStatus(), work.any { it.state in setOf(WorkInfo.State.RUNNING, WorkInfo.State.ENQUEUED, WorkInfo.State.BLOCKED) })
    }.stateIn(viewModelScope, SharingStarted.WhileSubscribed(5000), ScanUi())
    private val correction = MutableStateFlow(0L)
    private val rows = combine(app.scanWindow, correction) { window, _ -> window }
        .flatMapLatest { window ->
            if (window == null) app.database.invalidationTracker.createFlow("photos")
                .conflate().transform {
                    emit(app.database.dao().timeline())
                    if (scan.value.active) delay(320L)
                }
            else flow {
                // 每轮只读一次时间线，随后合并最新识别结果。用户校正会主动刷新基线。
                val timeline = ScanWindow.Timeline(app.database.dao().timeline())
                window.updates.collect { committed ->
                    emit(timeline.merge(committed))
                    delay(if (committed.isEmpty()) 160L else 550L)
                }
            }
        }.distinctUntilChanged().flowOn(Dispatchers.Default)
    private val library = combine(rows, scope, app.database.dao().observeQuarantine()) { rows, access, records ->
        val allowed = access.visible
        val visible = if (allowed == null) rows else rows.filter { allowed[it.uri] == it.generation }
        val isolated = if (allowed == null) records else records.filter { it.uri in allowed }
        AlbumContent(Collections.index(visible), loaded = true, scopeId = access.id, quarantine = isolated,
            scopeFailed = access.failed)
    }.flowOn(Dispatchers.Default)

    // 浏览时间线和分类时不建查重树，打开重复页后再在后台计算，离开页面即可取消。
    private val needGroups = combine(showingDuplicates, scan) { visible, status -> visible to status.active }
        .distinctUntilChanged()
    private val browsing = combine(library, browse) { state, options ->
        state.copy(options = options, filtered = state.index.filtered(options.range, options.oldest, options.primaryOnly, options.weekdays))
    }.flowOn(Dispatchers.Default)
    val content = combine(browsing, needGroups) { state, needed -> state to needed }
        .transformLatest { (state, mode) ->
            val (visible, scanning) = mode
            if (visible && scanning) {
                emit(state.copy(groups = ExactCopies.preview(state.index.photos)))
                return@transformLatest
            }
            emit(state)
            if (visible) {
                yield()
                val groups = withContext(Dispatchers.Default) {
                    val job = currentCoroutineContext()
                    Similarity.groups(state.index.photos) { job.ensureActive() }
                }
                emit(state.copy(groups = groups, groupsReady = true))
            }
        }.flowOn(Dispatchers.Default)
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(0L, 0L), AlbumContent())
    // 进程被系统回收后不恢复旧的勾选。Activity 旋转时 ViewModel 仍在。
    private val selection = MutableStateFlow<Map<String, String>>(emptyMap())
    val selected = selection.asStateFlow()
    val busy = MutableStateFlow(false)
    private val _messages = MutableSharedFlow<String>(extraBufferCapacity = 5)
    val messages = _messages.asSharedFlow()

    fun toggle(uri: String, version: String) {
        if (busy.value) return
        val next = selected.value.toMutableMap()
        if (next[uri] == version) next.remove(uri)
        else if (uri in next || next.size < 100) next[uri] = version
        else { message("每批最多 100 张"); return }
        selection.value = next
    }
    fun suggest(group: DuplicateGroup) {
        if (busy.value) return
        val next = selected.value.toMutableMap()
        next.remove(group.keeper.uri)
        for (photo in group.members) {
            if (photo.uri == group.keeper.uri) continue
            if (photo.uri !in next && next.size >= 100) { message("已达到每批 100 张上限"); break }
            next[photo.uri] = photo.sha256
        }
        selection.value = next
    }
    fun clearSelection() { selection.value = emptyMap() }
    fun correctCategory(photo: Photo, category: String) {
        if (!photo.analyzed || photo.sha256.isEmpty() || category != "" && category !in TagRules.categories) return
        viewModelScope.launch(Dispatchers.IO) {
            try {
                val ok = app.media.hasAccess() && app.media.unchanged(photo) &&
                    app.database.dao().correctCategory(photo.uri, photo.sha256, category) == 1
                if (ok && app.scanWindow.value != null) correction.update { it + 1 }
                message(when {
                    !ok -> "照片已变化，请重新扫描"
                    category.isBlank() -> "已恢复自动分类"
                    else -> "已归入「$category」"
                })
            } catch (e: CancellationException) { throw e }
            catch (_: Exception) { message("未能修改分类，请检查照片权限") }
        }
    }
    fun recheckText(rows: List<Photo>, scope: Long) {
        if (busy.value || scan.value.active || pending() != null || scope != scopeId.value || rows.isEmpty()) return
        busy.value = true
        viewModelScope.launch {
            try {
                val count = withContext(Dispatchers.IO) {
                    app.operationMutex.withLock {
                        if (!app.mayIndex() || scope != scopeId.value) return@withLock 0
                        val dao = app.database.dao()
                        val db = app.database
                        db.withTransaction {
                            var total = 0
                            for (part in rows.chunked(200)) {
                                val original = part.associateBy { it.uri }
                                val valid = dao.byUris(original.keys.toList()).filter { row ->
                                    row == original[row.uri] && row.recheckable
                                }
                                if (valid.isNotEmpty()) total += dao.requeueText(valid.map { it.uri })
                            }
                            total
                        }
                    }
                }
                if (count > 0) {
                    app.scheduler.resumeRequested()
                    message("已安排重新区分 $count 张")
                } else message("照片或权限已变化，请重新核对")
            } catch (e: CancellationException) { throw e }
            catch (_: Exception) { message("暂时无法重新区分，请稍后再试") }
            finally { busy.value = false }
        }
    }
    fun scan() {
        if (!app.media.fullAccess()) refreshScope(false)
        viewModelScope.launch { app.scheduler.resumeByUser() }
    }
    fun stop() { viewModelScope.launch {
        app.scheduler.pauseByUser()
        app.operationMutex.withLock {
            app.database.dao().status(scan.value.status.copy(phase = "已暂停，可继续增量扫描", running = false))
        }
    } }
    fun message(text: String) { _messages.tryEmit(text) }
    fun rememberRequest(request: ActionRequest?) {
        saved["actionKind"] = request?.kind?.name
        saved["actionUris"] = request?.let { ArrayList(it.uris) }
        saved["actionVersions"] = request?.let { ArrayList(it.versions) }
        saved["actionKeepers"] = request?.let { ArrayList(it.keepers) }
    }
    fun pending(): ActionRequest? {
        val kind = saved.get<String>("actionKind") ?: return null
        val uris = saved.get<ArrayList<String>>("actionUris") ?: return null
        val versions = saved.get<ArrayList<String>>("actionVersions") ?: return null
        return ActionRequest(ActionKind.valueOf(kind), uris, versions, saved.get<ArrayList<String>>("actionKeepers").orEmpty())
    }
    fun prepare(request: ActionRequest, launch: (android.app.PendingIntent) -> Unit) {
        if (busy.value || pending() != null) return
        busy.value = true
        viewModelScope.launch {
            try {
                val intent = app.safeActions.prepare(request)
                rememberRequest(request)
                launch(intent)
            } catch (e: CancellationException) { throw e }
            catch (e: Exception) {
                rememberRequest(null)
                clearSelection()
                message(if (e is IllegalArgumentException) e.message ?: "请重新核对所选照片" else "无法核对照片，请刷新权限和相册")
            } finally { busy.value = false }
        }
    }
    fun result(approved: Boolean) {
        val request = pending() ?: return
        if (!approved) {
            rememberRequest(null)
            message("已取消，图片未修改")
            if (!app.media.fullAccess()) refreshScope(false)
            viewModelScope.launch(Dispatchers.IO) {
                val latest = app.media.checkpoint()
                if (latest?.full != true || latest != app.database.dao().checkpoint()) app.scheduler.changed()
            }
            return
        }
        busy.value = true
        viewModelScope.launch {
            try {
                val result = app.safeActions.afterConsent(request)
                clearSelection()
                message("完成 ${result.succeeded} 张，失败 ${result.failed} 张${if (result.reason.isNotBlank()) "：${result.reason}" else ""}")
            } catch (_: Exception) { message("操作未完成，请检查隔离目录和照片权限") }
            finally {
                rememberRequest(null); busy.value = false
                if (!app.media.fullAccess()) refreshScope(false)
                app.scheduler.start()
            }
        }
    }
}
