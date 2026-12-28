package dev.iwut.fortress.ui.schedule

import android.content.Context
import android.content.Intent
import android.graphics.Bitmap
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.grid.GridCells
import androidx.compose.foundation.lazy.grid.LazyVerticalGrid
import androidx.compose.foundation.lazy.grid.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Add
import androidx.compose.material.icons.rounded.Close
import androidx.compose.material.icons.rounded.Delete
import androidx.compose.material.icons.rounded.Edit
import androidx.compose.material.icons.rounded.QrCode2
import androidx.compose.material.icons.rounded.Share
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.FilterChip
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.core.content.FileProvider
import dev.iwut.fortress.data.CourseEntity
import dev.iwut.fortress.data.CourseSource
import dev.iwut.fortress.data.PaletteEntity
import dev.iwut.fortress.data.toCourseItem
import dev.iwut.fortress.notification.CampusTime
import dev.iwut.fortress.qr.QrCodec
import dev.iwut.fortress.sandbox.IsolatedShareResult
import dev.iwut.fortress.ui.components.AppleConfirmSheet
import dev.iwut.fortress.ui.components.FortressBottomSheet
import dev.iwut.fortress.ui.components.QrSharePreviewContent
import dev.iwut.fortress.ui.components.bounceClickable
import dev.iwut.fortress.ui.parsePaletteColor
import dev.iwut.fortress.ui.parsePaletteOverridesJson
import dev.iwut.fortress.util.runCatchingCancellable
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import uniffi.iwut_core.encodeCourseShare
import java.io.File
import java.io.FileOutputStream

private val OVERRIDE_COLOR_SWATCHES = listOf(
    "#007AFF",
    "#34C759",
    "#FF9500",
    "#AF52DE",
    "#FF2D55",
    "#14B8A6",
    "#F59E0B",
    "#5856D6",
    "#FF3B30",
    "#64748B",
)

