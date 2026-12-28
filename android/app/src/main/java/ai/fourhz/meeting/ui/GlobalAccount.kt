package ai.fourhz.meeting.ui

import android.content.Intent
import android.net.Uri
import android.util.Patterns
import androidx.compose.foundation.layout.*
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
import ai.fourhz.meeting.stream.StreamFailure
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.launch

@Composable
internal fun ColumnScope.GlobalAccount(
    settings: Settings, busy: Boolean, working: Boolean, setWorking: (Boolean) -> Unit,
    done: () -> Unit, manual: () -> Unit,
) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    var session by remember { mutableStateOf(settings.globalSession()) }
    var register by remember { mutableStateOf(session == null) }
    var email by remember { mutableStateOf(session?.email.orEmpty()) }
    var password by remember { mutableStateOf("") }
    var code by remember { mutableStateOf("") }
    var sent by remember { mutableStateOf(false) }
    var balance by remember { mutableStateOf<String?>(null) }
    var error by remember { mutableStateOf<Int?>(null) }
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
                    session = null
                    balance = null
                    register = false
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
        val key = settings.pendingGlobalKey.ifEmpty {
            GlobalPortal.meetingKey(account).also { settings.pendingGlobalKey = it }
        }
        val failure = testConnection(url, key)
        if (failure == StreamFailure.UNAUTHORIZED) settings.pendingGlobalKey = ""
        if (failure != null) throw PortalFailure(R.string.account_probe)
        if (MeetingController.busy) throw PortalFailure(R.string.connect_busy)
        settings.saveConnection(Region.GLOBAL, url, key, managed = true)
        connected = true
    }

    val account = session
    if (busy) Text(stringResource(R.string.connect_busy))
    if (account == null) {
        Row(full, horizontalArrangement = Arrangement.spacedBy(10.dp)) {
            for (newAccount in listOf(true, false)) {
                FilterChip(selected = register == newAccount, enabled = enabled, onClick = {
                    register = newAccount
                    code = ""
                    password = ""
                    sent = false
                    error = null
                }, label = { Text(stringResource(if (newAccount) R.string.account_register else R.string.account_login)) })
            }
        }
        OutlinedTextField(email, { email = it; sent = false; code = ""; error = null }, full, enabled = enabled,
            label = { Text(stringResource(R.string.account_email)) }, singleLine = true,
            keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Email))
        val address = email.trim()
        val valid = Patterns.EMAIL_ADDRESS.matcher(address).matches()
        if (register) {
            Row(full, verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                OutlinedTextField(code, { code = it.trim() }, Modifier.weight(1f), enabled = enabled, singleLine = true,
                    label = { Text(stringResource(R.string.account_code)) }, keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number))
                TextButton(enabled = enabled && valid, onClick = {
                    runAction { sent = false; GlobalPortal.sendCode(address); sent = true }
                }) { Text(stringResource(R.string.account_send)) }
            }
            if (sent) Text(stringResource(R.string.account_sent), style = MaterialTheme.typography.bodySmall)
        }
        OutlinedTextField(password, { password = it }, full, enabled = enabled, singleLine = true,
            label = { Text(stringResource(R.string.account_password)) }, visualTransformation = PasswordVisualTransformation(),
            keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Password))
        if (register) Text(stringResource(R.string.account_rule), style = MaterialTheme.typography.bodySmall)
        Text(stringResource(R.string.account_auto), style = MaterialTheme.typography.bodyMedium)
        Button(enabled = enabled && valid && password.isNotEmpty() && (!register || code.isNotBlank()), modifier = action, onClick = {
            runAction {
                val signed = GlobalPortal.authenticate(address, password, code.takeIf { register })
                password = ""
                code = ""
                settings.saveGlobalSession(signed)
                connected = false
                session = signed
                balance = GlobalPortal.balance(signed)
                connect(signed)
            }
        }) { Text(stringResource(if (register) R.string.account_get_started else R.string.account_connect)) }
    } else {
        fun refresh() = runAction { balance = null; balance = GlobalPortal.balance(account) }
        LifecycleResumeEffect(account) {
            if (!working) refresh()
            onPauseOrDispose { }
        }
        Text(account.email, style = MaterialTheme.typography.titleMedium)
        Row(full, verticalAlignment = Alignment.CenterVertically) {
            Column(Modifier.weight(1f)) {
                Text(stringResource(R.string.account_balance), style = MaterialTheme.typography.bodySmall)
                Text(balance ?: "—", style = MaterialTheme.typography.headlineSmall)
            }
            TextButton(enabled = !working, onClick = { refresh() }) { Text(stringResource(R.string.account_refresh)) }
        }
        OutlinedButton(enabled = !working, modifier = action, onClick = {
            runCatching { context.startActivity(Intent(Intent.ACTION_VIEW, Uri.parse(GlobalPortal.vouchers))) }
                .onFailure { error = R.string.account_browser_failed }
        }) { Text(stringResource(R.string.account_redeem)) }
        Text(stringResource(R.string.account_web_hint), style = MaterialTheme.typography.bodyMedium)
        if (connected) {
            Button(done, action, enabled = !working) { Text(stringResource(R.string.account_done)) }
        } else {
            Button({ runAction { connect(account) } }, action, enabled = enabled) { Text(stringResource(R.string.account_retry)) }
        }
        TextButton(enabled = enabled, onClick = {
            settings.signOutGlobal()
            session = null
            balance = null
            register = false
            error = null
            connected = false
        }) { Text(stringResource(R.string.account_signout)) }
    }
    if (working) LinearProgressIndicator(Modifier.fillMaxWidth())
    error?.let { Text(stringResource(it), color = MaterialTheme.colorScheme.error) }
    TextButton(manual, Modifier.align(Alignment.CenterHorizontally), enabled = enabled) {
        Text(stringResource(R.string.account_manual))
    }
}
