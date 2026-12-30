package ai.fourhz.meeting.ui

import android.content.Intent
import android.net.Uri
import android.util.Patterns
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.sp
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.LifecycleResumeEffect
import ai.fourhz.meeting.R
import ai.fourhz.meeting.data.*
import ai.fourhz.meeting.service.MeetingController
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.launch

@Composable
internal fun ColumnScope.GlobalAccount(
    settings: Settings, busy: Boolean, working: Boolean, setWorking: (Boolean) -> Unit,
    done: () -> Unit,
) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    var session by remember { mutableStateOf(settings.globalSession()) }
    var register by remember { mutableStateOf(session == null) }
    var email by remember { mutableStateOf(session?.email.orEmpty()) }
    var password by remember { mutableStateOf("") }
    var code by remember { mutableStateOf("") }
    var sent by remember { mutableStateOf(false) }
    var setup by remember { mutableStateOf<MeetingSetup?>(null) }
    var error by remember { mutableStateOf<Int?>(null) }
    var deleting by remember { mutableStateOf(false) }
    var connected by remember { mutableStateOf(settings.globalManaged && settings.region == Region.GLOBAL && settings.configured) }
    val enabled = !working && !busy
    val full = Modifier.fillMaxWidth()
    val action = full.heightIn(min = 50.dp)

    fun runAction(block: suspend () -> Unit) {
        if (working) return
        setWorking(true)
        error = null
        scope.launch {
            try {
                block()
            } catch (e: CancellationException) {
                throw e
            } catch (e: PortalFailure) {
                if (e.messageId == R.string.account_expired) {
                    email = session?.email.orEmpty()
                    session = null
                    setup = null
                    register = false
                }
                if (e.messageId == R.string.account_conflict) {
                    register = false
                    password = ""
                    code = ""
                    sent = false
                }
                error = e.messageId
            } catch (_: Exception) {
                error = R.string.account_failed
            } finally {
                setWorking(false)
            }
        }
    }

    suspend fun connect(account: PortalSession) {
        val url = settings.urlOf(Region.GLOBAL)
        val result = GlobalPortal.bootstrap(account)
        setup = result
        val key = result.key
        if (connected && settings.apiKey == key) return
        connected = false
        if (MeetingController.busy) throw PortalFailure(R.string.connect_busy)
        val failure = testConnection(url, key)
        if (failure != null) throw PortalFailure(R.string.account_probe)
        if (MeetingController.busy) throw PortalFailure(R.string.connect_busy)
        settings.saveConnection(Region.GLOBAL, url, key, managed = true)
        connected = true
    }

    val account = session
    if (busy) Text(stringResource(R.string.connect_busy))
    if (account == null) {
        Spacer(Modifier.height(12.dp))
        Text(stringResource(if (register) R.string.account_create else R.string.account_welcome), full,
            style = MaterialTheme.typography.headlineMedium, fontWeight = FontWeight.SemiBold, textAlign = TextAlign.Center)
        Text(stringResource(if (register) R.string.account_signup_hint else R.string.account_auto), full, textAlign = TextAlign.Center,
            color = MaterialTheme.colorScheme.onSurfaceVariant, style = MaterialTheme.typography.bodyMedium)
        error?.let { Text(stringResource(it), color = MaterialTheme.colorScheme.error) }
        Spacer(Modifier.height(8.dp))
        val fieldShape = RoundedCornerShape(16.dp)
        val fieldColors = TextFieldDefaults.colors(
            focusedContainerColor = Color(0xfff4f4f5), unfocusedContainerColor = Color(0xfff4f4f5),
            focusedIndicatorColor = Color.Transparent, unfocusedIndicatorColor = Color.Transparent,
            disabledIndicatorColor = Color.Transparent,
        )
        TextField(email, { email = it; sent = false; code = ""; error = null }, full, enabled = enabled, shape = fieldShape, colors = fieldColors,
            label = { Text(stringResource(R.string.account_email)) }, singleLine = true,
            keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Email))
        val address = email.trim()
        val valid = Patterns.EMAIL_ADDRESS.matcher(address).matches()
        if (register) {
            Row(full, verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                TextField(code, { code = it.trim() }, Modifier.weight(1f), enabled = enabled, singleLine = true, shape = fieldShape, colors = fieldColors,
                    label = { Text(stringResource(R.string.account_code)) }, keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number))
                TextButton(enabled = enabled && valid, onClick = {
                    runAction { sent = false; GlobalPortal.sendCode(address); sent = true }
                }) { Text(stringResource(R.string.account_send)) }
            }
            if (sent) Text(stringResource(R.string.account_sent), style = MaterialTheme.typography.bodySmall)
        }
        TextField(password, { password = it }, full, enabled = enabled, singleLine = true, shape = fieldShape, colors = fieldColors,
            label = { Text(stringResource(R.string.account_password)) }, visualTransformation = PasswordVisualTransformation(),
            keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Password))
        if (register) Text(stringResource(R.string.account_rule), style = MaterialTheme.typography.bodySmall)
        Button(enabled = enabled && valid && password.isNotEmpty() && (!register || code.isNotBlank()), modifier = full.heightIn(min = 56.dp), onClick = {
            runAction {
                val signed = GlobalPortal.authenticate(address, password, code.takeIf { register },
                    if (register) AppProof.create(context, address) else null)
                password = ""
                code = ""
                settings.saveGlobalSession(signed)
                connected = false
                session = signed
                connect(signed)
            }
        }) { Text(stringResource(if (register) R.string.account_get_started else R.string.account_connect), fontSize = 16.sp) }
        TextButton(enabled = enabled, modifier = Modifier.align(Alignment.CenterHorizontally), onClick = {
            register = !register
            code = ""
            password = ""
            sent = false
            error = null
        }) {
            Text(stringResource(if (register) R.string.account_existing else R.string.account_new))
        }
    } else {
        fun refresh() = runAction { connect(account) }
        LifecycleResumeEffect(account) {
            if (!working) refresh()
            onPauseOrDispose { }
        }
        Text(account.email, style = MaterialTheme.typography.titleMedium)
        Row(full, verticalAlignment = Alignment.CenterVertically) {
            Column(Modifier.weight(1f)) {
                Text(stringResource(R.string.account_balance), style = MaterialTheme.typography.bodySmall)
                Text(setup?.balance ?: "—", style = MaterialTheme.typography.headlineSmall)
            }
            TextButton(enabled = !working, onClick = { refresh() }) { Text(stringResource(R.string.account_refresh)) }
        }
        setup?.let { result ->
            when (result.state) {
                "available" -> Button(enabled = enabled, modifier = action, onClick = {
                    runAction {
                        val url = GlobalPortal.claimUrl(account, result.id)
                        runCatching { context.startActivity(Intent(Intent.ACTION_VIEW, Uri.parse(url))) }
                            .onFailure { error = R.string.account_browser_failed }
                    }
                }) { Text(stringResource(R.string.account_redeem)) }
                "claimed" -> Text(stringResource(R.string.account_claimed, result.name))
                "conflict" -> Text(stringResource(R.string.account_other_offer))
            }
        }
        if (connected) {
            Button(done, action, enabled = !working) { Text(stringResource(R.string.account_done)) }
        } else {
            Button({ runAction { connect(account) } }, action, enabled = enabled) { Text(stringResource(R.string.account_retry)) }
        }
        TextButton(enabled = enabled, onClick = {
            settings.signOutGlobal()
            session = null
            setup = null
            register = false
            error = null
            connected = false
        }) { Text(stringResource(R.string.account_signout)) }
        TextButton(enabled = enabled, onClick = { error = null; deleting = true }) {
            Text(stringResource(R.string.account_delete), color = MaterialTheme.colorScheme.error)
        }
        if (deleting) {
            var confirm by remember { mutableStateOf("") }
            AlertDialog(onDismissRequest = { if (!working) deleting = false },
                title = { Text(stringResource(R.string.account_delete)) },
                text = {
                    Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
                        Text(stringResource(R.string.account_delete_info))
                        OutlinedTextField(confirm, { confirm = it; error = null }, full, enabled = enabled, singleLine = true,
                            label = { Text(stringResource(R.string.account_password)) },
                            visualTransformation = PasswordVisualTransformation(),
                            keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Password))
                        error?.let { Text(stringResource(it), color = MaterialTheme.colorScheme.error) }
                    }
                },
                confirmButton = {
                    TextButton(enabled = enabled && confirm.isNotEmpty(), onClick = {
                        runAction {
                            GlobalPortal.deleteAccount(account, confirm)
                            settings.signOutGlobal()
                            deleting = false
                            session = null
                            setup = null
                            email = ""
                            register = true
                            connected = false
                        }
                    }) { Text(stringResource(R.string.account_delete_confirm), color = MaterialTheme.colorScheme.error) }
                },
                dismissButton = { TextButton(enabled = !working, onClick = { deleting = false }) { Text(stringResource(android.R.string.cancel)) } })
        }
    }
    if (working) LinearProgressIndicator(Modifier.fillMaxWidth())
    if (account != null) error?.let { Text(stringResource(it), color = MaterialTheme.colorScheme.error) }
}