@Composable
fun CourseDetailBottomSheet(
    cluster: CourseSlotCluster,
    allCourses: List<CourseEntity>,
    selectedPalette: PaletteEntity?,
    onDismiss: () -> Unit,
    onEditCourse: (courseName: String, slots: List<CourseEntity>) -> Unit,
    onDeleteCourse: (courseName: String, source: String) -> Unit,
    onColorOverride: (courseName: String, colorHex: String?) -> Unit,
    onShareCourse: (courseName: String, teacher: String, slots: List<CourseEntity>) -> Unit,
) {
    var selectedIdx by remember(cluster) { mutableIntStateOf(0) }
    var confirmDeleteTarget by remember { mutableStateOf<Pair<String, String>?>(null) }

    val safeIndex = selectedIdx.coerceIn(0, cluster.courses.lastIndex)
    val activeCourse = cluster.courses[safeIndex]
    val isManual = activeCourse.source == CourseSource.MANUAL
    val matchingSlots = remember(activeCourse.name, activeCourse.source, allCourses) {
        allCourses.filter { it.name == activeCourse.name && it.source == activeCourse.source }
    }
    val currentOverride = remember(selectedPalette, activeCourse.name) {
        selectedPalette?.let { parsePaletteOverridesJson(it.overridesJson)[activeCourse.name] }
    }

    val deleteTarget = confirmDeleteTarget
    if (deleteTarget != null) {
        val (targetName, targetSource) = deleteTarget
        val deleteMessage = when (targetSource) {
            CourseSource.MANUAL -> "将移除《$targetName》的手动时段记录，是否继续？"
            CourseSource.LAB -> "将移除《$targetName》的实验本地记录（下次同步会重新导入）。"
            else -> "将移除《$targetName》的本地记录（下次同步会重新导入）。"
        }
        AppleConfirmSheet(
            title = "删除课程",
            description = deleteMessage,
            confirmText = "删除",
            destructive = true,
            onDismiss = { confirmDeleteTarget = null },
            onConfirm = {
                confirmDeleteTarget = null
                onDeleteCourse(targetName, targetSource)
                onDismiss()
            },
        )
    } else {
    FortressBottomSheet(
        title = activeCourse.name,
        onDismiss = onDismiss,
        scrollable = true,
    ) {
        if (cluster.courses.size > 1) {
            Text(
                text = "该时段有 ${cluster.courses.size} 门重叠课程",
                fontSize = 12.5.sp,
                color = MaterialTheme.colorScheme.error,
                fontWeight = FontWeight.Medium,
            )
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .horizontalScroll(rememberScrollState()),
                horizontalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                cluster.courses.forEachIndexed { idx, item ->
                    FilterChip(
                        selected = idx == safeIndex,
                        onClick = { selectedIdx = idx },
                        label = { Text(item.name, maxLines = 1, softWrap = false) },
                    )
                }
            }
        }

        Row(
            modifier = Modifier.fillMaxWidth(),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.SpaceBetween,
        ) {
            Text(
                text = when (activeCourse.source) {
                    CourseSource.LAB -> "实验教学课程"
                    CourseSource.MANUAL -> "手动添加 / 导入"
                    else -> "教务课表同步"
                },
                fontSize = 13.sp,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
            Surface(
                shape = CircleShape,
                color = MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.7f),
                modifier = Modifier.bounceClickable(scaleDown = 0.9f) {
                    onShareCourse(activeCourse.name, activeCourse.teacher, matchingSlots)
                },
            ) {
                Row(
                    modifier = Modifier.padding(horizontal = 10.dp, vertical = 6.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(4.dp),
                ) {
                    Icon(
                        imageVector = Icons.Rounded.QrCode2,
                        contentDescription = "分享课程",
                        tint = MaterialTheme.colorScheme.primary,
                        modifier = Modifier.size(16.dp),
                    )
                    Text(
                        text = "分享",
                        fontSize = 12.5.sp,
                        fontWeight = FontWeight.Medium,
                        color = MaterialTheme.colorScheme.primary,
                        maxLines = 1,
                        softWrap = false,
                    )
                }
            }
        }

        Surface(
            modifier = Modifier.fillMaxWidth(),
            shape = RoundedCornerShape(14.dp),
            color = MaterialTheme.colorScheme.background.copy(alpha = 0.7f),
        ) {
            Column(
                modifier = Modifier.padding(horizontal = 14.dp, vertical = 12.dp),
                verticalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                DetailInfoRow("教室", activeCourse.room.ifBlank { "未填写" })
                DetailInfoRow("教师", activeCourse.teacher.ifBlank { "未填写" })
                val timeRange = CampusTime.resolveCourseTimes(activeCourse)
                    ?.let { "${it.first} - ${it.second}" }
                    .orEmpty()
                DetailInfoRow(
                    "时间",
                    "${CampusTime.dayLabel(activeCourse.dayOfWeek)} " +
                        "第${activeCourse.sectionStart}-${activeCourse.sectionEnd}节" +
                        if (timeRange.isNotEmpty()) " ($timeRange)" else "",
                )
                DetailInfoRow("周次", "第 ${activeCourse.weekStart}-${activeCourse.weekEnd} 周")
                activeCourse.seat?.let { seat ->
                    DetailInfoRow("座位", "${seat} 号")
                }
                activeCourse.note?.takeIf { it.isNotBlank() }?.let { note ->
                    DetailInfoRow("备注", note)
                }
            }
        }

        HorizontalDivider(
            thickness = 0.5.dp,
            color = MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.7f),
        )

        Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.SpaceBetween,
            ) {
                Text(
                    text = "自定义课程颜色",
                    fontSize = 14.sp,
                    fontWeight = FontWeight.Medium,
                    color = MaterialTheme.colorScheme.onSurface,
                )
                if (currentOverride != null) {
                    TextButton(onClick = { onColorOverride(activeCourse.name, null) }) {
                        Text("恢复默认", fontSize = 13.sp, maxLines = 1, softWrap = false)
                    }
                }
            }
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .horizontalScroll(rememberScrollState()),
                horizontalArrangement = Arrangement.spacedBy(10.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                OVERRIDE_COLOR_SWATCHES.forEach { hex ->
                    val swatchColor = parsePaletteColor(hex) ?: Color.Gray
                    val isSelected = currentOverride.equals(hex, ignoreCase = true)
                    Box(
                        modifier = Modifier
                            .size(32.dp)
                            .clip(CircleShape)
                            .background(swatchColor)
                            .border(
                                width = if (isSelected) 2.5.dp else 0.dp,
                                color = if (isSelected) MaterialTheme.colorScheme.onSurface else Color.Transparent,
                                shape = CircleShape,
                            )
                            .bounceClickable(scaleDown = 0.88f) { onColorOverride(activeCourse.name, hex) },
                    )
                }
            }
        }

        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.spacedBy(10.dp),
        ) {
            if (isManual) {
                OutlinedButton(
                    modifier = Modifier
                        .weight(1f)
                        .height(46.dp),
                    shape = RoundedCornerShape(14.dp),
                    onClick = {
                        onDismiss()
                        onEditCourse(activeCourse.name, matchingSlots)
                    },
                ) {
                    Icon(Icons.Rounded.Edit, contentDescription = null, modifier = Modifier.size(17.dp))
                    Spacer(Modifier.width(5.dp))
                    Text("编辑", maxLines = 1, softWrap = false)
                }
            }
            OutlinedButton(
                modifier = Modifier
                    .weight(1f)
                    .height(46.dp),
                shape = RoundedCornerShape(14.dp),
                colors = ButtonDefaults.outlinedButtonColors(
                    contentColor = MaterialTheme.colorScheme.error,
                ),
                onClick = { confirmDeleteTarget = activeCourse.name to activeCourse.source },
            ) {
                Icon(Icons.Rounded.Delete, contentDescription = null, modifier = Modifier.size(17.dp))
                Spacer(Modifier.width(5.dp))
                Text(if (isManual) "删除课程" else "移除记录", maxLines = 1, softWrap = false)
            }
        }
    }
    }
}

