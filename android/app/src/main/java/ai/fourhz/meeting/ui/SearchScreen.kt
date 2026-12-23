package ai.fourhz.meeting.ui

import ai.fourhz.meeting.MeetingApp
import ai.fourhz.meeting.R
import ai.fourhz.meeting.i18n.Speakers
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import ai.fourhz.meeting.data.Meeting
import ai.fourhz.meeting.data.TranscriptSearch
import ai.fourhz.meeting.stream.MeetingReducer
import androidx.activity.compose.BackHandler
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.PlayArrow
import androidx.compose.material.icons.outlined.Search
import androidx.compose.material.icons.outlined.WarningAmber
import androidx.compose.material3.Button
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.withContext

/** 每场会议在结果里先列几处，其余点「在会议里查看」。 */
private const val HITS_PER_MEETING = 5

/**
 * 跨会议搜索：在所有会议的转写文字里找一句话；点结果打开那场会议，定位到这句并只播这一句。
 * 会议在 IO 线程读一次，输入停顿 150 毫秒后在后台线程匹配。
 */
@Composable
fun SearchScreen(app: MeetingApp, initial: String, modifier: Modifier, onBack: () -> Unit, onOpen: (id: String, line: Int, query: String) -> Unit) {
    var query by rememberSaveable { mutableStateOf(initial) }
    var meetings by remember { mutableStateOf<List<Meeting>?>(null) }
    var failed by remember { mutableStateOf(false) }
    var attempt by remember { mutableIntStateOf(0) }
    LaunchedEffect(attempt) {
        failed = false
        runCatching { withContext(Dispatchers.IO) { app.store.list() } }
            .onSuccess { meetings = it }.onFailure { failed = true }
    }
    var results by remember { mutableStateOf<List<TranscriptSearch.MeetingHits>?>(null) }
    LaunchedEffect(meetings, query) {
        val all = meetings ?: return@LaunchedEffect
        if (results != null) delay(150)
        results = withContext(Dispatchers.Default) { TranscriptSearch.search(all, query) }
    }
    BackHandler(onBack = onBack)
    val q = query.trim()

    Column(modifier.fillMaxSize().background(MaterialTheme.colorScheme.background)) {
        SearchBar(query, { query = it }, placeholder = stringResource(R.string.ui_search_placeholder), autoFocus = initial.isEmpty(), onClose = onBack)
        HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant)
        val found = results
        when {
            failed -> EmptyState(Icons.Outlined.WarningAmber, stringResource(R.string.ui_search_failed_title), stringResource(R.string.ui_search_failed_body), tone = Tone.ERROR) {
                Button({ attempt++ }, Modifier.heightIn(min = 48.dp)) { Text(stringResource(R.string.ui_retry)) }
            }
            meetings == null || found == null -> LinearProgressIndicator(Modifier.fillMaxWidth())
            q.isEmpty() -> EmptyState(Icons.Outlined.Search, stringResource(R.string.ui_search_empty_title), stringResource(R.string.ui_search_empty_body))
            found.isEmpty() -> EmptyState(Icons.Outlined.Search, stringResource(R.string.ui_search_none_title, q), stringResource(R.string.ui_search_none_body))
            else -> LazyColumn(contentPadding = PaddingValues(bottom = 24.dp)) {
                item {
                    val hits = found.sumOf { it.hits.size }
                    Text(pluralStringResource(R.plurals.ui_meetings_count, found.size, found.size) + " · " + pluralStringResource(R.plurals.ui_matches_count, hits, hits), Modifier.padding(horizontal = 16.dp, vertical = 12.dp),
                        style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
                }
                items(found, key = { it.meeting.id }) { group -> MeetingResult(group, q, onOpen) }
            }
        }
    }
}

@Composable
private fun MeetingResult(group: TranscriptSearch.MeetingHits, query: String, onOpen: (String, Int, String) -> Unit) {
    val m = group.meeting
    Column(Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 8.dp)) {
        Text(m.title, style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.SemiBold, maxLines = 2, overflow = TextOverflow.Ellipsis)
        Text(dateTimeLabel(m.createdAt) + " · " + pluralStringResource(R.plurals.ui_matches_count, group.hits.size, group.hits.size), style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
        Spacer(Modifier.size(4.dp))
        for (hit in group.hits.take(HITS_PER_MEETING)) HitRow(m, hit) { onOpen(m.id, hit.line, query) }
        val more = group.hits.size - HITS_PER_MEETING
        if (more > 0) TextButton({ onOpen(m.id, group.hits[HITS_PER_MEETING].line, query) }) { Text(stringResource(R.string.ui_search_more, more)) }
    }
    HorizontalDivider(Modifier.padding(horizontal = 16.dp), color = MaterialTheme.colorScheme.outlineVariant)
}

@Composable
private fun HitRow(m: Meeting, hit: TranscriptSearch.Hit, onClick: () -> Unit) {
    val line = m.lines[hit.line]
    val speaker = m.speakers.firstOrNull { it.id == line.speakerId }
    val (snippet, range) = TranscriptSearch.snippet(line.text, hit.ranges.first())
    Row(Modifier.fillMaxWidth().heightIn(min = 56.dp).clip(ControlShape).clickable(onClick = onClick).padding(vertical = 8.dp, horizontal = 4.dp),
        verticalAlignment = Alignment.CenterVertically) {
        Column(Modifier.weight(1f)) {
            Text("${Speakers.display(m.speakerName(line.speakerId), speaker?.label)}  ${MeetingReducer.clock(line.start)}", style = MaterialTheme.typography.labelMedium,
                color = speaker?.let { Palette.speaker(it.label) } ?: MaterialTheme.colorScheme.onSurfaceVariant)
            Text(marked(snippet, listOf(range), Palette.mark), style = MaterialTheme.typography.bodyLarge,
                maxLines = 3, overflow = TextOverflow.Ellipsis)
        }
        Spacer(Modifier.width(8.dp))
        Box(Modifier.size(40.dp), contentAlignment = Alignment.Center) {
            Icon(Icons.Outlined.PlayArrow, stringResource(R.string.ui_play_line), 
tint = MaterialTheme.colorScheme.primary)
        }
    }
}
