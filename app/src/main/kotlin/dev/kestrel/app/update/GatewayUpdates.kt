package dev.kestrel.app.update

import dev.kestrel.privacy.network.BlockedRequestException
import dev.kestrel.privacy.network.NetworkGateway
import dev.kestrel.privacy.network.UpdateHosts
import dev.kestrel.privacy.network.UpdateTag
import dev.kestrel.voice.models.FileDownloader
import okhttp3.HttpUrl.Companion.toHttpUrl
import okhttp3.Request

private val NEWEST = "https://${UpdateHosts.API}/repos/ak800i/kestrel/releases/latest".toHttpUrl()

/**
 * The update's question for the newest release and its download, whose requests go through [gateway] with [UpdateTag], so
 * that they may reach GitHub's hosts for it (D57). This is the only place in the app that may use the tag: kestrelAudit
 * refuses it elsewhere (audit/rules.txt).
 */
internal fun gatewayReleases(gateway: NetworkGateway, version: String, abis: List<String>, clock: () -> Long): ReleaseSource =
    ReleaseSource(gateway.callFactory, NEWEST, abis, clock) { it.marked(UpdateTag.CHECK, version) }

internal fun gatewayUpdateDownloader(gateway: NetworkGateway, version: String): FileDownloader =
    // GitHub's API gives a file itself, by a redirect to its asset server, only to a request that asks for bytes.
    FileDownloader(gateway.callFactory, refused = { it is BlockedRequestException }) { it.header("Accept", "application/octet-stream").marked(UpdateTag.DOWNLOAD, version) }

private fun Request.Builder.marked(tag: UpdateTag, version: String): Request.Builder =
    header("User-Agent", "Kestrel/$version").tag(UpdateTag::class.java, tag)