@Composable
private fun DetailInfoRow(label: String, value: String) {
    Row(
        modifier = Modifier.fillMaxWidth(),
        horizontalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        Text(
            text = label,
            modifier = Modifier.width(44.dp),
            fontSize = 13.5.sp,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            maxLines = 1,
            softWrap = false,
        )
        Text(
            text = value,
            fontSize = 13.5.sp,
            color = MaterialTheme.colorScheme.onSurface,
            modifier = Modifier.weight(1f),
        )
    }
}

@Composable
fun CourseQrShareSheet(
    courseName: String,
    teacher: String,
    slots: List<CourseEntity>,
    onDismiss: () -> Unit,
) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    var shareState by remember(courseName, teacher, slots) {
        mutableStateOf<Result<Pair<String, Bitmap>>?>(null)
    }

    LaunchedEffect(courseName, teacher, slots) {
        shareState = withContext(Dispatchers.Default) {
            runCatchingCancellable {
                val url = encodeCourseShare(
                    name = courseName,
                    teacher = teacher,
                    slots = slots.map { it.toCourseItem() },
                )
                val bitmap = QrCodec.generateQrBitmap(url, sizePx = 640)
                url to bitmap
            }
        }
    }

    FortressBottomSheet(
        title = "分享《$courseName》",
        onDismiss = onDismiss,
        scrollable = true,
    ) {
        QrSharePreviewContent(
            shareState = shareState,
            contentDescription = "课程分享二维码",
            clipboardLabel = "课程分享",
            helperText = "扫码或打开分享链接即可预览导入",
            errorFallback = "无法生成分享二维码：课程数据超出容量限制",
            extraAction = { shareUrl, bitmap ->
                Button(
                    modifier = Modifier.weight(1f),
                    shape = RoundedCornerShape(12.dp),
                    onClick = {
                        scope.launch {
                            shareQrBitmap(context, courseName, shareUrl, bitmap)
                        }
                    },
                ) {
                    Icon(Icons.Rounded.Share, contentDescription = null, modifier = Modifier.size(16.dp))
                    Spacer(Modifier.width(4.dp))
                    Text("分享图片", maxLines = 1, softWrap = false)
                }
            },
        )
    }
}

