package com.ivy.sharedwallet.ui

import android.app.Activity
import android.content.Context
import android.content.Intent
import android.net.Uri
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.IntentSenderRequest
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.CenterAlignedTopAppBar
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Scaffold
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.unit.dp
import com.ivy.navigation.navigation
import com.ivy.navigation.screenScopedViewModel
import com.ivy.sharedwallet.R
import com.ivy.sharedwallet.data.SharedWorkspacesManager
import com.ivy.sharedwallet.drive.SharedDrivePickerDialog
import com.ivy.sharedwallet.webdav.WebDavLedgerTransportProvider

@Composable
fun SharedWalletScreenImpl(
    modifier: Modifier = Modifier,
    viewModel: SharedWalletViewModel = screenScopedViewModel(),
) {
    val uiState = viewModel.uiState()
    val consentLauncher = rememberLauncherForActivityResult(
        ActivityResultContracts.StartIntentSenderForResult()
    ) { result ->
        viewModel.onEvent(
            SharedWalletUiEvent.ConsentResult(
                granted = result.resultCode == Activity.RESULT_OK,
                data = result.data,
            )
        )
    }
    LaunchedEffect(uiState.consentRequest) {
        val pendingIntent = uiState.consentRequest ?: return@LaunchedEffect
        viewModel.onEvent(SharedWalletUiEvent.ConsentLaunched)
        consentLauncher.launch(IntentSenderRequest.Builder(pendingIntent.intentSender).build())
    }

    Box(modifier = modifier) {
        SharedWalletUi(
            uiState = uiState,
            onEvent = viewModel::onEvent,
        )
        uiState.drivePickerHtml?.let { html ->
            SharedDrivePickerDialog(
                html = html,
                onPick = { id, name -> viewModel.onEvent(SharedWalletUiEvent.DriveFilePicked(id, name)) },
                onCancel = { viewModel.onEvent(SharedWalletUiEvent.DrivePickerCancelled) },
                onError = { viewModel.onEvent(SharedWalletUiEvent.DrivePickerFailed(it)) },
            )
        }
    }
}

/**
 * Dialogs of the screen. Only one can be open at a time.
 */
private sealed interface DialogState {
    data object Create : DialogState
    data class Rename(val item: WorkspaceItem) : DialogState
    data class Delete(val item: WorkspaceItem) : DialogState
    data class Switch(val item: WorkspaceItem) : DialogState
    data class StopSharing(val item: WorkspaceItem) : DialogState
    data class ShareMethod(val item: WorkspaceItem) : DialogState
    data class ShareDriveName(val item: WorkspaceItem) : DialogState
    data class ShareWebDav(val item: WorkspaceItem) : DialogState
    data class ShareName(val item: WorkspaceItem) : DialogState
    data object JoinMethod : DialogState
    data object JoinDriveName : DialogState
    data object JoinWebDav : DialogState
    data object JoinName : DialogState
}

private class OpenSharedDocument : ActivityResultContracts.OpenDocument() {
    override fun createIntent(context: Context, input: Array<String>): Intent =
        super.createIntent(context, input).apply {
            removeExtra(Intent.EXTRA_MIME_TYPES)
            addCategory(Intent.CATEGORY_OPENABLE)
            type = "*/*"
            addFlags(
                Intent.FLAG_GRANT_READ_URI_PERMISSION or
                    Intent.FLAG_GRANT_WRITE_URI_PERMISSION or
                    Intent.FLAG_GRANT_PERSISTABLE_URI_PERMISSION
            )
        }
}

private class CreateSharedDocument : ActivityResultContracts.CreateDocument("application/json") {
    override fun createIntent(context: Context, input: String): Intent =
        super.createIntent(context, input).apply {
            addCategory(Intent.CATEGORY_OPENABLE)
            addFlags(
                Intent.FLAG_GRANT_READ_URI_PERMISSION or
                    Intent.FLAG_GRANT_WRITE_URI_PERMISSION or
                    Intent.FLAG_GRANT_PERSISTABLE_URI_PERMISSION
            )
        }
}

