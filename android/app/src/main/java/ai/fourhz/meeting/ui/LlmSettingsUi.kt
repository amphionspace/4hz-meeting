package ai.fourhz.meeting.ui

import ai.fourhz.meeting.data.Settings
import ai.fourhz.meeting.summary.LlmClient
import ai.fourhz.meeting.summary.LlmException
import ai.fourhz.meeting.summary.LlmModel
import ai.fourhz.meeting.summary.Providers
import ai.fourhz.meeting.summary.SummaryTemplate
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.CheckCircle
import androidx.compose.material.icons.outlined.WarningAmber
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Switch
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
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.util.UUID

/**
 * 设置页里和大模型有关的三块：大模型列表、自动认名字、会议总结（模板、默认模型、自动总结）。
 * [Section] 由调用方传入，保持和设置页其他分组一样的样式。
 */
@Composable
fun LlmSettings(s: Settings, section: @Composable (String) -> Unit) {
    var version by remember { mutableIntStateOf(0) }
    val models = remember(version) { s.models }
    val templates = remember(version) { s.templates }
    var editing by remember { mutableStateOf<LlmModel?>(null) }
    var adding by remember { mutableStateOf(false) }
    var pick by remember { mutableStateOf<String?>(null) } // naming / template / model
    var editingTemplate by remember { mutableStateOf<SummaryTemplate?>(null) }
    var namingOn by remember { mutableStateOf(s.llmEnabled) }
    var autoOn by remember { mutableStateOf(s.summaryAuto) }
    fun changed() { version++ }

    section("大模型")
    Text("会议总结和自动认名字都用这里的大模型，支持 OpenAI 兼容接口（https）。Key 加密保存在手机上。", style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
    if (models.isEmpty()) Text("还没有添加", style = MaterialTheme.typography.bodyMedium)
    models.forEach { m ->
        Row(Modifier.fillMaxWidth().clickable { editing = m }.padding(vertical = 6.dp), verticalAlignment = Alignment.CenterVertically) {
            Column(Modifier.weight(1f)) {
                Text(m.name, maxLines = 1, overflow = TextOverflow.Ellipsis)
                Text(if (m.valid) m.detail else "没填完整，点这里补全", style = MaterialTheme.typography.bodySmall,
                    color = if (m.valid) MaterialTheme.colorScheme.onSurfaceVariant else MaterialTheme.colorScheme.error, maxLines = 1, overflow = TextOverflow.Ellipsis)
            }
            Text("编辑", color = MaterialTheme.colorScheme.primary, style = MaterialTheme.typography.labelLarge)
        }
    }
    OutlinedButton({ adding = true }) { Text("添加大模型") }

    section("会议总结")
    Row(verticalAlignment = Alignment.CenterVertically) {
        Column(Modifier.weight(1f)) {
            Text("会后自动总结")
            Text(if (models.isEmpty()) "先添加一个大模型" else "每场会议保存后，用下面的默认模板和模型生成一份总结；详情页随时可以换模板再生成",
                style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
        }
        Switch(autoOn && models.isNotEmpty(), { autoOn = it; s.summaryAuto = it }, enabled = models.isNotEmpty())
    }
    ChoiceRow("默认模板", templates.firstOrNull { it.id == s.summaryTemplateId }?.name ?: "未选择") { pick = "template" }
    ChoiceRow("默认模型", models.firstOrNull { it.id == s.summaryModelId }?.name ?: "未选择", enabled = models.isNotEmpty()) { pick = "model" }
    Text("模板", style = MaterialTheme.typography.bodyMedium)
    templates.forEach { t ->
        Row(Modifier.fillMaxWidth().clickable { editingTemplate = t }.padding(vertical = 6.dp), verticalAlignment = Alignment.CenterVertically) {
            Column(Modifier.weight(1f)) {
                Text(t.name + if (t.builtIn) "（内置）" else "", maxLines = 1, overflow = TextOverflow.Ellipsis)
                Text(t.prompt.lineSequence().firstOrNull { it.isNotBlank() } ?: "", style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant, maxLines = 1, overflow = TextOverflow.Ellipsis)
            }
            Text(if (t.builtIn) "查看" else "编辑", color = MaterialTheme.colorScheme.primary, style = MaterialTheme.typography.labelLarge)
        }
    }
    OutlinedButton({ editingTemplate = SummaryTemplate("", "", "") }) { Text("新建模板") }

    section("自动认名字（可选）")
    Row(verticalAlignment = Alignment.CenterVertically) {
        Text("开会时用大模型从对话里认出名字、修正错字", Modifier.weight(1f), style = MaterialTheme.typography.bodyMedium)
        Switch(namingOn, { namingOn = it; s.llmEnabled = it }, enabled = models.isNotEmpty() || namingOn)
    }
    if (namingOn) {
        ChoiceRow("使用的模型", s.namingModel?.name ?: "先在上面添加大模型", enabled = models.isNotEmpty()) { pick = "naming" }
        Text("这个模型由转写服务调用，地址要能从公网访问。转写文字会发给它，失败时只是不认名字，录音和转写不受影响。", style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
    }

    if (adding || editing != null) ModelDialog(editing, onDismiss = { adding = false; editing = null }, onSave = { m ->
        s.models = if (models.any { it.id == m.id }) models.map { if (it.id == m.id) m else it } else models + m
        if (models.isEmpty()) { s.summaryModelId = m.id; s.namingModelId = m.id }
        adding = false; editing = null; changed()
    }, onDelete = { m ->
        val rest = models.filter { it.id != m.id }
        s.models = rest
        if (s.summaryModelId == m.id) s.summaryModelId = rest.firstOrNull()?.id ?: ""
        if (s.namingModelId == m.id) s.namingModelId = rest.firstOrNull()?.id ?: ""
        if (rest.isEmpty()) { s.summaryAuto = false; autoOn = false }
        editing = null; changed()
    })
    editingTemplate?.let { t -> TemplateDialog(t, onDismiss = { editingTemplate = null }, onCopy = { editingTemplate = SummaryTemplate("", t.name + " 副本", t.prompt) }, onSave = { saved ->
        val custom = s.customTemplates
        val next = if (saved.id.isEmpty()) saved.copy(id = UUID.randomUUID().toString()) else saved
        s.customTemplates = if (custom.any { it.id == next.id }) custom.map { if (it.id == next.id) next else it } else custom + next
        editingTemplate = null; changed()
    }, onDelete = {
        s.customTemplates = s.customTemplates.filter { it.id != t.id }
        if (s.summaryTemplateId == t.id) s.summaryTemplateId = s.templates.first().id
        editingTemplate = null; changed()
    }) }
    when (pick) {
        "template" -> PickDialog("默认模板", templates.map { it.id to it.name }, s.summaryTemplateId, { pick = null }) { s.summaryTemplateId = it; pick = null; changed() }
        "model" -> PickDialog("默认模型", models.map { it.id to it.name }, s.summaryModelId, { pick = null }) { s.summaryModelId = it; pick = null; changed() }
        "naming" -> PickDialog("自动认名字用的模型", models.map { it.id to it.name }, s.namingModel?.id ?: "", { pick = null }) { s.namingModelId = it; pick = null; changed() }
    }
}

@Composable
private fun ChoiceRow(label: String, value: String, enabled: Boolean = true, onClick: () -> Unit) {
    Row(Modifier.fillMaxWidth().clickable(enabled = enabled, onClick = onClick).padding(vertical = 6.dp), verticalAlignment = Alignment.CenterVertically) {
        Text(label, Modifier.weight(1f))
        Text("$value  ›", color = if (enabled) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.onSurfaceVariant, maxLines = 1, overflow = TextOverflow.Ellipsis)
    }
}

@Composable
private fun PickDialog(title: String, options: List<Pair<String, String>>, selected: String, onDismiss: () -> Unit, onPick: (String) -> Unit) {
    AlertDialog(onDismissRequest = onDismiss, title = { Text(title) }, text = {
        Column(Modifier.verticalScroll(rememberScrollState())) { options.forEach { (id, name) -> Choice(name, null, id == selected, true) { onPick(id) } } }
    }, confirmButton = { TextButton(onDismiss) { Text("取消") } })
}

/**
 * 添加 / 编辑一个大模型。先选服务商：官方服务商自动填好接口地址和常用模型，只要填 Key；「中转站 / 自定义」自己填地址。
 * 模型可以从接口拉取列表来选；测试时接口说要选模型，会自动拉取列表。测试通过后保存实际可用的地址（可能自动补了 /v1）。
 */
@Composable
private fun ModelDialog(initial: LlmModel?, onDismiss: () -> Unit, onSave: (LlmModel) -> Unit, onDelete: (LlmModel) -> Unit) {
    var provider by remember { mutableStateOf(initial?.provider ?: Providers.all.first().id) }
    val preset = Providers.find(provider)
    var name by remember { mutableStateOf(initial?.name ?: "") }
    var url by remember { mutableStateOf(initial?.baseUrl ?: preset?.baseUrl ?: "") }
    var model by remember { mutableStateOf(initial?.model ?: preset?.model ?: "") }
    var key by remember { mutableStateOf(initial?.key ?: "") }
    var editUrl by remember { mutableStateOf(false) }
    var busy by remember { mutableStateOf<String?>(null) } // 正在测试… / 正在拉取…
    var result by remember { mutableStateOf<Pair<Boolean, String>?>(null) }
    var choosingProvider by remember { mutableStateOf(false) }
    var modelList by remember { mutableStateOf<List<String>?>(null) }
    var confirmDelete by remember { mutableStateOf(false) }
    val scope = rememberCoroutineScope()
    val custom = preset == null
    val badUrl = url.isNotBlank() && !url.trim().startsWith("https://")
    fun current(base: String = url) = LlmModel(initial?.id ?: UUID.randomUUID().toString(),
        name.trim().ifEmpty { preset?.name ?: model.trim().ifEmpty { base.trim().removePrefix("https://").substringBefore('/') } },
        LlmClient.normalize(base), model.trim(), key.trim(), provider)
    val complete = url.isNotBlank() && !badUrl && key.isNotBlank() && (preset?.model?.isNotEmpty() != false || model.isNotBlank())

    fun fetchModels() {
        busy = "正在拉取模型列表…"; result = null
        scope.launch {
            val r = withContext(Dispatchers.IO) { try { Result.success(LlmClient.listModels(current())) } catch (e: LlmException) { Result.failure(e) } catch (e: Exception) { Result.failure(LlmException("没能拉取模型列表，请手动填写模型名")) } }
            busy = null
            r.onSuccess { (ids, base) -> url = base; modelList = ids }.onFailure { result = false to ((it as? LlmException)?.userMessage ?: "没能拉取模型列表") }
        }
    }
    fun test() {
        busy = "正在测试…"; result = null
        scope.launch {
            val r = withContext(Dispatchers.IO) { try { Result.success(LlmClient.test(current())) } catch (e: LlmException) { Result.failure(e) } catch (e: Exception) { Result.failure(LlmException("测试失败，请检查填写的内容")) } }
            busy = null
            r.onSuccess { url = it.baseUrl; result = true to "可以使用" }.onFailure { e ->
                val le = e as? LlmException
                result = false to (le?.userMessage ?: "测试失败")
                if (le?.needsModel == true) fetchModels()
            }
        }
    }

    AlertDialog(onDismissRequest = { if (busy == null) onDismiss() }, title = { Text(if (initial == null) "添加大模型" else "编辑大模型") }, text = {
        Column(Modifier.verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            Row(Modifier.fillMaxWidth().clickable(enabled = busy == null) { choosingProvider = true }.padding(vertical = 4.dp), verticalAlignment = Alignment.CenterVertically) {
                Text("服务商", Modifier.weight(1f))
                Text("${preset?.name ?: "中转站 / 自定义"}  ›", color = MaterialTheme.colorScheme.primary)
            }
            if (custom || editUrl) OutlinedTextField(url, { url = it; result = null }, Modifier.fillMaxWidth(), label = { Text("接口地址") }, placeholder = { Text("https://api.xxx.com/v1") }, singleLine = true,
                isError = badUrl, supportingText = { Text(if (badUrl) "需要 https 地址" else "中转站一般是 https://api.xxx.com/v1；不确定时先填域名，测试时会自动补全") })
            else Row(verticalAlignment = Alignment.CenterVertically) {
                Text(url, Modifier.weight(1f), style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant, maxLines = 1, overflow = TextOverflow.Ellipsis)
                TextButton({ editUrl = true }) { Text("改地址") }
            }
            OutlinedTextField(key, { key = it; result = null }, Modifier.fillMaxWidth(), label = { Text("API Key") }, singleLine = true, visualTransformation = PasswordVisualTransformation(),
                supportingText = preset?.let { p -> { Text(p.keyHint) } })
            OutlinedTextField(model, { model = it; result = null }, Modifier.fillMaxWidth(), singleLine = true,
                label = { Text(if (preset?.model?.isEmpty() == true) "模型名" else "模型名（选填）") },
                supportingText = { Text(if (preset != null && preset.model.isNotEmpty()) "默认 ${preset.model}，可以点「选择模型」换" else "点「选择模型」从接口拉取；不填就用接口的默认模型") })
            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                OutlinedButton(::fetchModels, enabled = url.isNotBlank() && !badUrl && key.isNotBlank() && busy == null) { Text("选择模型") }
                OutlinedButton(::test, enabled = complete && busy == null) { Text("测试") }
            }
            busy?.let { Text(it, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant) }
            result?.let { (ok, text) -> Row(verticalAlignment = Alignment.Top) {
                Icon(if (ok) Icons.Outlined.CheckCircle else Icons.Outlined.WarningAmber, null, Modifier.size(18.dp), tint = if (ok) Palette.ok else MaterialTheme.colorScheme.error)
                Spacer(Modifier.size(4.dp))
                Text(text, style = MaterialTheme.typography.bodySmall, color = if (ok) MaterialTheme.colorScheme.onSurface else MaterialTheme.colorScheme.error)
            } }
            OutlinedTextField(name, { name = it }, Modifier.fillMaxWidth(), label = { Text("名称（选填）") }, placeholder = { Text(preset?.name ?: "自己看的，如「公司中转」") }, singleLine = true)
            if (initial != null) TextButton({ confirmDelete = true }) { Text("删除这个模型", color = MaterialTheme.colorScheme.error) }
        }
    }, confirmButton = { TextButton({ onSave(current()) }, enabled = complete && busy == null) { Text("保存") } },
        dismissButton = { TextButton(onDismiss, enabled = busy == null) { Text("取消") } })

    if (choosingProvider) PickDialog("服务商", Providers.all.map { it.id to it.name } + (Providers.CUSTOM to "中转站 / 自定义"), provider, { choosingProvider = false }) { id ->
        choosingProvider = false
        if (id != provider) {
            val p = Providers.find(id)
            provider = id; url = p?.baseUrl ?: ""; model = p?.model ?: ""; editUrl = false; result = null
        }
    }
    modelList?.let { ids -> ModelPicker(ids, model, onDismiss = { modelList = null }) { picked -> model = picked; modelList = null; result = null; test() } }

    if (confirmDelete && initial != null) AlertDialog(onDismissRequest = { confirmDelete = false }, title = { Text("删除「${initial.name}」？") },
        text = { Text("它的 Key 会从手机上删除。已经生成的总结不受影响。") },
        confirmButton = { TextButton({ confirmDelete = false; onDelete(initial) }) { Text("删除", color = MaterialTheme.colorScheme.error) } },
        dismissButton = { TextButton({ confirmDelete = false }) { Text("取消") } })
}

/** 从接口拉到的模型列表里选一个；模型多时可以搜。 */
@Composable
private fun ModelPicker(ids: List<String>, selected: String, onDismiss: () -> Unit, onPick: (String) -> Unit) {
    var query by remember { mutableStateOf("") }
    val shown = ids.filter { query.isBlank() || it.contains(query.trim(), ignoreCase = true) }
    AlertDialog(onDismissRequest = onDismiss, title = { Text("选择模型（${ids.size} 个）") }, text = {
        Column {
            if (ids.size > 8) OutlinedTextField(query, { query = it }, Modifier.fillMaxWidth(), placeholder = { Text("搜索，如 deepseek、qwen") }, singleLine = true)
            Column(Modifier.heightIn(max = 360.dp).verticalScroll(rememberScrollState())) {
                shown.forEach { id -> Choice(id, null, id == selected, true) { onPick(id) } }
                if (shown.isEmpty()) Text("没有匹配的模型", Modifier.padding(8.dp), color = MaterialTheme.colorScheme.onSurfaceVariant)
            }
        }
    }, confirmButton = { TextButton(onDismiss) { Text("取消") } })
}

/** 模板：内置的只能看和复制；自建的可以改名、改要求、删除。 */
@Composable
private fun TemplateDialog(t: SummaryTemplate, onDismiss: () -> Unit, onCopy: () -> Unit, onSave: (SummaryTemplate) -> Unit, onDelete: () -> Unit) {
    var name by remember(t) { mutableStateOf(t.name) }
    var prompt by remember(t) { mutableStateOf(t.prompt) }
    var confirmDelete by remember { mutableStateOf(false) }
    AlertDialog(onDismissRequest = onDismiss, title = { Text(if (t.builtIn) t.name else if (t.id.isEmpty()) "新建模板" else "编辑模板") }, text = {
        Column(Modifier.verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            if (t.builtIn) {
                Text(t.prompt, style = MaterialTheme.typography.bodyMedium)
                Text("内置模板不能修改，可以复制一份再改。", style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
            } else {
                OutlinedTextField(name, { name = it.take(20) }, Modifier.fillMaxWidth(), label = { Text("模板名称") }, singleLine = true)
                OutlinedTextField(prompt, { prompt = it.take(2000) }, Modifier.fillMaxWidth().height(240.dp), label = { Text("总结要求") },
                    placeholder = { Text("例如：\n## 结论\n## 待办（负责人 / 时间）\n只写和项目进度有关的内容") })
                Text("写清要哪几部分、侧重什么、多长。会议标题、时间、发言人和完整转写会自动附在后面。", style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                if (t.id.isNotEmpty()) TextButton({ confirmDelete = true }) { Text("删除这个模板", color = MaterialTheme.colorScheme.error) }
            }
        }
    }, confirmButton = {
        if (t.builtIn) TextButton(onCopy) { Text("复制并修改") }
        else TextButton({ onSave(t.copy(name = name.trim(), prompt = prompt.trim())) }, enabled = name.isNotBlank() && prompt.isNotBlank()) { Text("保存") }
    }, dismissButton = { TextButton(onDismiss) { Text(if (t.builtIn) "关闭" else "取消") } })

    if (confirmDelete) AlertDialog(onDismissRequest = { confirmDelete = false }, title = { Text("删除模板「${t.name}」？") }, text = { Text("已经用它生成的总结不受影响。") },
        confirmButton = { TextButton({ confirmDelete = false; onDelete() }) { Text("删除", color = MaterialTheme.colorScheme.error) } },
        dismissButton = { TextButton({ confirmDelete = false }) { Text("取消") } })
}
