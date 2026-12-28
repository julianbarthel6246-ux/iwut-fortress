package dev.iwut.fortress.ui.schedule

import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.content.Intent
import android.graphics.Bitmap
import androidx.compose.foundation.Image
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
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Add
import androidx.compose.material.icons.rounded.Close
import androidx.compose.material.icons.rounded.ContentCopy
import androidx.compose.material.icons.rounded.Delete
import androidx.compose.material.icons.rounded.Edit
import androidx.compose.material.icons.rounded.QrCode2
import androidx.compose.material.icons.rounded.Share
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilterChip
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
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
import androidx.compose.ui.graphics.asImageBitmap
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
import dev.iwut.fortress.ui.parsePaletteColor
import dev.iwut.fortress.ui.parsePaletteOverridesJson
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import uniffi.iwut_core.encodeCourseShare
import java.io.File
import java.io.FileOutputStream

private val OVERRIDE_COLOR_SWATCHES = listOf(
    "#5B9BD5",
    "#70AD47",
    "#ED7D31",
    "#A855F7",
    "#EC4899",
    "#14B8A6",
    "#F59E0B",
    "#6366F1",
    "#EF4444",
    "#64748B",
)

private val DAY_SHORT_NAMES = listOf("周一", "周二", "周三", "周四", "周五", "周六", "周日")

