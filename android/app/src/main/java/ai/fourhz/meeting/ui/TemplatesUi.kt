package ai.fourhz.meeting.ui

import ai.fourhz.meeting.R
import ai.fourhz.meeting.data.Settings
import ai.fourhz.meeting.i18n.Lang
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
import androidx.compose.ui.res.stringResource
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

    if (models.isEmpty()) SettingsGroup { SettingRow(Icons.Outlined.SmartToy, stringResource(R.string.template_need_model), stringResource(R.string.template_need_model_hint), value = stringResource(R.string.template_need_model_action), valueTone = Tone.WARN, onClick = onOpenModels) }
    SettingsGroup {
        SwitchRow(stringResource(R.string.template_auto), stringResource(R.string.template_auto_hint, defaultName), auto, enabled = models.isNotEmpty()) { auto = it; s.summaryAuto = it }
        RowDivider()
        SettingRow(null, stringResource(R.string.template_default_model), null, value = models.firstOrNull { it.id == s.summaryModelId }?.name ?: stringResource(R.string.template_not_selected), enabled = models.isNotEmpty()) { pickModel = true }
    }

    Hint(stringResource(R.string.template_list_hint), Modifier.padding(horizontal = 4.dp))
    SettingsGroup(stringResource(R.string.template_group_builtin)) {
        templates.filter { it.builtIn }.forEachIndexed { i, t ->
            if (i > 0) RowDivider()
            TemplateRow(t, t.id == defaultId) { onOpenTemplate(t.id) }
        }
    }
    SettingsGroup(stringResource(R.string.template_group_mine)) {
        val mine = templates.filter { !it.builtIn }
        if (mine.isEmpty()) Hint(stringResource(R.string.template_mine_empty), Modifier.padding(16.dp))
        mine.forEachIndexed { i, t ->
            if (i > 0) RowDivider()
            TemplateRow(t, t.id == defaultId) { onOpenTemplate(t.id) }
        }
        RowDivider()
        SettingRow(Icons.Outlined.Add, stringResource(R.string.template_new), null) { onOpenTemplate("new") }
    }
    if (pickModel) ChoiceDialog(stringResource(R.string.template_default_model), models.map { it.id to it.name }, s.summaryModelId, { pickModel = false }) { s.summaryModelId = it; pickModel = false; st.changed() }
}

@Composable
private fun TemplateRow(t: SummaryTemplate, isDefault: Boolean, onClick: () -> Unit) =
    SettingRow(null, t.name, t.summaryLine.ifEmpty { null }, value = if (isDefault) stringResource(R.string.template_default_tag) else null, valueTone = if (isDefault) Tone.BRAND else null, onClick = onClick)

/** 写自己的模板时可以一键插入的常用小节。 */
private val COMMON_SECTIONS get() = Lang.pick(listOf("会议概要", "讨论要点", "决定事项", "待办事项", "风险与问题", "下一步"),
    listOf("Overview", "Discussion", "Decisions", "Action items", "Risks and issues", "Next steps"))

/**
 * 模板页。[key]：模板 id；「new」新建；「copy:<id>」复制那个模板。
 * 内置模板只读：看用途、会包含的小节和完整要求，可以设为默认、复制并修改。
 * 自己的模板：改名称、适用场合、总结要求；有没保存的修改时返回会先问（[onGuard]）。
 */
