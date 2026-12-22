package com.ivy.sharedwallet.ui

import android.annotation.SuppressLint
import android.app.PendingIntent
import android.content.Context
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.lifecycle.viewModelScope
import com.ivy.data.workspace.WorkspaceRegistry
import com.ivy.sharedwallet.R
import com.ivy.sharedwallet.data.DocumentFileTransport
import com.ivy.sharedwallet.data.SharedWorkspacesManager
import com.ivy.sharedwallet.data.WorkspaceInfo
import com.ivy.sharedwallet.drive.GoogleDriveConsentRequiredException
import com.ivy.sharedwallet.drive.GoogleDriveLedgerAuth
import com.ivy.sharedwallet.drive.SharedDrivePickerConfigProvider
import com.ivy.sharedwallet.drive.SharedDrivePickerPage
import com.ivy.sharedwallet.engine.SharedLedgerException
import com.ivy.sharedwallet.engine.SyncStep
import com.ivy.sharedwallet.work.SharedLedgerSyncScheduler
import com.ivy.ui.ComposeViewModel
import dagger.hilt.android.lifecycle.HiltViewModel
import dagger.hilt.android.qualifiers.ApplicationContext
import kotlinx.collections.immutable.ImmutableList
import kotlinx.collections.immutable.persistentListOf
import kotlinx.collections.immutable.toImmutableList
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import timber.log.Timber
import java.text.DateFormat
import java.util.Date
import javax.inject.Inject