@OptIn(ExperimentalMaterial3Api::class)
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
    val editableManualSlots = remember(activeCourse.name, allCourses) {
        allCourses.filter { it.name == activeCourse.name && it.source == CourseSource.MANUAL }
    }
    val currentOverride = remember(selectedPalette, activeCourse.name) {
        selectedPalette?.let { parsePaletteOverridesJson(it.overridesJson)[activeCourse.name] }
    }

    ModalBottomSheet(onDismissRequest = onDismiss) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 20.dp)
                .padding(bottom = 28.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            if (cluster.courses.size > 1) {
                Text(
                    text = "该时段有 ${cluster.courses.size} 门重叠课程",
                    style = MaterialTheme.typography.labelMedium,
                    color = MaterialTheme.colorScheme.error,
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
                            label = { Text(item.name, maxLines = 1) },
                        )
                    }
                }
            }

            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.SpaceBetween,
            ) {
                Column(modifier = Modifier.weight(1f)) {
                    Text(
                        text = activeCourse.name,
                        style = MaterialTheme.typography.titleLarge,
                        fontWeight = FontWeight.SemiBold,
                    )
                    Text(
                        text = when (activeCourse.source) {
                            CourseSource.LAB -> "来源：实验教学系统"
                            CourseSource.MANUAL -> "来源：手动添加 / 导入"
                            else -> "来源：教务课表同步"
                        },
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
                IconButton(
                    onClick = { onShareCourse(activeCourse.name, activeCourse.teacher, matchingSlots) },
                ) {
                    Icon(Icons.Rounded.QrCode2, contentDescription = "生成分享二维码")
                }
            }

            DetailInfoRow("教室", activeCourse.room.ifBlank { "未填写" })
            DetailInfoRow("教师", activeCourse.teacher.ifBlank { "未填写" })
            val timeRange = CampusTime.resolveCourseTimes(activeCourse)
                ?.let { "${it.first} - ${it.second}" }
                .orEmpty()
            DetailInfoRow(
                "时间",
                "${DAY_SHORT_NAMES.getOrElse(activeCourse.dayOfWeek - 1) { "周?" }} " +
                    "第${activeCourse.sectionStart}-${activeCourse.sectionEnd}节" +
                    if (timeRange.isNotEmpty()) " ($timeRange)" else "",
            )
            DetailInfoRow("周次", "第 ${activeCourse.weekStart}-${activeCourse.weekEnd} 周")
            activeCourse.seat?.let { seat ->
                DetailInfoRow("实验座位", "${seat} 号")
            }
            activeCourse.note?.takeIf { it.isNotBlank() }?.let { note ->
                DetailInfoRow("备注", note)
            }

            HorizontalDivider()

            Text("单课颜色覆盖", style = MaterialTheme.typography.labelLarge)
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .horizontalScroll(rememberScrollState()),
                horizontalArrangement = Arrangement.spacedBy(8.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                OVERRIDE_COLOR_SWATCHES.forEach { hex ->
                    val swatchColor = parsePaletteColor(hex) ?: Color.Gray
                    val isSelected = currentOverride.equals(hex, ignoreCase = true)
                    Box(
                        modifier = Modifier
                            .size(30.dp)
                            .clip(CircleShape)
                            .background(swatchColor)
                            .border(
                                width = if (isSelected) 2.5.dp else 1.dp,
                                color = if (isSelected) {
                                    MaterialTheme.colorScheme.onSurface
                                } else {
                                    Color.Transparent
                                },
                                shape = CircleShape,
                            )
                            .clickable { onColorOverride(activeCourse.name, hex) },
                    )
                }
                TextButton(onClick = { onColorOverride(activeCourse.name, null) }) {
                    Text("恢复默认")
                }
            }

            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                if (isManual) {
                    OutlinedButton(
                        modifier = Modifier.weight(1f),
                        onClick = {
                            onDismiss()
                            onEditCourse(activeCourse.name, editableManualSlots)
                        },
                    ) {
                        Icon(Icons.Rounded.Edit, contentDescription = null, modifier = Modifier.size(18.dp))
                        Spacer(Modifier.width(4.dp))
                        Text("编辑")
                    }
                }
                OutlinedButton(
                    modifier = Modifier.weight(1f),
                    colors = ButtonDefaults.outlinedButtonColors(
                        contentColor = MaterialTheme.colorScheme.error,
                    ),
                    onClick = { confirmDeleteTarget = activeCourse.name to activeCourse.source },
                ) {
                    Icon(Icons.Rounded.Delete, contentDescription = null, modifier = Modifier.size(18.dp))
                    Spacer(Modifier.width(4.dp))
                    Text(if (isManual) "删除" else "移除本地记录")
                }
            }
        }
    }

    confirmDeleteTarget?.let { (targetName, targetSource) ->
        val deleteMessage = when (targetSource) {
            CourseSource.MANUAL -> "将移除《$targetName》的手动时段记录，是否继续？"
            CourseSource.LAB -> "将移除《$targetName》的实验教学本地时段记录（下次同步会重新导入），是否继续？"
            else -> "将移除《$targetName》的教务课表本地时段记录（下次同步会重新导入），是否继续？"
        }
        AlertDialog(
            onDismissRequest = { confirmDeleteTarget = null },
            title = { Text("确认删除课程") },
            text = { Text(deleteMessage) },
            confirmButton = {
                Button(
                    colors = ButtonDefaults.buttonColors(
                        containerColor = MaterialTheme.colorScheme.error,
                    ),
                    onClick = {
                        confirmDeleteTarget = null
                        onDeleteCourse(targetName, targetSource)
                        onDismiss()
                    },
                ) {
                    Text("删除")
                }
            },
            dismissButton = {
                TextButton(onClick = { confirmDeleteTarget = null }) {
                    Text("取消")
                }
            },
        )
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
            modifier = Modifier.width(64.dp),
            style = MaterialTheme.typography.bodyMedium,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
        Text(
            text = value,
            style = MaterialTheme.typography.bodyMedium,
            modifier = Modifier.weight(1f),
        )
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun CourseQrShareSheet(
    courseName: String,
    teacher: String,
    slots: List<CourseEntity>,
    onDismiss: () -> Unit,
) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    var copyFeedback by remember { mutableStateOf<String?>(null) }

    val encodedResult = remember(courseName, teacher, slots) {
        runCatching {
            val url = encodeCourseShare(
                name = courseName,
                teacher = teacher,
                slots = slots.map { it.toCourseItem() },
            )
            val bitmap = QrCodec.generateQrBitmap(url, sizePx = 640)
            url to bitmap
        }
    }

    ModalBottomSheet(onDismissRequest = onDismiss) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 24.dp)
                .padding(bottom = 28.dp),
            horizontalAlignment = Alignment.CenterHorizontally,
            verticalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            Text(
                text = "分享《$courseName》",
                style = MaterialTheme.typography.titleLarge,
                fontWeight = FontWeight.SemiBold,
            )

            encodedResult.onSuccess { (shareUrl, bitmap) ->
                Image(
                    bitmap = bitmap.asImageBitmap(),
                    contentDescription = "课程分享二维码",
                    modifier = Modifier
                        .size(220.dp)
                        .clip(RoundedCornerShape(12.dp))
                        .background(Color.White)
                        .padding(8.dp),
                )
                Text(
                    text = "对方使用 iWUT Fortress 离线扫码或打开 iwut://share 链接即可预览导入（经隔离进程解析）。",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
                copyFeedback?.let {
                    Text(it, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.primary)
                }
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    OutlinedButton(
                        modifier = Modifier.weight(1f),
                        onClick = {
                            val cm = context.getSystemService(ClipboardManager::class.java)
                            cm?.setPrimaryClip(ClipData.newPlainText("iWUT 课程分享", shareUrl))
                            copyFeedback = "已复制分享链接"
                        },
                    ) {
                        Icon(Icons.Rounded.ContentCopy, contentDescription = null, modifier = Modifier.size(16.dp))
                        Spacer(Modifier.width(4.dp))
                        Text("复制链接")
                    }
                    Button(
                        modifier = Modifier.weight(1f),
                        onClick = {
                            scope.launch {
                                shareQrBitmap(context, courseName, shareUrl, bitmap)
                            }
                        },
                    ) {
                        Icon(Icons.Rounded.Share, contentDescription = null, modifier = Modifier.size(16.dp))
                        Spacer(Modifier.width(4.dp))
                        Text("分享图片")
                    }
                }
            }.onFailure { err ->
                Text(
                    text = "无法生成分享二维码：${err.message ?: "课程数据超出 QR 容量限制"}",
                    color = MaterialTheme.colorScheme.error,
                    style = MaterialTheme.typography.bodyMedium,
                )
            }
        }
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

    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(if (initialCourseName == null) "手动添加课程" else "编辑课程") },
        text = {
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .verticalScroll(rememberScrollState()),
                verticalArrangement = Arrangement.spacedBy(10.dp),
            ) {
                OutlinedTextField(
                    value = courseName,
                    onValueChange = { courseName = it },
                    label = { Text("课程名称") },
                    singleLine = true,
                    modifier = Modifier.fillMaxWidth(),
                )
                OutlinedTextField(
                    value = teacher,
                    onValueChange = { teacher = it },
                    label = { Text("教师（可选）") },
                    singleLine = true,
                    modifier = Modifier.fillMaxWidth(),
                )

                drafts.forEachIndexed { idx, draft ->
                    Card(
                        modifier = Modifier.fillMaxWidth(),
                        colors = CardDefaults.cardColors(
                            containerColor = MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.45f),
                        ),
                    ) {
                        Column(
                            modifier = Modifier.padding(10.dp),
                            verticalArrangement = Arrangement.spacedBy(8.dp),
                        ) {
                            Row(
                                modifier = Modifier.fillMaxWidth(),
                                horizontalArrangement = Arrangement.SpaceBetween,
                                verticalAlignment = Alignment.CenterVertically,
                            ) {
                                Text("时间段 ${idx + 1}", style = MaterialTheme.typography.labelLarge)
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
                                modifier = Modifier.fillMaxWidth(),
                            )

                            Row(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .horizontalScroll(rememberScrollState()),
                                horizontalArrangement = Arrangement.spacedBy(4.dp),
                            ) {
                                (1..7).forEach { day ->
                                    FilterChip(
                                        selected = draft.dayOfWeek == day,
                                        onClick = {
                                            drafts = drafts.map {
                                                if (it.id == draft.id) it.copy(dayOfWeek = day) else it
                                            }
                                        },
                                        label = { Text(DAY_SHORT_NAMES[day - 1], fontSize = 11.sp) },
                                    )
                                }
                            }

                            Row(
                                modifier = Modifier.fillMaxWidth(),
                                horizontalArrangement = Arrangement.spacedBy(8.dp),
                            ) {
                                OutlinedTextField(
                                    value = draft.weekStart,
                                    onValueChange = { value ->
                                        drafts = drafts.map { if (it.id == draft.id) it.copy(weekStart = value) else it }
                                    },
                                    label = { Text("起始周") },
                                    singleLine = true,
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
                                    label = { Text("按节次") },
                                )
                                FilterChip(
                                    selected = draft.timeMode == "time",
                                    onClick = {
                                        drafts = drafts.map { if (it.id == draft.id) it.copy(timeMode = "time") else it }
                                    },
                                    label = { Text("按时间 HH:mm") },
                                )
                            }

                            if (draft.timeMode == "sections") {
                                Row(
                                    modifier = Modifier.fillMaxWidth(),
                                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                                ) {
                                    OutlinedTextField(
                                        value = draft.sectionStart,
                                        onValueChange = { value ->
                                            drafts = drafts.map {
                                                if (it.id == draft.id) it.copy(sectionStart = value) else it
                                            }
                                        },
                                        label = { Text("开始节(1-16)") },
                                        singleLine = true,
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
                                        label = { Text("结束节(1-16)") },
                                        singleLine = true,
                                        keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number),
                                        modifier = Modifier.weight(1f),
                                    )
                                }
                            } else {
                                Row(
                                    modifier = Modifier.fillMaxWidth(),
                                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                                ) {
                                    OutlinedTextField(
                                        value = draft.startTime,
                                        onValueChange = { value ->
                                            drafts = drafts.map {
                                                if (it.id == draft.id) it.copy(startTime = value) else it
                                            }
                                        },
                                        label = { Text("开始 HH:mm") },
                                        singleLine = true,
                                        modifier = Modifier.weight(1f),
                                    )
                                    OutlinedTextField(
                                        value = draft.endTime,
                                        onValueChange = { value ->
                                            drafts = drafts.map {
                                                if (it.id == draft.id) it.copy(endTime = value) else it
                                            }
                                        },
                                        label = { Text("结束 HH:mm") },
                                        singleLine = true,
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
                    modifier = Modifier.fillMaxWidth(),
                ) {
                    Icon(Icons.Rounded.Add, contentDescription = null, modifier = Modifier.size(18.dp))
                    Spacer(Modifier.width(4.dp))
                    Text("添加时间段")
                }

                errorMessage?.let { msg ->
                    Text(msg, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.error)
                }
            }
        },
        confirmButton = {
            Button(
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
                                errorMessage = "时间段 ${idx + 1} 的 HH:mm 时间无效或结束早于开始"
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
                                source = CourseSource.MANUAL,
                            )
                        }
                    }
                    errorMessage = null
                    onSave(initialCourseName, built)
                },
            ) {
                Text("保存")
            }
        },
        dismissButton = {
            TextButton(onClick = onDismiss) { Text("取消") }
        },
    )
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun WeekPickerBottomSheet(
    selectedWeek: Int,
    currentActualWeek: Int,
    onSelectWeek: (Int) -> Unit,
    onJumpToCurrent: () -> Unit,
    onDismiss: () -> Unit,
) {
    ModalBottomSheet(onDismissRequest = onDismiss) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 20.dp)
                .padding(bottom = 28.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Text("选择周次", style = MaterialTheme.typography.titleLarge, fontWeight = FontWeight.SemiBold)
                TextButton(
                    onClick = {
                        onJumpToCurrent()
                        onDismiss()
                    },
                ) {
                    Text("回到本周（第${currentActualWeek}周）")
                }
            }

            LazyVerticalGrid(
                columns = GridCells.Fixed(5),
                modifier = Modifier
                    .fillMaxWidth()
                    .height(260.dp),
                horizontalArrangement = Arrangement.spacedBy(8.dp),
                verticalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                items((1..CampusTime.MAX_WEEK).toList()) { week ->
                    val isSelected = week == selectedWeek
                    val isCurrent = week == currentActualWeek
                    val container = when {
                        isSelected -> MaterialTheme.colorScheme.primary
                        isCurrent -> MaterialTheme.colorScheme.primaryContainer
                        else -> MaterialTheme.colorScheme.surfaceVariant
                    }
                    val content = when {
                        isSelected -> MaterialTheme.colorScheme.onPrimary
                        isCurrent -> MaterialTheme.colorScheme.onPrimaryContainer
                        else -> MaterialTheme.colorScheme.onSurfaceVariant
                    }
                    Surface(
                        color = container,
                        shape = RoundedCornerShape(10.dp),
                        modifier = Modifier
                            .height(44.dp)
                            .clickable {
                                onSelectWeek(week)
                                onDismiss()
                            },
                    ) {
                        Box(contentAlignment = Alignment.Center) {
                            Text(
                                text = "第${week}周",
                                color = content,
                                fontSize = 12.sp,
                                fontWeight = if (isSelected || isCurrent) FontWeight.Bold else FontWeight.Normal,
                            )
                        }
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
    AlertDialog(
        onDismissRequest = onDismiss,
        title = {
            Text(
                when (result) {
                    is IsolatedShareResult.Course -> "确认导入分享课程"
                    is IsolatedShareResult.Palette -> "确认导入配色方案"
                    is IsolatedShareResult.Error -> "分享内容无法解析"
                },
            )
        },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                Text(
                    text = "已通过零权限隔离进程（isolatedProcess）完成安全校验。",
                    style = MaterialTheme.typography.labelSmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
                when (result) {
                    is IsolatedShareResult.Course -> {
                        Text("课程：${result.payload.name}", fontWeight = FontWeight.SemiBold)
                        if (result.payload.teacher.isNotBlank()) {
                            Text("教师：${result.payload.teacher}")
                        }
                        result.payload.slots.take(6).forEach { slot ->
                            Text(
                                text = "• ${DAY_SHORT_NAMES.getOrElse(slot.dayOfWeek.toInt() - 1) { "周?" }} " +
                                    "第${slot.sectionStart}-${slot.sectionEnd}节 · " +
                                    "${slot.weekStart}-${slot.weekEnd}周 ${slot.room}",
                                style = MaterialTheme.typography.bodySmall,
                            )
                        }
                    }
                    is IsolatedShareResult.Palette -> {
                        Text("方案名：${result.payload.name}", fontWeight = FontWeight.SemiBold)
                        Text("包含 ${result.payload.colors.size} 个主色 · ${result.payload.overrides.size} 条单课覆盖")
                        Row(
                            modifier = Modifier
                                .fillMaxWidth()
                                .horizontalScroll(rememberScrollState()),
                            horizontalArrangement = Arrangement.spacedBy(6.dp),
                        ) {
                            result.payload.colors.forEach { raw ->
                                Box(
                                    modifier = Modifier
                                        .size(22.dp)
                                        .clip(CircleShape)
                                        .background(parsePaletteColor(raw) ?: Color.Gray),
                                )
                            }
                        }
                    }
                    is IsolatedShareResult.Error -> {
                        Text(result.reason, color = MaterialTheme.colorScheme.error)
                    }
                }
            }
        },
        confirmButton = {
            if (result !is IsolatedShareResult.Error) {
                Button(onClick = onConfirm) {
                    Text("确认导入")
                }
            } else {
                Button(onClick = onDismiss) {
                    Text("知道了")
                }
            }
        },
        dismissButton = {
            if (result !is IsolatedShareResult.Error) {
                TextButton(onClick = onDismiss) {
                    Text("取消")
                }
            }
        },
    )
}