@Suppress("LongMethod")
@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun SharedWalletUi(
    uiState: SharedWalletUiState,
    onEvent: (SharedWalletUiEvent) -> Unit,
    modifier: Modifier = Modifier,
) {
    val context = LocalContext.current
    var dialog by remember { mutableStateOf<DialogState?>(null) }
    var pendingShareId by rememberSaveable { mutableStateOf<String?>(null) }
    var pendingMemberName by rememberSaveable { mutableStateOf("") }

    val createFile = rememberLauncherForActivityResult(
        CreateSharedDocument()
    ) { uri: Uri? ->
        val id = pendingShareId
        if (uri != null && id != null) {
            SharedWorkspacesManager.persistUriPermission(context, uri)
            onEvent(SharedWalletUiEvent.Share(id, uri.toString(), pendingMemberName))
        }
        pendingShareId = null
    }
    val openFile = rememberLauncherForActivityResult(
        OpenSharedDocument()
    ) { uri: Uri? ->
        if (uri != null) {
            SharedWorkspacesManager.persistUriPermission(context, uri)
            onEvent(SharedWalletUiEvent.Join(uri.toString(), pendingMemberName))
        }
    }

    val snackbar = remember { SnackbarHostState() }
    val currentOnEvent by rememberUpdatedState(onEvent)
    LaunchedEffect(uiState.message) {
        uiState.message?.let {
            snackbar.showSnackbar(it)
            currentOnEvent(SharedWalletUiEvent.DismissMessage)
        }
    }

    Scaffold(
        modifier = modifier,
        topBar = {
            CenterAlignedTopAppBar(
                title = { Text(stringResource(R.string.sw_title)) },
                navigationIcon = { BackButton() },
            )
        },
        snackbarHost = { SnackbarHost(snackbar) },
    ) { innerPadding ->
        Column(Modifier.padding(innerPadding)) {
            if (uiState.busy) {
                LinearProgressIndicator(Modifier.fillMaxWidth())
                uiState.busyStatus?.let { status ->
                    Text(
                        text = status,
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        modifier = Modifier.padding(horizontal = 16.dp, vertical = 4.dp),
                    )
                }
            }
            LazyColumn(
                contentPadding = PaddingValues(horizontal = 16.dp, vertical = 12.dp),
                verticalArrangement = Arrangement.spacedBy(12.dp),
            ) {
                item {
                    Text(stringResource(R.string.sw_intro), style = MaterialTheme.typography.bodyMedium)
                    Spacer(Modifier.height(8.dp))
                    Text(stringResource(R.string.sw_how_to), style = MaterialTheme.typography.bodySmall)
                }
                items(uiState.workspaces, key = { it.id }) { item ->
                    WorkspaceCard(
                        item = item,
                        enabled = !uiState.busy,
                        onOpen = { dialog = DialogState.Switch(item) },
                        onShare = { dialog = DialogState.ShareMethod(item) },
                        onSync = { onEvent(SharedWalletUiEvent.Sync(item.id)) },
                        onStopSharing = { dialog = DialogState.StopSharing(item) },
                        onRename = { dialog = DialogState.Rename(item) },
                        onDelete = { dialog = DialogState.Delete(item) },
                    )
                }
                item {
                    Button(
                        modifier = Modifier.fillMaxWidth(),
                        enabled = !uiState.busy,
                        onClick = { dialog = DialogState.Create },
                    ) { Text(stringResource(R.string.sw_new_workspace)) }
                    Spacer(Modifier.height(8.dp))
                    OutlinedButton(
                        modifier = Modifier.fillMaxWidth(),
                        enabled = !uiState.busy,
                        onClick = { dialog = DialogState.JoinMethod },
                    ) { Text(stringResource(R.string.sw_join)) }
                }
            }
        }

        SharedWalletDialogs(
            dialog = dialog,
            uiState = uiState,
            onDialogChange = { dialog = it },
            onEvent = onEvent,
            onLaunchSafCreate = { id, name ->
                pendingMemberName = name
                pendingShareId = id
                val workspaceName = uiState.workspaces.firstOrNull { it.id == id }?.name ?: "workspace"
                createFile.launch("$workspaceName.ivyshared.json")
            },
            onLaunchSafOpen = { name ->
                pendingMemberName = name
                openFile.launch(arrayOf("*/*"))
            },
        )
    }
}