private suspend fun shareQrBitmap(
    context: Context,
    courseName: String,
    shareUrl: String,
    bitmap: Bitmap,
) {
    val uri = withContext(Dispatchers.IO) {
        runCatching {
            val dir = File(context.cacheDir, "shared_qr").apply { mkdirs() }
            val file = File(dir, "course_share.png")
            FileOutputStream(file).use { out ->
                bitmap.compress(Bitmap.CompressFormat.PNG, 100, out)
            }
            FileProvider.getUriForFile(context, "${context.packageName}.fileprovider", file)
        }.getOrNull()
    }
    val intent = if (uri != null) {
        Intent(Intent.ACTION_SEND).apply {
            type = "image/png"
            putExtra(Intent.EXTRA_STREAM, uri)
            putExtra(Intent.EXTRA_TEXT, "$courseName\n$shareUrl")
            addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
        }
    } else {
        Intent(Intent.ACTION_SEND).apply {
            type = "text/plain"
            putExtra(Intent.EXTRA_TEXT, shareUrl)
        }
    }
    context.startActivity(Intent.createChooser(intent, "分享课程二维码"))
}

private data class ManualSlotDraft(
    val id: Int,
    val room: String = "",
    val dayOfWeek: Int = 1,
    val weekStart: String = "1",
    val weekEnd: String = "16",
    val timeMode: String = "sections",
    val sectionStart: String = "1",
    val sectionEnd: String = "2",
    val startTime: String = "08:00",
    val endTime: String = "09:35",
    val note: String = "",
    val seat: Int? = null,
)

