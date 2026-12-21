package ai.fourhz.meeting.ui

import ai.fourhz.meeting.data.Settings
import ai.fourhz.meeting.summary.SummaryTemplate
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.Add
import androidx.compose.material.icons.outlined.SmartToy
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.AssistChip
import androidx.compose.material3.Button
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.unit.dp
import java.util.UUID

/**
 * 设置 → 会议总结：会后自动总结、默认模型；模板分「内置」「我的模板」两组，默认模板在列表里标出来。
 * 模板的查看、编辑、设为默认都在模板页里完成，这一页只负责找到它。
 */
@Composable
fun SummaryPage(s: Settings, onOpenModels: () -> Unit, onOpenTemplate: (String) -> Unit) {
    val st = rememberLlm(s)
    val models = remember(st.version) { s.models }
    val templates = remember(st.version) { s.templates }
    val defaultId = remember(st.version) { s.summaryTemplateId.takeIf { id -> templates.any { it.id == id } } ?: templates.first().id }
    val defaultName = templates.first { it.id == defaultId }.name
    var auto by remember { mutableStateOf(s.summaryAuto && models.isNotEmpty()) }
    var pickModel by remember { mutableStateOf(false) }

    if (models.isEmpty()) SettingsGroup { SettingRow(Icons.Outlined.SmartToy, "先添加一个大模型", "总结由你自己的大模型生成", value = "去添加", valueTone = Tone.WARN, onClick = onOpenModels) }
    SettingsGroup {
        SwitchRow("会后自动总结", "每场会议保存后用「$defaultName」生成一份；详情页随时可以换模板再生成", auto, enabled = models.isNotEmpty()) { auto = it; s.summaryAuto = it }
        RowDivider()
        SettingRow(null, "默认模型", null, value = models.firstOrNull { it.id == s.summaryModelId }?.name ?: "未选择", enabled = models.isNotEmpty()) { pickModel = true }
    }

    Hint("点开模板可以查看内容、设为默认。标「默认」的用于会后自动总结，也是生成时默认选中的模板。", Modifier.padding(horizontal = 4.dp))
    SettingsGroup("内置") {
        templates.filter { it.builtIn }.forEachIndexed { i, t ->
            if (i > 0) RowDivider()
            TemplateRow(t, t.id == defaultId) { onOpenTemplate(t.id) }
        }
    }
    SettingsGroup("我的模板") {
        val mine = templates.filter { !it.builtIn }
        if (mine.isEmpty()) Hint("还没有自己的模板。打开一个内置模板「复制并修改」最快。", Modifier.padding(16.dp))
        mine.forEachIndexed { i, t ->
            if (i > 0) RowDivider()
            TemplateRow(t, t.id == defaultId) { onOpenTemplate(t.id) }
        }
        RowDivider()
        SettingRow(Icons.Outlined.Add, "新建模板", null) { onOpenTemplate("new") }
    }
    if (pickModel) ChoiceDialog("默认模型", models.map { it.id to it.name }, s.summaryModelId, { pickModel = false }) { s.summaryModelId = it; pickModel = false; st.changed() }
}

@Composable
private fun TemplateRow(t: SummaryTemplate, isDefault: Boolean, onClick: () -> Unit) =
    SettingRow(null, t.name, t.summaryLine.ifEmpty { null }, value = if (isDefault) "默认" else null, valueTone = if (isDefault) Tone.BRAND else null, onClick = onClick)

/** 写自己的模板时可以一键插入的常用小节。 */
private val COMMON_SECTIONS = listOf("会议概要", "讨论要点", "决定事项", "待办事项", "风险与问题", "下一步")

/**
 * 模板页。[key]：模板 id；「new」新建；「copy:<id>」复制那个模板。
 * 内置模板只读：看用途、会包含的小节和完整要求，可以设为默认、复制并修改。
 * 自己的模板：改名称、适用场合、总结要求；有没保存的修改时返回会先问（[onGuard]）。
 */