@OptIn(ExperimentalLayoutApi::class)
@Composable
fun TemplatePage(s: Settings, key: String, onGuard: ((() -> Unit)?) -> Unit, onDone: () -> Unit, onCopy: (String) -> Unit) {
    val st = rememberLlm(s)
    val copySuffix = stringResource(R.string.template_copy_suffix)
    val source = remember(key) {
        when {
            key == "new" -> SummaryTemplate("", "", "")
            key.startsWith("copy:") -> s.templates.firstOrNull { it.id == key.removePrefix("copy:") }
                ?.let { SummaryTemplate("", (it.name + copySuffix).take(20), it.prompt, description = it.description) } ?: SummaryTemplate("", "", "")
            else -> s.templates.firstOrNull { it.id == key } ?: SummaryTemplate("", "", "")
        }
    }
    var isDefault by remember(key, st.version) { mutableStateOf(source.id.isNotEmpty() && s.summaryTemplateId == source.id) }

    if (source.builtIn) {
        Card {
            Text(source.description, style = MaterialTheme.typography.bodyLarge)
            if (source.sections.isNotEmpty()) {
                Gap(12)
                Text(stringResource(R.string.template_includes), style = MaterialTheme.typography.labelLarge, color = MaterialTheme.colorScheme.onSurfaceVariant)
                Gap(4)
                SectionList(source.sections)
            }
        }
        SettingsGroup(stringResource(R.string.template_prompt_sent)) {
            Text(source.prompt, Modifier.padding(16.dp), style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
        }
        Hint(stringResource(R.string.template_builtin_hint), Modifier.padding(horizontal = 4.dp))
        DefaultButton(isDefault) { s.summaryTemplateId = source.id; isDefault = true; st.changed() }
        OutlinedButton({ onCopy(source.id) }, Modifier.fillMaxWidth().heightIn(min = 48.dp)) { Text(stringResource(R.string.template_copy_edit)) }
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
            OutlinedTextField(name, { name = it.take(20) }, Modifier.fillMaxWidth(), label = { Text(stringResource(R.string.template_name)) }, singleLine = true,
                isError = tried && name.isBlank(), supportingText = { if (tried && name.isBlank()) Text(stringResource(R.string.template_name_error)) })
            OutlinedTextField(description, { description = it.take(40) }, Modifier.fillMaxWidth(), label = { Text(stringResource(R.string.template_description)) }, singleLine = true,
                placeholder = { Text(stringResource(R.string.template_description_placeholder)) })
        }
    }
    SettingsGroup(stringResource(R.string.template_prompt)) {
        Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            OutlinedTextField(prompt, { prompt = it.take(2000) }, Modifier.fillMaxWidth().heightIn(min = 220.dp),
                placeholder = { Text(stringResource(R.string.template_prompt_placeholder)) },
                isError = tried && prompt.isBlank(), supportingText = {
                    Text(if (tried && prompt.isBlank()) stringResource(R.string.template_prompt_error) else "${prompt.length} / 2000")
                })
            Text(stringResource(R.string.template_insert_section), style = MaterialTheme.typography.labelLarge, color = MaterialTheme.colorScheme.onSurfaceVariant)
            FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                COMMON_SECTIONS.forEach { sec ->
                    AssistChip({ prompt = (prompt.trimEnd().let { if (it.isEmpty()) it else it + "\n" } + "## $sec\n").take(2000) }, label = { Text(sec) })
                }
            }
            val sections = draft.sections
            Hint(if (sections.isEmpty()) stringResource(R.string.template_sections_hint)
                else stringResource(R.string.template_sections_list, sections.joinToString(" · ")))
        }
    }
    Button(::save, Modifier.fillMaxWidth().heightIn(min = 48.dp), enabled = dirty || source.id.isEmpty()) { Text(stringResource(if (source.id.isEmpty()) R.string.template_save_new else R.string.template_save_changes)) }
    if (source.id.isNotEmpty()) {
        DefaultButton(isDefault) { s.summaryTemplateId = source.id; isDefault = true; st.changed() }
        TextButton({ deleting = true }, Modifier.fillMaxWidth()) { Text(stringResource(R.string.template_delete), color = MaterialTheme.colorScheme.error) }
    }

    if (asking) AlertDialog(onDismissRequest = { asking = false }, title = { Text(stringResource(R.string.template_discard_title)) },
        text = { Text(stringResource(R.string.template_discard_text)) },
        confirmButton = { TextButton({ asking = false; onGuard(null); onDone() }) { Text(stringResource(R.string.template_discard), color = MaterialTheme.colorScheme.error) } },
        dismissButton = { TextButton({ asking = false }) { Text(stringResource(R.string.template_keep_editing)) } })
    if (deleting) AlertDialog(onDismissRequest = { deleting = false }, title = { Text(stringResource(R.string.template_delete_title, source.name)) },
        text = { Text(if (isDefault) stringResource(R.string.template_delete_default_text, s.templates.first().name) else stringResource(R.string.template_delete_text)) },
        confirmButton = { TextButton({
            deleting = false
            s.customTemplates = s.customTemplates.filter { it.id != source.id }
            if (s.summaryTemplateId == source.id) s.summaryTemplateId = s.templates.first().id
            st.changed(); onGuard(null); onDone()
        }) { Text(stringResource(R.string.template_delete_confirm), color = MaterialTheme.colorScheme.error) } },
        dismissButton = { TextButton({ deleting = false }) { Text(stringResource(R.string.template_cancel)) } })
}

@Composable
private fun DefaultButton(isDefault: Boolean, onSet: () -> Unit) {
    if (isDefault) Row(Modifier.fillMaxWidth().padding(vertical = 4.dp), horizontalArrangement = Arrangement.Center, verticalAlignment = Alignment.CenterVertically) {
        StatusTag(stringResource(R.string.template_default_badge), Tone.BRAND)
        Text("  " + stringResource(R.string.template_default_badge_hint), style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
    } else OutlinedButton(onSet, Modifier.fillMaxWidth().heightIn(min = 48.dp)) { Text(stringResource(R.string.template_set_default)) }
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