@Composable
fun ManualCourseEditorDialog(
    initialCourseName: String? = null,
    initialSlots: List<CourseEntity> = emptyList(),
    defaultWeek: Int = 1,
    onDismiss: () -> Unit,
    onSave: (previousName: String?, slots: List<CourseEntity>) -> Unit,
) {
    var courseName by remember { mutableStateOf(initialCourseName.orEmpty()) }
    var teacher by remember { mutableStateOf(initialSlots.firstOrNull()?.teacher.orEmpty()) }
    var nextDraftId by remember { mutableIntStateOf(initialSlots.size + 1) }
    var drafts by remember {
        mutableStateOf(
            if (initialSlots.isNotEmpty()) {
                initialSlots.mapIndexed { idx, c ->
                    ManualSlotDraft(
                        id = idx + 1,
                        room = c.room,
                        dayOfWeek = c.dayOfWeek,
                        weekStart = c.weekStart.toString(),
                        weekEnd = c.weekEnd.toString(),
                        timeMode = c.timeMode,
                        sectionStart = c.sectionStart.toString(),
                        sectionEnd = c.sectionEnd.toString(),
                        startTime = c.startTime ?: "08:00",
                        endTime = c.endTime ?: "09:35",
                        note = c.note.orEmpty(),
                        seat = c.seat,
                    )
                }
            } else {
                listOf(
                    ManualSlotDraft(
                        id = 1,
                        weekStart = defaultWeek.coerceIn(1, CampusTime.MAX_WEEK).toString(),
                        weekEnd = CampusTime.MAX_WEEK.toString(),
                    ),
                )
            },
        )
    }
    var errorMessage by remember { mutableStateOf<String?>(null) }

    FortressBottomSheet(
        title = if (initialCourseName == null) "添加课程" else "编辑课程",
        onDismiss = onDismiss,
        scrollable = true,
    ) {
        OutlinedTextField(
            value = courseName,
            onValueChange = { courseName = it },
            label = { Text("课程名称") },
            singleLine = true,
            shape = RoundedCornerShape(14.dp),
            modifier = Modifier.fillMaxWidth(),
        )
        OutlinedTextField(
            value = teacher,
            onValueChange = { teacher = it },
            label = { Text("教师（选填）") },
            singleLine = true,
            shape = RoundedCornerShape(14.dp),
            modifier = Modifier.fillMaxWidth(),
        )

        drafts.forEachIndexed { idx, draft ->
            Surface(
                modifier = Modifier.fillMaxWidth(),
                shape = RoundedCornerShape(16.dp),
                color = MaterialTheme.colorScheme.background.copy(alpha = 0.72f),
            ) {
                Column(
                    modifier = Modifier.padding(14.dp),
                    verticalArrangement = Arrangement.spacedBy(10.dp),
                ) {
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.SpaceBetween,
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        Text(
                            text = "时间段 ${idx + 1}",
                            fontSize = 14.sp,
                            fontWeight = FontWeight.SemiBold,
                        )
                        if (drafts.size > 1) {
                            IconButton(
                                onClick = { drafts = drafts.filterNot { it.id == draft.id } },
                                modifier = Modifier.size(28.dp),
                            ) {
                                Icon(Icons.Rounded.Close, contentDescription = "移除时段", modifier = Modifier.size(16.dp))
                            }
                        }
                    }

                    OutlinedTextField(
                        value = draft.room,
                        onValueChange = { value ->
                            drafts = drafts.map { if (it.id == draft.id) it.copy(room = value) else it }
                        },
                        label = { Text("教室 / 地点") },
                        singleLine = true,
                        shape = RoundedCornerShape(12.dp),
                        modifier = Modifier.fillMaxWidth(),
                    )

                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .horizontalScroll(rememberScrollState()),
                        horizontalArrangement = Arrangement.spacedBy(6.dp),
                    ) {
                        (1..7).forEach { day ->
                            FilterChip(
                                selected = draft.dayOfWeek == day,
                                onClick = {
                                    drafts = drafts.map {
                                        if (it.id == draft.id) it.copy(dayOfWeek = day) else it
                                    }
                                },
                                label = { Text(CampusTime.dayLabel(day), fontSize = 12.sp, maxLines = 1, softWrap = false) },
                            )
                        }
                    }

                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.spacedBy(10.dp),
                    ) {
                        OutlinedTextField(
                            value = draft.weekStart,
                            onValueChange = { value ->
                                drafts = drafts.map { if (it.id == draft.id) it.copy(weekStart = value) else it }
                            },
                            label = { Text("开始周") },
                            singleLine = true,
                            shape = RoundedCornerShape(12.dp),
                            keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number),
                            modifier = Modifier.weight(1f),
                        )
                        OutlinedTextField(
                            value = draft.weekEnd,
                            onValueChange = { value ->
                                drafts = drafts.map { if (it.id == draft.id) it.copy(weekEnd = value) else it }
                            },
                            label = { Text("结束周") },
                            singleLine = true,
                            shape = RoundedCornerShape(12.dp),
                            keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number),
                            modifier = Modifier.weight(1f),
                        )
                    }

                    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        FilterChip(
                            selected = draft.timeMode == "sections",
                            onClick = {
                                drafts = drafts.map { if (it.id == draft.id) it.copy(timeMode = "sections") else it }
                            },
                            label = { Text("按节次", maxLines = 1, softWrap = false) },
                        )
                        FilterChip(
                            selected = draft.timeMode == "time",
                            onClick = {
                                drafts = drafts.map { if (it.id == draft.id) it.copy(timeMode = "time") else it }
                            },
                            label = { Text("按时间", maxLines = 1, softWrap = false) },
                        )
                    }

                    if (draft.timeMode == "sections") {
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.spacedBy(10.dp),
                        ) {
                            OutlinedTextField(
                                value = draft.sectionStart,
                                onValueChange = { value ->
                                    drafts = drafts.map {
                                        if (it.id == draft.id) it.copy(sectionStart = value) else it
                                    }
                                },
                                label = { Text("开始节") },
                                singleLine = true,
                                shape = RoundedCornerShape(12.dp),
                                keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number),
                                modifier = Modifier.weight(1f),
                            )
                            OutlinedTextField(
                                value = draft.sectionEnd,
                                onValueChange = { value ->
                                    drafts = drafts.map {
                                        if (it.id == draft.id) it.copy(sectionEnd = value) else it
                                    }
                                },
                                label = { Text("结束节") },
                                singleLine = true,
                                shape = RoundedCornerShape(12.dp),
                                keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number),
                                modifier = Modifier.weight(1f),
                            )
                        }
                    } else {
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.spacedBy(10.dp),
                        ) {
                            OutlinedTextField(
                                value = draft.startTime,
                                onValueChange = { value ->
                                    drafts = drafts.map {
                                        if (it.id == draft.id) it.copy(startTime = value) else it
                                    }
                                },
                                label = { Text("开始时间") },
                                singleLine = true,
                                shape = RoundedCornerShape(12.dp),
                                modifier = Modifier.weight(1f),
                            )
                            OutlinedTextField(
                                value = draft.endTime,
                                onValueChange = { value ->
                                    drafts = drafts.map {
                                        if (it.id == draft.id) it.copy(endTime = value) else it
                                    }
                                },
                                label = { Text("结束时间") },
                                singleLine = true,
                                shape = RoundedCornerShape(12.dp),
                                modifier = Modifier.weight(1f),
                            )
                        }
                    }
                }
            }
        }

        OutlinedButton(
            onClick = {
                drafts = drafts + ManualSlotDraft(
                    id = nextDraftId++,
                    weekStart = defaultWeek.coerceIn(1, CampusTime.MAX_WEEK).toString(),
                    weekEnd = CampusTime.MAX_WEEK.toString(),
                )
            },
            shape = RoundedCornerShape(14.dp),
            modifier = Modifier
                .fillMaxWidth()
                .height(44.dp),
        ) {
            Icon(Icons.Rounded.Add, contentDescription = null, modifier = Modifier.size(18.dp))
            Spacer(Modifier.width(4.dp))
            Text("添加时间段", maxLines = 1, softWrap = false)
        }

        errorMessage?.let { msg ->
            Text(msg, fontSize = 12.5.sp, color = MaterialTheme.colorScheme.error)
        }

        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.spacedBy(10.dp),
        ) {
            OutlinedButton(
                onClick = onDismiss,
                shape = RoundedCornerShape(14.dp),
                modifier = Modifier
                    .weight(1f)
                    .height(48.dp),
            ) {
                Text("取消", maxLines = 1, softWrap = false)
            }
            Button(
                shape = RoundedCornerShape(14.dp),
                modifier = Modifier
                    .weight(1f)
                    .height(48.dp),
                onClick = {
                    val trimmedName = courseName.trim()
                    if (trimmedName.isEmpty()) {
                        errorMessage = "请填写课程名称"
                        return@Button
                    }
                    val built = mutableListOf<CourseEntity>()
                    for ((idx, d) in drafts.withIndex()) {
                        val wStart = d.weekStart.toIntOrNull()
                        val wEnd = d.weekEnd.toIntOrNull()
                        if (wStart == null || wEnd == null || wStart !in 1..CampusTime.MAX_WEEK || wEnd !in wStart..CampusTime.MAX_WEEK) {
                            errorMessage = "时间段 ${idx + 1} 的周次范围无效（1-25）"
                            return@Button
                        }
                        if (d.timeMode == "time") {
                            val range = deriveSectionRangeForTime(d.startTime, d.endTime)
                            if (range == null) {
                                errorMessage = "时间段 ${idx + 1} 的时间无效（格式 HH:mm）"
                                return@Button
                            }
                            built += CourseEntity(
                                name = trimmedName,
                                room = d.room.trim(),
                                teacher = teacher.trim(),
                                dayOfWeek = d.dayOfWeek,
                                sectionStart = range.first,
                                sectionEnd = range.second,
                                weekStart = wStart,
                                weekEnd = wEnd,
                                startTime = d.startTime.trim(),
                                endTime = d.endTime.trim(),
                                timeMode = "time",
                                note = d.note.trim().ifEmpty { null },
                                seat = d.seat,
                                source = CourseSource.MANUAL,
                            )
                        } else {
                            val sStart = d.sectionStart.toIntOrNull()
                            val sEnd = d.sectionEnd.toIntOrNull()
                            if (sStart == null || sEnd == null || sStart !in 1..16 || sEnd !in sStart..16) {
                                errorMessage = "时间段 ${idx + 1} 的节次范围无效（1-16）"
                                return@Button
                            }
                            built += CourseEntity(
                                name = trimmedName,
                                room = d.room.trim(),
                                teacher = teacher.trim(),
                                dayOfWeek = d.dayOfWeek,
                                sectionStart = sStart,
                                sectionEnd = sEnd,
                                weekStart = wStart,
                                weekEnd = wEnd,
                                timeMode = "sections",
                                note = d.note.trim().ifEmpty { null },
                                seat = d.seat,
                                source = CourseSource.MANUAL,
                            )
                        }
                    }
                    errorMessage = null
                    onSave(initialCourseName, built)
                },
            ) {
                Text("保存", fontWeight = FontWeight.SemiBold, maxLines = 1, softWrap = false)
            }
        }
    }
}

