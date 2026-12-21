package ai.fourhz.meeting.ui

import ai.fourhz.meeting.data.MeetingMemory
import ai.fourhz.meeting.data.MemoryHit
import ai.fourhz.meeting.data.MemoryQuery
import ai.fourhz.meeting.data.MemoryScope
import ai.fourhz.meeting.data.searchMemories
import ai.fourhz.meeting.stream.MeetingReducer
import androidx.activity.compose.BackHandler
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.outlined.ArrowBack
import androidx.compose.material.icons.outlined.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.buildAnnotatedString
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.withContext
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

@Composable
fun MemorySearchBar(onClick: () -> Unit) {
    Surface(onClick, Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 6.dp),
        shape = CardShape, color = MaterialTheme.colorScheme.surface) {
        Row(Modifier.heightIn(min = 50.dp).padding(horizontal = 16.dp),
            verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(10.dp)) {
            Icon(Icons.Outlined.Search, null, tint = MaterialTheme.colorScheme.primary)
            Text("搜索会议、发言人、原文和总结", color = MaterialTheme.colorScheme.onSurfaceVariant,
                style = MaterialTheme.typography.bodyMedium)
        }
    }
}

@Composable
fun MemorySearchScreen(
    memories: List<MeetingMemory>?,
    list: LazyListState,
    query: MemoryQuery,
    onChange: (MemoryQuery) -> Unit,
    onBack: () -> Unit,
    onOpen: (MemoryHit) -> Unit,
) {
    val focus = remember { FocusRequester() }
    val keyboard = LocalFocusManager.current
    val people = remember(memories) {
        memories.orEmpty().flatMap { it.meeting.speakers }.map { it.name }.distinct()
    }
    var hits by remember(query, memories) { mutableStateOf<List<MemoryHit>?>(null) }
    LaunchedEffect(Unit) { if (query.empty) focus.requestFocus() }
    LaunchedEffect(query, memories) {
        if (memories == null || query.empty) return@LaunchedEffect
        delay(150)
        hits = withContext(Dispatchers.Default) { searchMemories(memories, query) }
    }
    BackHandler(onBack = onBack)
    Column(Modifier.fillMaxSize().background(MaterialTheme.colorScheme.background)
        .statusBarsPadding().navigationBarsPadding().imePadding()) {
        Row(Modifier.padding(top = 8.dp, end = 16.dp), verticalAlignment = Alignment.CenterVertically) {
            IconButton(onBack) { Icon(Icons.AutoMirrored.Outlined.ArrowBack, "返回会议") }
            OutlinedTextField(query.text, { onChange(query.copy(text = it)) },
                Modifier.weight(1f).focusRequester(focus), singleLine = true, shape = CardShape,
                placeholder = { Text("关键词或人名，空格组合") },
                keyboardOptions = KeyboardOptions(imeAction = ImeAction.Search),
                keyboardActions = KeyboardActions(onSearch = { keyboard.clearFocus() }),
                trailingIcon = {
                    if (query.text.isNotEmpty()) IconButton({ onChange(query.copy(text = "")) }) {
                        Icon(Icons.Outlined.Close, "清空关键词")
                    }
                })
        }
        val periods = mapOf(0 to "时间", 1 to "今天", 7 to "近 7 天", 30 to "近 30 天")
        Row(Modifier.horizontalScroll(rememberScrollState()).padding(horizontal = 16.dp, vertical = 6.dp),
            horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            FilterMenu(query.scope.label, query.scope != MemoryScope.ALL, MemoryScope.entries.map { it.label }) { i ->
                val scope = MemoryScope.entries[i]
                val keepSpeaker = scope == MemoryScope.ALL || scope == MemoryScope.TRANSCRIPT
                onChange(query.copy(scope = scope, speaker = query.speaker.takeIf { keepSpeaker }))
            }
            FilterMenu(query.speaker ?: "发言人", query.speaker != null, listOf("全部发言人") + people + "未确认说话人") { i ->
                val speaker = if (i == 0) null else people.getOrNull(i - 1) ?: "未确认说话人"
                onChange(query.copy(speaker = speaker, scope = MemoryScope.ALL))
            }
            FilterMenu(periods.getValue(query.days), query.days != 0, listOf("不限时间") + periods.values.drop(1)) { i ->
                onChange(query.copy(days = periods.keys.elementAt(i)))
            }
        }
        val results = hits
        when {
            memories == null || !query.empty && results == null -> LinearProgressIndicator(Modifier.fillMaxWidth())
            memories.isEmpty() -> SearchMessage("还没有会议记录", "开会或导入录音后，可以在这里查找。")
            query.empty -> SearchMessage("查找会议记忆", "输入关键词，或按发言人、时间筛选。点发言可定位到原文。")
            results.isNullOrEmpty() -> SearchMessage("没有匹配的内容", "试试更短的关键词，或放宽筛选条件。") {
                TextButton({ onChange(MemoryQuery()); focus.requestFocus() }) { Text("重新搜索") }
            }
            else -> {
                val count = remember(results) { results.distinctBy { it.meeting.id }.size }
                Text("${count} 场会议 · ${results.size} 条结果", Modifier.padding(start = 18.dp, bottom = 10.dp),
                    style = MaterialTheme.typography.labelLarge, color = MaterialTheme.colorScheme.onSurfaceVariant)
                LazyColumn(Modifier.fillMaxSize(), state = list, contentPadding = PaddingValues(bottom = 16.dp)) {
                    items(results) { hit ->
                        MemoryResult(hit, query.terms) { keyboard.clearFocus(); onOpen(hit) }
                    }
                }
            }
        }
    }
}

