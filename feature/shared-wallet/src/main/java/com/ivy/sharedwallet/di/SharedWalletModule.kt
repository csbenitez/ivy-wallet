package com.ivy.sharedwallet.di

import com.ivy.data.workspace.WorkspaceSyncTrigger
import com.ivy.sharedwallet.data.DocumentFileTransportProvider
import com.ivy.sharedwallet.data.LedgerTransportProvider
import com.ivy.sharedwallet.data.SharedWorkspacesManager
import com.ivy.sharedwallet.drive.GoogleDriveLedgerClient
import com.ivy.sharedwallet.drive.GoogleDriveLedgerRestClient
import com.ivy.sharedwallet.drive.GoogleDriveLedgerTransportProvider
import com.ivy.sharedwallet.webdav.KtorWebDavClient
import com.ivy.sharedwallet.webdav.WebDavClient
import com.ivy.sharedwallet.webdav.WebDavLedgerTransportProvider
import dagger.Binds
import dagger.Module
import dagger.hilt.InstallIn
import dagger.hilt.components.SingletonComponent
import dagger.multibindings.IntoSet

@Module
@InstallIn(SingletonComponent::class)
interface SharedWalletModule {
    @Binds
    @IntoSet
    fun bindDocumentFileTransport(impl: DocumentFileTransportProvider): LedgerTransportProvider

    @Binds
    @IntoSet
    fun bindGoogleDriveTransport(impl: GoogleDriveLedgerTransportProvider): LedgerTransportProvider

    @Binds
    @IntoSet
    fun bindWebDavTransport(impl: WebDavLedgerTransportProvider): LedgerTransportProvider

    @Binds
    fun bindGoogleDriveClient(impl: GoogleDriveLedgerRestClient): GoogleDriveLedgerClient

    @Binds
    fun bindWebDavClient(impl: KtorWebDavClient): WebDavClient

    @Binds
    fun bindWorkspaceSyncTrigger(impl: SharedWorkspacesManager): WorkspaceSyncTrigger
}