@Composable
fun WeekPickerBottomSheet(
    selectedWeek: Int,
    currentActualWeek: Int,
    onSelectWeek: (Int) -> Unit,
    onJumpToCurrent: () -> Unit,
    onDismiss: () -> Unit,
) {
    FortressBottomSheet(
        title = "选择周次",
        onDismiss = onDismiss,
        scrollable = false,
    ) {
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Text(
                text = "当前第 $currentActualWeek 周",
                fontSize = 13.sp,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
            if (selectedWeek != currentActualWeek) {
                TextButton(
                    onClick = {
                        onJumpToCurrent()
                        onDismiss()
                    },
                ) {
                    Text("回到本周", maxLines = 1, softWrap = false)
                }
            }
        }

        LazyVerticalGrid(
            columns = GridCells.Fixed(5),
            modifier = Modifier
                .fillMaxWidth()
                .height(276.dp),
            horizontalArrangement = Arrangement.spacedBy(8.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            items((1..CampusTime.MAX_WEEK).toList()) { week ->
                val isSelected = week == selectedWeek
                val isCurrent = week == currentActualWeek
                val container = when {
                    isSelected -> MaterialTheme.colorScheme.primary
                    isCurrent -> MaterialTheme.colorScheme.primaryContainer
                    else -> MaterialTheme.colorScheme.background
                }
                val content = when {
                    isSelected -> Color.White
                    isCurrent -> MaterialTheme.colorScheme.primary
                    else -> MaterialTheme.colorScheme.onSurface
                }
                Surface(
                    color = container,
                    shape = RoundedCornerShape(12.dp),
                    modifier = Modifier
                        .height(46.dp)
                        .bounceClickable(scaleDown = 0.9f) {
                            onSelectWeek(week)
                            onDismiss()
                        },
                ) {
                    Box(contentAlignment = Alignment.Center) {
                        Text(
                            text = "第${week}周",
                            color = content,
                            fontSize = 12.5.sp,
                            fontWeight = if (isSelected || isCurrent) FontWeight.Bold else FontWeight.Medium,
                            maxLines = 1,
                            softWrap = false,
                        )
                    }
                }
            }
        }
    }
}

@Composable
fun ShareImportPreviewDialog(
    result: IsolatedShareResult,
    onConfirm: () -> Unit,
    onDismiss: () -> Unit,
) {
    FortressBottomSheet(
        title = when (result) {
            is IsolatedShareResult.Course -> "导入分享课程"
            is IsolatedShareResult.Palette -> "导入配色方案"
            is IsolatedShareResult.Error -> "无法识别分享内容"
        },
        onDismiss = onDismiss,
        scrollable = true,
    ) {
        when (result) {
            is IsolatedShareResult.Course -> {
                Text(
                    text = result.payload.name,
                    fontSize = 16.sp,
                    fontWeight = FontWeight.SemiBold,
                )
                if (result.payload.teacher.isNotBlank()) {
                    Text(
                        text = "教师：${result.payload.teacher}",
                        fontSize = 13.5.sp,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
                Surface(
                    modifier = Modifier.fillMaxWidth(),
                    shape = RoundedCornerShape(14.dp),
                    color = MaterialTheme.colorScheme.background.copy(alpha = 0.72f),
                ) {
                    Column(
                        modifier = Modifier.padding(12.dp),
                        verticalArrangement = Arrangement.spacedBy(6.dp),
                    ) {
                        result.payload.slots.take(6).forEach { slot ->
                            Text(
                                text = "• ${CampusTime.dayLabel(slot.dayOfWeek.toInt())} " +
                                    "第${slot.sectionStart}-${slot.sectionEnd}节 · " +
                                    "${slot.weekStart}-${slot.weekEnd}周 ${slot.room}",
                                fontSize = 13.sp,
                            )
                        }
                        if (result.payload.slots.size > 6) {
                            Text(
                                text = "…等共 ${result.payload.slots.size} 个时段",
                                fontSize = 12.sp,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                            )
                        }
                    }
                }
            }
            is IsolatedShareResult.Palette -> {
                Text(
                    text = result.payload.name,
                    fontSize = 16.sp,
                    fontWeight = FontWeight.SemiBold,
                )
                Text(
                    text = "包含 ${result.payload.colors.size} 个颜色 · ${result.payload.overrides.size} 条单课颜色",
                    fontSize = 13.sp,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .horizontalScroll(rememberScrollState()),
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    result.payload.colors.forEach { raw ->
                        Box(
                            modifier = Modifier
                                .size(26.dp)
                                .clip(CircleShape)
                                .background(parsePaletteColor(raw) ?: Color.Gray),
                        )
                    }
                }
            }
            is IsolatedShareResult.Error -> {
                Text(
                    text = result.reason,
                    fontSize = 14.sp,
                    color = MaterialTheme.colorScheme.error,
                )
            }
        }

        if (result !is IsolatedShareResult.Error) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(10.dp),
            ) {
                OutlinedButton(
                    modifier = Modifier
                        .weight(1f)
                        .height(48.dp),
                    shape = RoundedCornerShape(14.dp),
                    onClick = onDismiss,
                ) {
                    Text("取消", maxLines = 1, softWrap = false)
                }
                Button(
                    modifier = Modifier
                        .weight(1f)
                        .height(48.dp),
                    shape = RoundedCornerShape(14.dp),
                    onClick = onConfirm,
                ) {
                    Text("确认导入", fontWeight = FontWeight.SemiBold, maxLines = 1, softWrap = false)
                }
            }
        } else {
            Button(
                modifier = Modifier
                    .fillMaxWidth()
                    .height(48.dp),
                shape = RoundedCornerShape(14.dp),
                onClick = onDismiss,
            ) {
                Text("知道了", maxLines = 1, softWrap = false)
            }
        }
    }
}
