package ai.fourhz.meeting.ui

import ai.fourhz.meeting.MeetingApp
import ai.fourhz.meeting.data.People
import ai.fourhz.meeting.data.Person
import android.media.MediaPlayer
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.PlayArrow
import androidx.compose.material.icons.outlined.Stop
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TopAppBar
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

/** 记住的人：开会时自动带上，服务端认出后直接用名字。 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun PeopleScreen(app: MeetingApp, modifier: Modifier) {
    var version by remember { mutableIntStateOf(0) }
    val people = remember(version) { app.people.all() }
    var acting by remember { mutableStateOf<Person?>(null) }
    var renaming by remember { mutableStateOf<Person?>(null) }
    var deleting by remember { mutableStateOf<Person?>(null) }
    var playing by remember { mutableStateOf<String?>(null) }
    val player = remember { MediaPlayer() }
    DisposableEffect(Unit) { onDispose { player.release() } }
    fun play(p: Person) {
        player.reset()
        if (playing == p.id) { playing = null; return }
        runCatching { player.setDataSource(app.people.audio(p).path); player.prepare(); player.setOnCompletionListener { playing = null }; player.start(); playing = p.id }
    }
    Column(modifier.fillMaxSize()) {
        TopAppBar(title = { Text("人物") })
        if (people.isEmpty()) Column(Modifier.fillMaxSize().padding(32.dp), verticalArrangement = Arrangement.Center, horizontalAlignment = Alignment.CenterHorizontally) {
            Text("还没有记住的人", style = MaterialTheme.typography.titleMedium)
            Spacer(Modifier.height(8.dp))
            Text("开会时给说话人起个名字（点上方的说话人），会后就会记住他；下次开会说几句话就能认出来。",
                color = MaterialTheme.colorScheme.onSurfaceVariant, textAlign = TextAlign.Center)
        } else {
            Text("开会时自动带上最近的 20 位。声音只存在这台手机上，开会时会发给转写服务用来认人。",
                Modifier.padding(horizontal = 20.dp, vertical = 4.dp), style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
            LazyColumn(Modifier.fillMaxSize()) {
                items(people, key = { it.id }) { p ->
                    Row(Modifier.fillMaxWidth().clickable { acting = p }.padding(start = 20.dp, end = 8.dp, top = 10.dp, bottom = 10.dp), verticalAlignment = Alignment.CenterVertically) {
                        Column(Modifier.weight(1f)) {
                            Text(p.name, style = MaterialTheme.typography.titleMedium, maxLines = 1, overflow = TextOverflow.Ellipsis)
                            val seconds = People.wavSeconds(app.people.audio(p))
                            Text("${p.meetings} 场会议 · 最近 ${SimpleDateFormat("MM-dd", Locale.CHINA).format(Date(p.updatedAt))}" + (seconds?.let { " · 声音 %.0f 秒".format(it) } ?: " · 声音文件丢失"),
                                style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
                        }
                        IconButton({ play(p) }) { Icon(if (playing == p.id) Icons.Outlined.Stop else Icons.Outlined.PlayArrow, if (playing == p.id) "停止" else "听一下") }
                    }
                    HorizontalDivider(Modifier.padding(horizontal = 20.dp), color = MaterialTheme.colorScheme.outlineVariant)
                }
            }
        }
    }
    acting?.let { p -> AlertDialog(onDismissRequest = { acting = null }, title = { Text(p.name) }, text = {
        Column {
            TextButton({ acting = null; renaming = p }) { Text("改名字") }
            TextButton({ acting = null; deleting = p }) { Text("不再记住", color = MaterialTheme.colorScheme.error) }
        }
    }, confirmButton = { TextButton({ acting = null }) { Text("取消") } }) }
    renaming?.let { p -> RenameDialog(p.name, onDismiss = { renaming = null }) { app.people.rename(p.id, it); renaming = null; version++ } }
    deleting?.let { p -> AlertDialog(onDismissRequest = { deleting = null }, title = { Text("不再记住「${p.name}」？") },
        text = { Text("会删掉他的声音，以后开会不会再自动认出他。已保存的会议文字不受影响。") },
        confirmButton = { TextButton({ app.people.delete(p.id); deleting = null; version++ }) { Text("不再记住", color = MaterialTheme.colorScheme.error) } },
        dismissButton = { TextButton({ deleting = null }) { Text("取消") } }) }
}
