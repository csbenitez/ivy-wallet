@file:Suppress("DataClassTypedIDs")

package com.ivy.sharedwallet.ui

import android.app.PendingIntent
import android.content.Intent
import androidx.compose.runtime.Immutable
import kotlinx.collections.immutable.ImmutableList

@Immutable
data class SharedWalletUiState(
    val workspaces: ImmutableList<WorkspaceItem>,
    val busy: Boolean,
    val busyStatus: String?,
    val message: String?,
    val memberName: String,
    val joined: WorkspaceItem?,
    val consentRequest: PendingIntent?,
    val drivePickerHtml: String?,
)

@Immutable
data class WorkspaceItem(
    val id: String,
    val name: String,
    val isActive: Boolean,
    val canDelete: Boolean,
    val isShared: Boolean,
    val fileName: String?,
    val members: String?,
    val lastSync: String?,
    val error: String?,
)

sealed interface SharedWalletUiEvent {
    data class Create(val name: String) : SharedWalletUiEvent
    data class Rename(val id: String, val name: String) : SharedWalletUiEvent
    data class Delete(val id: String) : SharedWalletUiEvent
    data class SwitchTo(val id: String) : SharedWalletUiEvent
    data class Share(val id: String, val location: String, val memberName: String) : SharedWalletUiEvent
    data class ShareViaGoogleDrive(val id: String, val memberName: String) : SharedWalletUiEvent
    data class ShareViaWebDav(
        val id: String,
        val url: String,
        val username: String,
        val password: String,
        val memberName: String,
    ) : SharedWalletUiEvent

    data class Join(val location: String, val memberName: String) : SharedWalletUiEvent
    data class StartJoinViaGoogleDrive(val memberName: String) : SharedWalletUiEvent
    data class DriveFilePicked(val fileId: String, val fileName: String) : SharedWalletUiEvent
    data object DrivePickerCancelled : SharedWalletUiEvent
    data class DrivePickerFailed(val error: String) : SharedWalletUiEvent
    data class JoinViaWebDav(
        val url: String,
        val username: String,
        val password: String,
        val memberName: String,
    ) : SharedWalletUiEvent

    data class StopSharing(val id: String) : SharedWalletUiEvent
    data class Sync(val id: String) : SharedWalletUiEvent
    data object ConsentLaunched : SharedWalletUiEvent
    data class ConsentResult(val granted: Boolean, val data: Intent?) : SharedWalletUiEvent
    data object DismissMessage : SharedWalletUiEvent
    data object DismissJoined : SharedWalletUiEvent
}