@Suppress("LongMethod", "CyclomaticComplexMethod")
@Composable
private fun SharedWalletDialogs(
    dialog: DialogState?,
    uiState: SharedWalletUiState,
    onDialogChange: (DialogState?) -> Unit,
    onEvent: (SharedWalletUiEvent) -> Unit,
    onLaunchSafCreate: (workspaceId: String, memberName: String) -> Unit,
    onLaunchSafOpen: (memberName: String) -> Unit,
) {
    val dismiss = { onDialogChange(null) }
    when (val current = dialog) {
        null -> Unit
        DialogState.Create -> TextInputDialog(
            title = stringResource(R.string.sw_new_workspace),
            label = stringResource(R.string.sw_workspace_name),
            initial = "",
            confirm = stringResource(R.string.sw_create),
            onDismiss = dismiss,
            onConfirm = {
                dismiss()
                onEvent(SharedWalletUiEvent.Create(it))
            },
        )

        is DialogState.Rename -> TextInputDialog(
            title = stringResource(R.string.sw_rename),
            label = stringResource(R.string.sw_workspace_name),
            initial = current.item.name,
            confirm = stringResource(R.string.sw_ok),
            onDismiss = dismiss,
            onConfirm = {
                dismiss()
                onEvent(SharedWalletUiEvent.Rename(current.item.id, it))
            },
        )

        is DialogState.ShareMethod -> MethodChooserDialog(
            title = stringResource(R.string.sw_method_share_title),
            onDismiss = dismiss,
            onDriveApi = { onDialogChange(DialogState.ShareDriveName(current.item)) },
            onWebDav = { onDialogChange(DialogState.ShareWebDav(current.item)) },
            onSaf = { onDialogChange(DialogState.ShareName(current.item)) },
        )

        is DialogState.ShareDriveName -> TextInputDialog(
            title = stringResource(R.string.sw_member_name_title),
            label = stringResource(R.string.sw_member_name_hint),
            initial = uiState.memberName,
            confirm = stringResource(R.string.sw_continue),
            onDismiss = dismiss,
            onConfirm = {
                dismiss()
                onEvent(SharedWalletUiEvent.ShareViaGoogleDrive(current.item.id, it))
            },
        )

        is DialogState.ShareWebDav -> WebDavDialog(
            title = stringResource(R.string.sw_webdav_share_title),
            initialMemberName = uiState.memberName,
            onDismiss = dismiss,
            onConfirm = { memberName, url, username, password ->
                dismiss()
                onEvent(
                    SharedWalletUiEvent.ShareViaWebDav(
                        id = current.item.id,
                        url = url,
                        username = username,
                        password = password,
                        memberName = memberName,
                    )
                )
            },
        )

        is DialogState.ShareName -> TextInputDialog(
            title = stringResource(R.string.sw_member_name_title),
            label = stringResource(R.string.sw_member_name_hint),
            initial = uiState.memberName,
            confirm = stringResource(R.string.sw_continue),
            onDismiss = dismiss,
            onConfirm = {
                dismiss()
                onLaunchSafCreate(current.item.id, it)
            },
        )

        DialogState.JoinMethod -> MethodChooserDialog(
            title = stringResource(R.string.sw_method_join_title),
            onDismiss = dismiss,
            onDriveApi = { onDialogChange(DialogState.JoinDriveName) },
            onWebDav = { onDialogChange(DialogState.JoinWebDav) },
            onSaf = { onDialogChange(DialogState.JoinName) },
        )

        DialogState.JoinDriveName -> TextInputDialog(
            title = stringResource(R.string.sw_member_name_title),
            label = stringResource(R.string.sw_member_name_hint),
            initial = uiState.memberName,
            confirm = stringResource(R.string.sw_continue),
            onDismiss = dismiss,
            onConfirm = {
                dismiss()
                onEvent(SharedWalletUiEvent.StartJoinViaGoogleDrive(it))
            },
        )

        DialogState.JoinWebDav -> WebDavDialog(
            title = stringResource(R.string.sw_webdav_join_title),
            initialMemberName = uiState.memberName,
            onDismiss = dismiss,
            onConfirm = { memberName, url, username, password ->
                dismiss()
                onEvent(
                    SharedWalletUiEvent.JoinViaWebDav(
                        url = url,
                        username = username,
                        password = password,
                        memberName = memberName,
                    )
                )
            },
        )

        DialogState.JoinName -> TextInputDialog(
            title = stringResource(R.string.sw_member_name_title),
            label = stringResource(R.string.sw_member_name_hint),
            initial = uiState.memberName,
            confirm = stringResource(R.string.sw_continue),
            onDismiss = dismiss,
            onConfirm = {
                dismiss()
                onLaunchSafOpen(it)
            },
        )

        is DialogState.Switch -> ConfirmDialog(
            title = stringResource(R.string.sw_switch_title, current.item.name),
            text = stringResource(R.string.sw_switch_text),
            confirm = stringResource(R.string.sw_open),
            onDismiss = dismiss,
            onConfirm = { onEvent(SharedWalletUiEvent.SwitchTo(current.item.id)) },
        )

        is DialogState.Delete -> ConfirmDialog(
            title = stringResource(R.string.sw_delete_title, current.item.name),
            text = stringResource(R.string.sw_delete_text),
            confirm = stringResource(R.string.sw_delete),
            onDismiss = dismiss,
            onConfirm = {
                dismiss()
                onEvent(SharedWalletUiEvent.Delete(current.item.id))
            },
        )

        is DialogState.StopSharing -> ConfirmDialog(
            title = stringResource(R.string.sw_stop_title, current.item.name),
            text = stringResource(R.string.sw_stop_text),
            confirm = stringResource(R.string.sw_stop_sharing),
            onDismiss = dismiss,
            onConfirm = {
                dismiss()
                onEvent(SharedWalletUiEvent.StopSharing(current.item.id))
            },
        )
    }

    uiState.joined?.let { joined ->
        ConfirmDialog(
            title = stringResource(R.string.sw_joined_title, joined.name),
            text = stringResource(R.string.sw_joined_text),
            confirm = stringResource(R.string.sw_open),
            onDismiss = { onEvent(SharedWalletUiEvent.DismissJoined) },
            onConfirm = { onEvent(SharedWalletUiEvent.SwitchTo(joined.id)) },
        )
    }
}