@OptIn(ExperimentalLayoutApi::class)
@Composable
fun TemplatePage(s: Settings, key: String, onGuard: ((() -> Unit)?) -> Unit, onDone: () -> Unit, onCopy: (String) -> Unit) {
    val st = rememberLlm(s)
    val source = remember(key) {
        when {
            key == "new" -> SummaryTemplate("", "", "")
            key.startsWith("copy:") -> s.templates.firstOrNull { it.id == key.removePrefix("copy:") }
                ?.let { SummaryTemplate("", (it.name + " 副本").take(20), it.prompt, description = it.description) } ?: SummaryTemplate("", "", "")
            else -> s.templates.firstOrNull { it.id == key } ?: SummaryTemplate("", "", "")
        }
    }
    var isDefault by remember(key, st.version) { mutableStateOf(source.id.isNotEmpty() && s.summaryTemplateId == source.id) }

    if (source.builtIn) {
        Card {
            Text(source.description, style = MaterialTheme.typography.bodyLarge)
            if (source.sections.isNotEmpty()) {
                Gap(12)
                Text("总结会包含", style = MaterialTheme.typography.labelLarge, color = MaterialTheme.colorScheme.onSurfaceVariant)
                Gap(4)
                SectionList(source.sections)
            }
        }
        SettingsGroup("发给大模型的要求") {
            Text(source.prompt, Modifier.padding(16.dp), style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
        }
        Hint("内置模板不能修改，可以复制一份再改。会议标题、时间、发言人和完整转写会自动附在要求后面。", Modifier.padding(horizontal = 4.dp))
        DefaultButton(isDefault) { s.summaryTemplateId = source.id; isDefault = true; st.changed() }
        OutlinedButton({ onCopy(source.id) }, Modifier.fillMaxWidth().heightIn(min = 48.dp)) { Text("复制并修改") }
        return
    }

    var name by rememberSaveable(key) { mutableStateOf(source.name) }
    var description by rememberSaveable(key) { mutableStateOf(source.description) }
    var prompt by rememberSaveable(key) { mutableStateOf(source.prompt) }
    var tried by rememberSaveable(key) { mutableStateOf(false) }
    var asking by remember { mutableStateOf(false) }
    var deleting by remember { mutableStateOf(false) }
    val dirty = name != source.name || description != source.description || prompt != source.prompt
    DisposableEffect(dirty) {
        onGuard(if (dirty) ({ asking = true }) else null)
        onDispose { onGuard(null) }
    }
    val draft = SummaryTemplate(source.id, name.trim(), prompt.trim(), description = description.trim())

    fun save() {
        tried = true
        if (draft.name.isEmpty() || draft.prompt.isEmpty()) return
        val saved = if (draft.id.isEmpty()) draft.copy(id = UUID.randomUUID().toString()) else draft
        val custom = s.customTemplates
        s.customTemplates = if (custom.any { it.id == saved.id }) custom.map { if (it.id == saved.id) saved else it } else custom + saved
        st.changed(); onGuard(null); onDone()
    }

    SettingsGroup {
        Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
            OutlinedTextField(name, { name = it.take(20) }, Modifier.fillMaxWidth(), label = { Text("名称") }, singleLine = true,
                isError = tried && name.isBlank(), supportingText = { if (tried && name.isBlank()) Text("填一个名称，生成时用它来选") })
            OutlinedTextField(description, { description = it.take(40) }, Modifier.fillMaxWidth(), label = { Text("适用场合（选填）") }, singleLine = true,
                placeholder = { Text("例如：周会，只关心进度和风险") })
        }
    }
    SettingsGroup("总结要求") {
        Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            OutlinedTextField(prompt, { prompt = it.take(2000) }, Modifier.fillMaxWidth().heightIn(min = 220.dp),
                placeholder = { Text("例如：\n## 结论\n## 待办\n每条写负责人和时间，只写和项目进度有关的内容") },
                isError = tried && prompt.isBlank(), supportingText = {
                    Text(if (tried && prompt.isBlank()) "写清要哪几部分、侧重什么" else "${prompt.length} / 2000")
                })
            Text("插入小节", style = MaterialTheme.typography.labelLarge, color = MaterialTheme.colorScheme.onSurfaceVariant)
            FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                COMMON_SECTIONS.forEach { sec ->
                    AssistChip({ prompt = (prompt.trimEnd().let { if (it.isEmpty()) it else it + "\n" } + "## $sec\n").take(2000) }, label = { Text(sec) })
                }
            }
            val sections = draft.sections
            Hint(if (sections.isEmpty()) "用「## 标题」写出想要的小节，总结会按这些小节组织。会议标题、时间、发言人和完整转写会自动附在后面。"
                else "总结会包含：" + sections.joinToString(" · "))
        }
    }
    Button(::save, Modifier.fillMaxWidth().heightIn(min = 48.dp), enabled = dirty || source.id.isEmpty()) { Text(if (source.id.isEmpty()) "保存模板" else "保存修改") }
    if (source.id.isNotEmpty()) {
        DefaultButton(isDefault) { s.summaryTemplateId = source.id; isDefault = true; st.changed() }
        TextButton({ deleting = true }, Modifier.fillMaxWidth()) { Text("删除这个模板", color = MaterialTheme.colorScheme.error) }
    }

    if (asking) AlertDialog(onDismissRequest = { asking = false }, title = { Text("放弃没保存的修改？") },
        text = { Text("这个模板的修改还没保存，返回后会丢失。") },
        confirmButton = { TextButton({ asking = false; onGuard(null); onDone() }) { Text("放弃修改", color = MaterialTheme.colorScheme.error) } },
        dismissButton = { TextButton({ asking = false }) { Text("继续编辑") } })
    if (deleting) AlertDialog(onDismissRequest = { deleting = false }, title = { Text("删除模板「${source.name}」？") },
        text = { Text(if (isDefault) "它是默认模板，删除后默认改用「${s.templates.first().name}」。已经用它生成的总结不受影响。" else "已经用它生成的总结不受影响。") },
        confirmButton = { TextButton({
            deleting = false
            s.customTemplates = s.customTemplates.filter { it.id != source.id }
            if (s.summaryTemplateId == source.id) s.summaryTemplateId = s.templates.first().id
            st.changed(); onGuard(null); onDone()
        }) { Text("删除", color = MaterialTheme.colorScheme.error) } },
        dismissButton = { TextButton({ deleting = false }) { Text("取消") } })
}

@Composable
private fun DefaultButton(isDefault: Boolean, onSet: () -> Unit) {
    if (isDefault) Row(Modifier.fillMaxWidth().padding(vertical = 4.dp), horizontalArrangement = Arrangement.Center, verticalAlignment = Alignment.CenterVertically) {
        StatusTag("默认模板", Tone.BRAND)
        Text("  会后自动总结用它", style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
    } else OutlinedButton(onSet, Modifier.fillMaxWidth().heightIn(min = 48.dp)) { Text("设为默认模板") }
}

@Composable
private fun SectionList(sections: List<String>) {
    Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
        sections.forEachIndexed { i, sec ->
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text("${i + 1}", Modifier.clip(CardShape).background(MaterialTheme.colorScheme.surfaceContainer).padding(horizontal = 8.dp, vertical = 2.dp),
                    style = MaterialTheme.typography.labelMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
                Text("  $sec", style = MaterialTheme.typography.bodyMedium)
            }
        }
    }
}
