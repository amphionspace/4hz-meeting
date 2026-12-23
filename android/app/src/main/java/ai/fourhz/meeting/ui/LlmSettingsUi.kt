package ai.fourhz.meeting.ui

import ai.fourhz.meeting.R
import ai.fourhz.meeting.data.Settings
import ai.fourhz.meeting.summary.LlmClient
import ai.fourhz.meeting.summary.LlmException
import ai.fourhz.meeting.summary.LlmModel
import androidx.compose.material.icons.outlined.SmartToy
import androidx.compose.material3.Button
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
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.util.UUID

/** 设置里和大模型有关的三个子页面共用的状态：改动后 [version] 加一，列表重新读取。 */
internal class LlmState(val s: Settings) {
    var version by mutableIntStateOf(0)
    fun changed() { version++ }
}

@Composable
internal fun rememberLlm(s: Settings) = remember { LlmState(s) }

/** 设置 → 大模型：列表、添加、编辑、删除。 */
@Composable
fun ModelsPage(s: Settings) {
    val st = rememberLlm(s)
    val models = remember(st.version) { s.models }
    var editing by remember { mutableStateOf<LlmModel?>(null) }
    var adding by remember { mutableStateOf(false) }
    Hint(stringResource(R.string.llm_models_hint), Modifier.padding(horizontal = 4.dp))
    SettingsGroup {
        if (models.isEmpty()) SettingRow(null, stringResource(R.string.llm_models_empty), stringResource(R.string.llm_models_empty_hint)) { adding = true }
        models.forEachIndexed { i, m ->
            if (i > 0) RowDivider()
            SettingRow(Icons.Outlined.SmartToy, m.name, if (m.valid) m.detail else stringResource(R.string.llm_model_incomplete), valueTone = if (m.valid) null else Tone.ERROR) { editing = m }
        }
    }
    Button({ adding = true }, Modifier.fillMaxWidth().height(48.dp)) { Text(stringResource(R.string.llm_add_model)) }
    if (adding || editing != null) ModelDialog(editing, onDismiss = { adding = false; editing = null }, onSave = { m ->
        val list = s.models
        s.models = if (list.any { it.id == m.id }) list.map { if (it.id == m.id) m else it } else list + m
        if (list.isEmpty()) s.summaryModelId = m.id
        adding = false; editing = null; st.changed()
    }, onDelete = { m ->
        val rest = s.models.filter { it.id != m.id }
        s.models = rest
        if (s.summaryModelId == m.id) s.summaryModelId = rest.firstOrNull()?.id ?: ""
        if (rest.isEmpty()) s.summaryAuto = false
        editing = null; st.changed()
    })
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
    val context = LocalContext.current
    val custom = preset == null
    val badUrl = url.isNotBlank() && !url.trim().startsWith("https://")
    fun current(base: String = url) = LlmModel(initial?.id ?: UUID.randomUUID().toString(),
        name.trim().ifEmpty { preset?.name ?: model.trim().ifEmpty { base.trim().removePrefix("https://").substringBefore('/') } },
        LlmClient.normalize(base), model.trim(), key.trim(), provider)
    val complete = url.isNotBlank() && !badUrl && key.isNotBlank() && (preset?.model?.isNotEmpty() != false || model.isNotBlank())

    fun fetchModels() {
        busy = context.getString(R.string.llm_fetching_models); result = null
        scope.launch {
            val r = withContext(Dispatchers.IO) { try { Result.success(LlmClient.listModels(current())) } catch (e: LlmException) { Result.failure(e) } catch (e: Exception) { Result.failure(LlmException(context.getString(R.string.llm_error_list_manual))) } }
            busy = null
            r.onSuccess { (ids, base) -> url = base; modelList = ids }.onFailure { result = false to ((it as? LlmException)?.userMessage ?: context.getString(R.string.llm_error_list)) }
        }
    }
    fun test() {
        busy = context.getString(R.string.llm_testing); result = null
        scope.launch {
            val r = withContext(Dispatchers.IO) { try { Result.success(LlmClient.test(current())) } catch (e: LlmException) { Result.failure(e) } catch (e: Exception) { Result.failure(LlmException(context.getString(R.string.llm_error_test_check))) } }
            busy = null
            r.onSuccess { url = it.baseUrl; result = true to context.getString(R.string.llm_test_ok) }.onFailure { e ->
                val le = e as? LlmException
                result = false to (le?.userMessage ?: context.getString(R.string.llm_error_test))
                if (le?.needsModel == true) fetchModels()
            }
        }
    }

    AlertDialog(onDismissRequest = { if (busy == null) onDismiss() }, title = { Text(stringResource(if (initial == null) R.string.llm_add_model else R.string.llm_edit_model)) }, text = {
        Column(Modifier.verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            Row(Modifier.fillMaxWidth().clickable(enabled = busy == null) { choosingProvider = true }.heightIn(min = 48.dp).padding(vertical = 4.dp), verticalAlignment = Alignment.CenterVertically) {
                Text(stringResource(R.string.llm_provider), Modifier.weight(1f))
                Text("${preset?.name ?: stringResource(R.string.llm_provider_custom)}  ›", color = MaterialTheme.colorScheme.primary)
            }
            if (custom || editUrl) OutlinedTextField(url, { url = it; result = null }, Modifier.fillMaxWidth(), label = { Text(stringResource(R.string.llm_url)) }, placeholder = { Text("https://api.xxx.com/v1") }, singleLine = true,
                isError = badUrl, supportingText = { Text(stringResource(if (badUrl) R.string.llm_url_need_https else R.string.llm_url_hint)) })
            else Row(verticalAlignment = Alignment.CenterVertically) {
                Text(url, Modifier.weight(1f), style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant, maxLines = 1, overflow = TextOverflow.Ellipsis)
                TextButton({ editUrl = true }) { Text(stringResource(R.string.llm_edit_url)) }
            }
            OutlinedTextField(key, { key = it; result = null }, Modifier.fillMaxWidth(), label = { Text("API Key") }, singleLine = true, visualTransformation = PasswordVisualTransformation(),
                supportingText = preset?.let { p -> { Text(p.keyHint) } })
            OutlinedTextField(model, { model = it; result = null }, Modifier.fillMaxWidth(), singleLine = true,
                label = { Text(stringResource(if (preset?.model?.isEmpty() == true) R.string.llm_model_name else R.string.llm_model_name_optional)) },
                supportingText = { Text(if (preset != null && preset.model.isNotEmpty()) stringResource(R.string.llm_model_default_hint, preset.model) else stringResource(R.string.llm_model_hint)) })
            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                OutlinedButton(::fetchModels, Modifier.heightIn(min = 48.dp), enabled = url.isNotBlank() && !badUrl && key.isNotBlank() && busy == null) { Text(stringResource(R.string.llm_choose_model)) }
                OutlinedButton(::test, Modifier.heightIn(min = 48.dp), enabled = complete && busy == null) { Text(stringResource(R.string.llm_test)) }
            }
            // 测试 / 拉取进行中、结果都用提示条：进行中带转圈，失败给中文原因
            busy?.let { Row(Modifier.fillMaxWidth().heightIn(min = 40.dp), verticalAlignment = Alignment.CenterVertically) {
                androidx.compose.material3.CircularProgressIndicator(Modifier.size(16.dp), strokeWidth = 2.dp); Spacer(Modifier.size(8.dp))
                Text(it, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
            } }
            result?.let { (ok, text) -> Banner(if (ok) stringResource(R.string.llm_test_success, text) else text, tone = if (ok) Tone.OK else Tone.ERROR, inset = 0) }
            OutlinedTextField(name, { name = it }, Modifier.fillMaxWidth(), label = { Text(stringResource(R.string.llm_name_optional)) }, placeholder = { Text(preset?.name ?: stringResource(R.string.llm_name_placeholder)) }, singleLine = true)
            if (initial != null) TextButton({ confirmDelete = true }) { Text(stringResource(R.string.llm_delete_model), color = MaterialTheme.colorScheme.error) }
        }
    }, confirmButton = { TextButton({ onSave(current()) }, enabled = complete && busy == null) { Text(stringResource(R.string.llm_save)) } },
        dismissButton = { TextButton(onDismiss, enabled = busy == null) { Text(stringResource(R.string.llm_cancel)) } })

    if (choosingProvider) ChoiceDialog(stringResource(R.string.llm_provider), Providers.all.map { it.id to it.name } + (Providers.CUSTOM to stringResource(R.string.llm_provider_custom)), provider, { choosingProvider = false }) { id ->
        choosingProvider = false
        if (id != provider) {
            val p = Providers.find(id)
            provider = id; url = p?.baseUrl ?: ""; model = p?.model ?: ""; editUrl = false; result = null
        }
    }
    modelList?.let { ids -> ModelPicker(ids, model, onDismiss = { modelList = null }) { picked -> model = picked; modelList = null; result = null; test() } }

    if (confirmDelete && initial != null) AlertDialog(onDismissRequest = { confirmDelete = false }, title = { Text(stringResource(R.string.llm_delete_title, initial.name)) },
        text = { Text(stringResource(R.string.llm_delete_text)) },
        confirmButton = { TextButton({ confirmDelete = false; onDelete(initial) }) { Text(stringResource(R.string.llm_delete), color = MaterialTheme.colorScheme.error) } },
        dismissButton = { TextButton({ confirmDelete = false }) { Text(stringResource(R.string.llm_cancel)) } })
}

/** 从接口拉到的模型列表里选一个；模型多时可以搜。 */
@Composable
private fun ModelPicker(ids: List<String>, selected: String, onDismiss: () -> Unit, onPick: (String) -> Unit) {
    var query by remember { mutableStateOf("") }
    val shown = ids.filter { query.isBlank() || it.contains(query.trim(), ignoreCase = true) }
    AlertDialog(onDismissRequest = onDismiss, title = { Text(pluralStringResource(R.plurals.llm_choose_model_count, ids.size, ids.size)) }, text = {
        Column {
            if (ids.size > 8) OutlinedTextField(query, { query = it }, Modifier.fillMaxWidth(), placeholder = { Text(stringResource(R.string.llm_search_placeholder)) }, singleLine = true)
            Column(Modifier.heightIn(max = 360.dp).verticalScroll(rememberScrollState())) {
                shown.forEach { id -> Choice(id, null, id == selected, true) { onPick(id) } }
                if (shown.isEmpty()) Text(stringResource(R.string.llm_no_match), Modifier.padding(8.dp), color = MaterialTheme.colorScheme.onSurfaceVariant)
            }
        }
    }, confirmButton = { TextButton(onDismiss) { Text(stringResource(R.string.llm_cancel)) } })
}
