package ai.fourhz.meeting.ui

import ai.fourhz.meeting.MeetingApp
import ai.fourhz.meeting.data.People
import ai.fourhz.meeting.data.Person
import ai.fourhz.meeting.summary.LlmClient
import ai.fourhz.meeting.summary.LlmException
import ai.fourhz.meeting.summary.LlmModel
import android.media.MediaPlayer
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.PlayArrow
import androidx.compose.material.icons.outlined.SmartToy
import androidx.compose.material.icons.outlined.Stop
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

/**
 * 设置 → 人物识别，分两部分：
 * - 认人（默认开）：靠转写服务比对声音，开会时带上记住的人的声音，会后记住起了名字的说话人。不需要大模型。
 * - 认名字（默认关，可选）：用所选大模型从对话里认出名字、修正错字。打开前用这个大模型实际调用一次，通过了才开。
 * 记住的人的列表也在这里。
 */
@Composable
fun PeoplePage(app: MeetingApp, onOpenModels: () -> Unit) {
    val s = app.settings
    val st = rememberLlm(s)
    val scope = rememberCoroutineScope()
    val models = remember(st.version) { s.models }
    val usable = models.filter { it.valid }
    var voiceOn by remember { mutableStateOf(s.rememberPeople) }
    var on by remember { mutableStateOf(s.llmReady) }
    var testing by remember { mutableStateOf<LlmModel?>(null) }
    var error by remember { mutableStateOf<String?>(null) }
    var pick by remember { mutableStateOf(false) }
    val chosen = remember(st.version) { s.namingModel?.takeIf { it.valid } ?: usable.firstOrNull() }

    /** 用 [model] 实际调用一次；通过才开启（或换成这个模型），失败保持原状并写明原因。 */
    fun enableWith(model: LlmModel) {
        if (testing != null) return
        testing = model; error = null
        scope.launch {
            val r = withContext(Dispatchers.IO) {
                try { Result.success(LlmClient.test(model)) } catch (e: LlmException) { Result.failure(e) } catch (e: Exception) { Result.failure(LlmException("没能连上这个大模型")) }
            }
            testing = null
            r.onSuccess { probe ->
                // 测试时自动补了 /v1 之类的，存下实际可用的地址
                if (probe.baseUrl != model.baseUrl) s.models = s.models.map { if (it.id == model.id) it.copy(baseUrl = probe.baseUrl) else it }
                s.namingModelId = model.id; s.llmEnabled = true; on = true; st.changed()
            }.onFailure { e -> error = "「${model.name}」没有通过测试：${(e as? LlmException)?.userMessage ?: "未知原因"}" }
        }
    }

    SettingsGroup {
        SwitchRow("认出以前开过会的人", "开会时比对声音认出记住的人；会后记住起了名字的说话人。不需要大模型", voiceOn) {
            voiceOn = it; s.rememberPeople = it; st.changed()
        }
    }
    Hint("开启时，记住的人的声音会在开会时发给转写服务用来比对；声音只存在这台手机上。", Modifier.padding(horizontal = 4.dp))

    if (s.realtime) {
        PeopleList(app, voiceOn)
        return
    }

    SectionTitle("从对话里认出名字（可选）", Modifier.padding(horizontal = 4.dp))
    if (usable.isEmpty()) SettingsGroup {
        SettingRow(Icons.Outlined.SmartToy, "先添加一个大模型", "认名字要用你自己的大模型", value = "去添加", valueTone = Tone.WARN, onClick = onOpenModels)
    }
    SettingsGroup {
        SwitchRow("自动认名字", "听到「王经理」「小李你说」这类称呼时，自动给说话人起名字、修正错字", on, enabled = (usable.isNotEmpty() || on) && testing == null) { want ->
            if (!want) { s.llmEnabled = false; on = false; error = null; st.changed() }
            else chosen?.let(::enableWith)
        }
        testing?.let { m ->
            RowDivider()
            Row(Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 12.dp), verticalAlignment = Alignment.CenterVertically) {
                CircularProgressIndicator(Modifier.size(18.dp), strokeWidth = 2.dp)
                Spacer(Modifier.width(12.dp))
                Text("正在测试「${m.name}」能不能用…", style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
            }
        }
        if (usable.isNotEmpty()) {
            RowDivider()
            SettingRow(null, "使用的大模型", null, value = chosen?.name ?: "未选择", enabled = testing == null) { pick = true }
        }
    }
    error?.let { Text(it + "。可以换一个模型，或到「大模型」里检查后再试。", Modifier.padding(horizontal = 4.dp), style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.error) }
    Hint("开启后，会议文字会发给所选大模型。这个大模型由转写服务调用，接口地址要能从公网访问；调用失败时只是认不出名字，录音、转写和总结不受影响。", Modifier.padding(horizontal = 4.dp))

    PeopleList(app, voiceOn)

    if (pick) PickDialog("认名字用的大模型", usable.map { it.id to it.name }, chosen?.id ?: "", { pick = false }) { id ->
        pick = false
        val m = usable.first { it.id == id }
        // 开着时换模型要重新测试，通过才换；关着时只记下选择
        if (on) enableWith(m) else { s.namingModelId = id; st.changed() }
    }
}

/** 记住的人：听一下、改名字、不再记住。 */
@Composable
private fun PeopleList(app: MeetingApp, on: Boolean) {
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
    if (people.isEmpty() && !on) return
    SectionTitle(if (people.isEmpty()) "记住的人" else "记住的人 · ${people.size}", Modifier.padding(horizontal = 4.dp))
    if (people.isEmpty()) { Hint("还没有记住的人。开会时或会后给说话人起个名字，就会记住他；下次开会说几句话就能认出来。", Modifier.padding(horizontal = 4.dp)); return }
    Hint(if (on) "开会时自动带上最近的 20 位。声音只存在这台手机上。" else "「认出以前开过会的人」关着，这些人保留在手机上，但开会时不会用到。", Modifier.padding(horizontal = 4.dp))
    SettingsGroup {
        people.forEachIndexed { i, p ->
            if (i > 0) RowDivider()
            Row(Modifier.fillMaxWidth().clickable { acting = p }.padding(start = 16.dp, end = 4.dp, top = 8.dp, bottom = 8.dp), verticalAlignment = Alignment.CenterVertically) {
                Column(Modifier.weight(1f)) {
                    Text(p.name, style = MaterialTheme.typography.bodyLarge, maxLines = 1, overflow = TextOverflow.Ellipsis)
                    val seconds = People.wavSeconds(app.people.audio(p))
                    Text("${p.meetings} 场会议 · 最近 ${SimpleDateFormat("MM-dd", Locale.CHINA).format(Date(p.updatedAt))}" + (seconds?.let { " · 声音 %.0f 秒".format(it) } ?: " · 声音文件丢失"),
                        style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                }
                IconButton({ play(p) }) { Icon(if (playing == p.id) Icons.Outlined.Stop else Icons.Outlined.PlayArrow, if (playing == p.id) "停止" else "听一下") }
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