@Composable
private fun MethodChooserDialog(
    title: String,
    onDismiss: () -> Unit,
    onDriveApi: () -> Unit,
    onWebDav: () -> Unit,
    onSaf: () -> Unit,
) {
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(title) },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                MethodOption(
                    title = stringResource(R.string.sw_method_drive_api),
                    description = stringResource(R.string.sw_method_drive_api_desc),
                    onClick = onDriveApi,
                )
                MethodOption(
                    title = stringResource(R.string.sw_method_webdav),
                    description = stringResource(R.string.sw_method_webdav_desc),
                    onClick = onWebDav,
                )
                MethodOption(
                    title = stringResource(R.string.sw_method_saf),
                    description = stringResource(R.string.sw_method_saf_desc),
                    onClick = onSaf,
                )
            }
        },
        confirmButton = {},
        dismissButton = {
            TextButton(onClick = onDismiss) { Text(stringResource(R.string.sw_cancel)) }
        },
    )
}

@Composable
private fun MethodOption(
    title: String,
    description: String,
    onClick: () -> Unit,
) {
    OutlinedButton(
        modifier = Modifier.fillMaxWidth(),
        onClick = onClick,
    ) {
        Column(modifier = Modifier.fillMaxWidth()) {
            Text(text = title, style = MaterialTheme.typography.labelLarge)
            Text(
                text = description,
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }
    }
}

@Composable
private fun WebDavDialog(
    title: String,
    initialMemberName: String,
    onDismiss: () -> Unit,
    onConfirm: (memberName: String, url: String, username: String, password: String) -> Unit,
) {
    var memberName by rememberSaveable { mutableStateOf(initialMemberName) }
    var url by rememberSaveable { mutableStateOf("") }
    var username by rememberSaveable { mutableStateOf("") }
    var password by rememberSaveable { mutableStateOf("") }
    val valid = memberName.isNotBlank() && WebDavLedgerTransportProvider.isWebDavUrl(url.trim())

    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(title) },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                OutlinedTextField(
                    value = memberName,
                    onValueChange = { memberName = it },
                    label = { Text(stringResource(R.string.sw_member_name_hint)) },
                    singleLine = true,
                )
                OutlinedTextField(
                    value = url,
                    onValueChange = { url = it },
                    label = { Text(stringResource(R.string.sw_webdav_url)) },
                    singleLine = true,
                )
                OutlinedTextField(
                    value = username,
                    onValueChange = { username = it },
                    label = { Text(stringResource(R.string.sw_webdav_username)) },
                    singleLine = true,
                )
                OutlinedTextField(
                    value = password,
                    onValueChange = { password = it },
                    label = { Text(stringResource(R.string.sw_webdav_password)) },
                    visualTransformation = PasswordVisualTransformation(),
                    singleLine = true,
                )
            }
        },
        confirmButton = {
            TextButton(
                enabled = valid,
                onClick = { onConfirm(memberName.trim(), url.trim(), username.trim(), password) },
            ) { Text(stringResource(R.string.sw_continue)) }
        },
        dismissButton = {
            TextButton(onClick = onDismiss) { Text(stringResource(R.string.sw_cancel)) }
        },
    )
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun WorkspaceCard(
    item: WorkspaceItem,
    enabled: Boolean,
    onOpen: () -> Unit,
    onShare: () -> Unit,
    onSync: () -> Unit,
    onStopSharing: () -> Unit,
    onRename: () -> Unit,
    onDelete: () -> Unit,
    modifier: Modifier = Modifier,
) {
    Card(modifier = modifier.fillMaxWidth()) {
        Column(Modifier.padding(16.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text(
                    modifier = Modifier.weight(1f),
                    text = item.name,
                    style = MaterialTheme.typography.titleMedium,
                    fontWeight = FontWeight.Bold,
                )
                if (item.isActive) {
                    Spacer(Modifier.width(8.dp))
                    Text(
                        text = stringResource(R.string.sw_active),
                        style = MaterialTheme.typography.labelMedium,
                        color = MaterialTheme.colorScheme.primary,
                    )
                }
            }
            Spacer(Modifier.height(4.dp))
            Text(
                text = if (item.isShared) {
                    stringResource(R.string.sw_shared_in, item.fileName.orEmpty())
                } else {
                    stringResource(R.string.sw_not_shared)
                },
                style = MaterialTheme.typography.bodySmall,
            )
            if (item.isShared) {
                item.members?.let {
                    Text(stringResource(R.string.sw_members, it), style = MaterialTheme.typography.bodySmall)
                }
                Text(
                    text = item.lastSync?.let { stringResource(R.string.sw_last_sync, it) }
                        ?: stringResource(R.string.sw_never_synced),
                    style = MaterialTheme.typography.bodySmall,
                )
                item.error?.let {
                    Text(
                        text = stringResource(R.string.sw_sync_error, it),
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.error,
                    )
                }
            }
            Spacer(Modifier.height(8.dp))
            FlowRow(horizontalArrangement = Arrangement.spacedBy(4.dp)) {
                if (!item.isActive) {
                    TextButton(enabled = enabled, onClick = onOpen) { Text(stringResource(R.string.sw_open)) }
                }
                if (item.isShared) {
                    TextButton(enabled = enabled, onClick = onSync) { Text(stringResource(R.string.sw_sync_now)) }
                    TextButton(enabled = enabled, onClick = onStopSharing) {
                        Text(stringResource(R.string.sw_stop_sharing))
                    }
                } else {
                    TextButton(enabled = enabled, onClick = onShare) { Text(stringResource(R.string.sw_share)) }
                }
                TextButton(enabled = enabled, onClick = onRename) { Text(stringResource(R.string.sw_rename)) }
                if (item.canDelete) {
                    TextButton(enabled = enabled, onClick = onDelete) { Text(stringResource(R.string.sw_delete)) }
                }
            }
        }
    }
}