@Composable
private fun SearchMessage(title: String, body: String, action: @Composable () -> Unit = {}) {
    Column(Modifier.fillMaxWidth().padding(24.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
        Text(title, style = MaterialTheme.typography.titleMedium)
        Text(body, style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
        action()
    }
}

@Composable
private fun FilterMenu(label: String, active: Boolean, options: List<String>, onSelect: (Int) -> Unit) {
    var open by remember { mutableStateOf(false) }
    val focus = LocalFocusManager.current
    Box {
        FilterChip(active, { focus.clearFocus(); open = true }, label = {
            Text(label, Modifier.widthIn(max = 112.dp), maxLines = 1, overflow = TextOverflow.Ellipsis)
        }, trailingIcon = { Icon(Icons.Outlined.ArrowDropDown, null, Modifier.size(18.dp)) })
        DropdownMenu(open, { open = false }, Modifier.heightIn(max = 350.dp)) {
            options.forEachIndexed { index, value ->
                DropdownMenuItem(text = { Text(value) }, onClick = { open = false; onSelect(index) })
            }
        }
    }
}

@Composable
private fun MemoryResult(hit: MemoryHit, terms: List<String>, onOpen: () -> Unit) {
    val meeting = hit.meeting
    val line = hit.lineIndex?.let { meeting.lines[it] }
    val label = when {
        line != null -> meeting.speakerName(line.speakerId) + " · " + MeetingReducer.clock(line.start)
        hit.summary != null -> "总结 · " + hit.summary.templateName
        else -> "会议标题"
    }
    val time = remember(meeting.createdAt) { SimpleDateFormat("yyyy.MM.dd HH:mm", Locale.CHINA).format(Date(meeting.createdAt)) }
    Column(Modifier.fillMaxWidth().background(MaterialTheme.colorScheme.surface).clickable(onClick = onOpen)
        .padding(horizontal = 18.dp)) {
        Row(Modifier.padding(top = 14.dp), verticalAlignment = Alignment.CenterVertically) {
            Text(label, Modifier.weight(1f), color = MaterialTheme.colorScheme.primary, style = MaterialTheme.typography.labelLarge,
                maxLines = 1, overflow = TextOverflow.Ellipsis)
            Text(time, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
        }
        val style = SpanStyle(background = MaterialTheme.colorScheme.primaryContainer,
            color = MaterialTheme.colorScheme.onPrimaryContainer, fontWeight = FontWeight.Bold)
        Text(buildAnnotatedString {
            append(hit.excerpt)
            for (term in terms) {
                var index = hit.excerpt.indexOf(term, ignoreCase = true)
                while (index >= 0) {
                    addStyle(style, index, index + term.length)
                    index = hit.excerpt.indexOf(term, index + term.length, ignoreCase = true)
                }
            }
        }, Modifier.padding(vertical = 8.dp), style = MaterialTheme.typography.bodyLarge)
        if (line != null || hit.summary != null) {
            Text(meeting.title, Modifier.padding(bottom = 12.dp), style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant, maxLines = 1, overflow = TextOverflow.Ellipsis)
        }
        HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant)
    }
}