@SuppressLint("StaticFieldLeak")
@HiltViewModel
class SharedWalletViewModel @Inject constructor(
    @ApplicationContext
    private val context: Context,
    private val manager: SharedWorkspacesManager,
    private val scheduler: SharedLedgerSyncScheduler,
    private val driveAuth: GoogleDriveLedgerAuth,
    private val pickerConfig: SharedDrivePickerConfigProvider,
) : ComposeViewModel<SharedWalletUiState, SharedWalletUiEvent>() {

    private var workspaces by mutableStateOf<ImmutableList<WorkspaceItem>>(persistentListOf())
    private var busy by mutableStateOf(false)
    private var busyStatus by mutableStateOf<String?>(null)
    private var message by mutableStateOf<String?>(null)
    private var joined by mutableStateOf<WorkspaceItem?>(null)
    private var memberName by mutableStateOf("")
    private var consentRequest by mutableStateOf<PendingIntent?>(null)
    private var drivePickerHtml by mutableStateOf<String?>(null)
    private var pendingDriveJoinMemberName: String = ""
    private var pendingConsentAction: (suspend () -> Unit)? = null

    private val prefs = context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)

    init {
        memberName = prefs.getString(KEY_MEMBER_NAME, null).orEmpty()
        refresh()
    }

    @Composable
    override fun uiState(): SharedWalletUiState = SharedWalletUiState(
        workspaces = workspaces,
        busy = busy,
        busyStatus = busyStatus,
        message = message,
        memberName = memberName,
        joined = joined,
        consentRequest = consentRequest,
        drivePickerHtml = drivePickerHtml,
    )

    @Suppress("CyclomaticComplexMethod")
    override fun onEvent(event: SharedWalletUiEvent) {
        when (event) {
            is SharedWalletUiEvent.Create -> launchAction { manager.createWorkspace(event.name) }
            is SharedWalletUiEvent.Rename -> launchAction { manager.renameWorkspace(event.id, event.name) }
            is SharedWalletUiEvent.Delete -> launchAction { manager.deleteWorkspace(event.id) }
            is SharedWalletUiEvent.SwitchTo -> manager.switchTo(event.id)
            is SharedWalletUiEvent.Share -> launchAction {
                rememberMemberName(event.memberName)
                manager.share(event.id, event.location, event.memberName, onStep = ::updateBusyStatus)
                scheduler.schedulePeriodic()
                message = context.getString(R.string.sw_shared_ok)
            }

            is SharedWalletUiEvent.ShareViaGoogleDrive -> launchAction {
                rememberMemberName(event.memberName)
                manager.shareViaGoogleDrive(event.id, event.memberName, onStep = ::updateBusyStatus)
                scheduler.schedulePeriodic()
                message = context.getString(R.string.sw_shared_drive_ok)
            }

            is SharedWalletUiEvent.ShareViaWebDav -> launchAction {
                rememberMemberName(event.memberName)
                manager.shareViaWebDav(
                    workspaceId = event.id,
                    url = event.url,
                    username = event.username,
                    password = event.password,
                    memberName = event.memberName,
                    onStep = ::updateBusyStatus,
                )
                scheduler.schedulePeriodic()
                message = context.getString(R.string.sw_synced, 0, 0, 1)
            }

            is SharedWalletUiEvent.Join -> launchAction {
                rememberMemberName(event.memberName)
                val workspace = manager.join(event.location, event.memberName, onStep = ::updateBusyStatus)
                scheduler.schedulePeriodic()
                joined = load().firstOrNull { it.id == workspace.id }
            }

            is SharedWalletUiEvent.StartJoinViaGoogleDrive -> startJoinViaGoogleDrive(event.memberName)
            is SharedWalletUiEvent.DriveFilePicked -> onDriveFilePicked(event)
            SharedWalletUiEvent.DrivePickerCancelled -> drivePickerHtml = null
            is SharedWalletUiEvent.DrivePickerFailed -> {
                drivePickerHtml = null
                message = context.getString(R.string.sw_error_drive_picker_failed, event.error)
            }

            is SharedWalletUiEvent.JoinViaWebDav -> launchAction {
                rememberMemberName(event.memberName)
                val workspace = manager.joinViaWebDav(
                    url = event.url,
                    username = event.username,
                    password = event.password,
                    memberName = event.memberName,
                    onStep = ::updateBusyStatus,
                )
                scheduler.schedulePeriodic()
                joined = load().firstOrNull { it.id == workspace.id }
            }

            is SharedWalletUiEvent.StopSharing -> launchAction { manager.stopSharing(event.id) }
            is SharedWalletUiEvent.Sync -> launchAction {
                val report = manager.sync(event.id, onStep = ::updateBusyStatus)
                message = context.getString(R.string.sw_synced, report.received, report.deleted, report.sent)
            }

            SharedWalletUiEvent.ConsentLaunched -> consentRequest = null
            is SharedWalletUiEvent.ConsentResult -> onConsentResult(event)
            SharedWalletUiEvent.DismissMessage -> message = null
            SharedWalletUiEvent.DismissJoined -> joined = null
        }
    }

    private fun startJoinViaGoogleDrive(name: String) {
        rememberMemberName(name)
        pendingDriveJoinMemberName = name
        val config = pickerConfig.config()
        if (!config.isConfigured) {
            message = context.getString(R.string.sw_error_drive_picker_unconfigured)
            return
        }
        launchAction {
            val token = driveAuth.accessToken()
            val title = context.getString(R.string.sw_drive_picker_title)
            drivePickerHtml = SharedDrivePickerPage.html(config, token, title)
        }
    }

    private fun onDriveFilePicked(event: SharedWalletUiEvent.DriveFilePicked) {
        drivePickerHtml = null
        launchAction {
            val workspace = manager.joinViaGoogleDrive(
                fileId = event.fileId,
                fileName = event.fileName,
                memberName = pendingDriveJoinMemberName,
                onStep = ::updateBusyStatus,
            )
            scheduler.schedulePeriodic()
            joined = load().firstOrNull { it.id == workspace.id }
        }
    }

    private fun onConsentResult(event: SharedWalletUiEvent.ConsentResult) {
        val action = pendingConsentAction
        pendingConsentAction = null
        if (event.granted && driveAuth.handleConsentResult(event.data) && action != null) {
            launchAction(action)
        } else {
            message = context.getString(R.string.sw_error_consent_denied)
        }
    }

    private fun launchAction(action: suspend () -> Unit) {
        if (busy) return
        viewModelScope.launch {
            busy = true
            try {
                action()
            } catch (e: GoogleDriveConsentRequiredException) {
                pendingConsentAction = action
                consentRequest = e.pendingIntent
            } catch (e: Exception) {
                Timber.e(e, "Shared workspace action failed")
                message = e.toUserMessage()
            } finally {
                refresh()
                busy = false
                busyStatus = null
            }
        }
    }

    private fun updateBusyStatus(step: SyncStep) {
        val textRes = when (step) {
            SyncStep.READING -> R.string.sw_status_reading
            SyncStep.SAVING_LOCAL -> R.string.sw_status_saving
            SyncStep.WRITING -> R.string.sw_status_writing
        }
        viewModelScope.launch(Dispatchers.Main.immediate) {
            if (busy) {
                busyStatus = context.getString(textRes)
            }
        }
    }

    private fun refresh() {
        viewModelScope.launch {
            workspaces = load().toImmutableList()
        }
    }

    private suspend fun load(): List<WorkspaceItem> = withContext(Dispatchers.IO) {
        manager.workspaces().map { it.toItem() }
    }

    private fun WorkspaceInfo.toItem(): WorkspaceItem {
        val sharing = sharing
        return WorkspaceItem(
            id = workspace.id,
            name = workspace.name,
            isActive = isActive,
            canDelete = !isActive && workspace.id != WorkspaceRegistry.DEFAULT_WORKSPACE_ID,
            isShared = sharing != null,
            fileName = fileName ?: sharing?.ledgerName,
            members = sharing?.members?.takeIf { it.isNotEmpty() }?.joinToString { it.name },
            lastSync = sharing?.lastSyncAt?.let {
                DateFormat.getDateTimeInstance(DateFormat.MEDIUM, DateFormat.SHORT).format(Date(it))
            },
            error = sharing?.lastError,
        )
    }

    private fun rememberMemberName(name: String) {
        memberName = name
        prefs.edit().putString(KEY_MEMBER_NAME, name).apply()
    }

    private fun Exception.toUserMessage(): String = when (this) {
        is SharedLedgerException.InvalidDocument -> context.getString(R.string.sw_error_invalid)
        is SharedLedgerException.WrongLedger -> context.getString(R.string.sw_error_wrong)
        is SharedLedgerException.AlreadyShared -> context.getString(R.string.sw_error_already)
        is SharedLedgerException.UnsupportedVersion -> context.getString(R.string.sw_error_version)
        is SharedLedgerException.Conflict -> context.getString(R.string.sw_error_conflict)
        is SharedLedgerException.Unauthorized -> context.getString(R.string.sw_error_unauthorized)
        is SharedLedgerException.Forbidden -> context.getString(R.string.sw_error_forbidden)
        is SharedLedgerException.NotFound -> context.getString(R.string.sw_error_not_found)
        is SharedLedgerException.Timeout -> if (operation == DocumentFileTransport.OPERATION_READ) {
            context.getString(R.string.sw_error_timeout_read)
        } else {
            context.getString(R.string.sw_error_timeout_write)
        }

        else -> context.getString(R.string.sw_error_generic, message ?: javaClass.simpleName)
    }

    companion object {
        private const val PREFS = "shared_wallet"
        private const val KEY_MEMBER_NAME = "member_name"
    }
}