@Composable
private fun TextInputDialog(
    title: String,
    label: String,
    initial: String,
    confirm: String,
    onDismiss: () -> Unit,
    onConfirm: (String) -> Unit,
) {
    var text by rememberSaveable { mutableStateOf(initial) }
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(title) },
        text = {
            OutlinedTextField(
                value = text,
                onValueChange = { text = it },
                label = { Text(label) },
                singleLine = true,
            )
        },
        confirmButton = {
            TextButton(enabled = text.isNotBlank(), onClick = { onConfirm(text.trim()) }) { Text(confirm) }
        },
        dismissButton = {
            TextButton(onClick = onDismiss) { Text(stringResource(R.string.sw_cancel)) }
        },
    )
}

@Composable
private fun ConfirmDialog(
    title: String,
    text: String,
    confirm: String,
    onDismiss: () -> Unit,
    onConfirm: () -> Unit,
) {
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(title) },
        text = { Text(text) },
        confirmButton = { TextButton(onClick = onConfirm) { Text(confirm) } },
        dismissButton = { TextButton(onClick = onDismiss) { Text(stringResource(R.string.sw_cancel)) } },
    )
}

@Composable
private fun BackButton() {
    val nav = navigation()
    IconButton(onClick = { nav.back() }) {
        Icon(imageVector = Icons.AutoMirrored.Filled.ArrowBack, contentDescription = "Back")
    }
}
