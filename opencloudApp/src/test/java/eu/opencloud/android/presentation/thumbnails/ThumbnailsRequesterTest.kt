/**
 * openCloud Android client application
 *
 * Copyright (C) 2026 OpenCloud GmbH.
 *
 * This program is free software: you can redistribute it and/or modify
 * it under the terms of the GNU General Public License version 2,
 * as published by the Free Software Foundation.
 *
 * This program is distributed in the hope that it will be useful,
 * but WITHOUT ANY WARRANTY; without even the implied warranty of
 * MERCHANTABILITY or FITNESS FOR A PARTICULAR PURPOSE.  See the
 * GNU General Public License for more details.
 *
 * You should have received a copy of the GNU General Public License
 * along with this program.  If not, see <http://www.gnu.org/licenses/>.
 */

package eu.opencloud.android.presentation.thumbnails

import android.net.Uri
import eu.opencloud.android.domain.availableoffline.model.AvailableOfflineStatus
import eu.opencloud.android.domain.files.model.OCFile
import io.mockk.every
import io.mockk.mockkStatic
import io.mockk.unmockkStatic
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

class ThumbnailsRequesterTest {

    @get:Rule
    val temporaryFolder = TemporaryFolder()

    @Test
    fun `downloaded and offline images use the local original without requesting a server preview`() {
        val image = temporaryFolder.newFile("photo.jpg")
        for (offline in listOf(null, AvailableOfflineStatus.AVAILABLE_OFFLINE, AvailableOfflineStatus.AVAILABLE_OFFLINE_PARENT)) {
            val file = file("remote-etag", "local-etag").copy(storagePath = image.path, availableOfflineStatus = offline)
            val data = ThumbnailsRequester.selectThumbnailData(file) {
                error("A local image must not request a server preview")
            }
            assertEquals(image, data)
        }
    }

    @Test
    fun `missing local images fall back to the remote preview including stale offline flags`() {
        val missing = temporaryFolder.root.resolve("missing.jpg")
        for (path in listOf(null, "", " ", missing.path, temporaryFolder.root.path)) {
            val file = file("remote-etag", "local-etag").copy(storagePath = path, availableOfflineStatus = AvailableOfflineStatus.AVAILABLE_OFFLINE)
            assertEquals("remote-preview", ThumbnailsRequester.selectThumbnailData(file) { "remote-preview" })
        }
    }

    @Test
    fun `removing a downloaded image restores server preview selection`() {
        val image = temporaryFolder.newFile("removed.jpg")
        val file = file("remote-etag", "local-etag").copy(storagePath = image.path)
        assertEquals(image, ThumbnailsRequester.selectThumbnailData(file) { "remote-preview" })
        check(image.delete())
        assertEquals("remote-preview", ThumbnailsRequester.selectThumbnailData(file) { "remote-preview" })
    }

    @Test
    fun `downloaded non images still use server generated thumbnails`() {
        val video = temporaryFolder.newFile("video.mp4")
        val file = file("remote-etag", "local-etag").copy(storagePath = video.path, mimeType = "video/mp4")
        assertEquals("remote-preview", ThumbnailsRequester.selectThumbnailData(file) { "remote-preview" })
    }

    @Test
    fun `existing previews survive migration restarts and disposable cache cleanup`() {
        val cache = temporaryFolder.newFolder("cache")
        val persistent = temporaryFolder.newFolder("no_backup")
        val legacy = cache.resolve("thumbnails_coil_cache").apply { mkdirs() }
        legacy.resolve("preview").writeText("cached image")

        val migrated = ThumbnailsRequester.thumbnailCacheDirectory(cache, persistent)
        assertEquals(persistent.resolve("thumbnails_coil_cache"), migrated)
        assertEquals("cached image", migrated.resolve("preview").readText())
        cache.deleteRecursively()
        assertEquals(migrated, ThumbnailsRequester.thumbnailCacheDirectory(cache, persistent))
        assertEquals("cached image", migrated.resolve("preview").readText())
    }

    @Test
    fun `migration never overwrites an existing persistent cache`() {
        val cache = temporaryFolder.newFolder("cache")
        val persistent = temporaryFolder.newFolder("no_backup")
        cache.resolve("thumbnails_coil_cache").apply { mkdirs() }.resolve("preview").writeText("old")
        val current = persistent.resolve("thumbnails_coil_cache").apply { mkdirs() }
        current.resolve("preview").writeText("current")

        assertEquals(current, ThumbnailsRequester.thumbnailCacheDirectory(cache, persistent))
        assertEquals("current", current.resolve("preview").readText())
    }

    @Test
    fun `originals that need a server renderer keep their remote preview`() {
        val image = temporaryFolder.newFile("original")
        for (mimeType in listOf("image/svg+xml", "image/tiff", "image/x-adobe-dng")) {
            val file = file("remote-etag", "local-etag").copy(storagePath = image.path, mimeType = mimeType)
            assertEquals("remote-preview", ThumbnailsRequester.selectThumbnailData(file) { "remote-preview" })
        }
    }

    @Before
    fun setUp() {
        mockkStatic(Uri::class)
        every { Uri.encode(any<String>(), any<String>()) } answers {
            encodeSpaces(firstArg<String>())
        }
    }

    @After
    fun tearDown() {
        unmockkStatic(Uri::class)
    }

    @Test
    fun `thumbnail cache token prefers explicit etag`() {
        val file = file(remoteEtag = "remote-etag", etag = "local-etag")

        val token = ThumbnailsRequester.getThumbnailCacheToken(file, explicitEtag = "explicit-etag")

        assertEquals("explicit-etag", token)
    }

    @Test
    fun `thumbnail cache token uses remote etag before etag`() {
        val file = file(remoteEtag = "remote-etag", etag = "local-etag")

        val token = ThumbnailsRequester.getThumbnailCacheToken(file)

        assertEquals("remote-etag", token)
    }

    @Test
    fun `thumbnail cache token falls back to etag when remote etag is missing`() {
        val fileWithNullRemoteEtag = file(remoteEtag = null, etag = "local-etag")
        val fileWithBlankRemoteEtag = file(remoteEtag = " ", etag = "local-etag")

        assertEquals("local-etag", ThumbnailsRequester.getThumbnailCacheToken(fileWithNullRemoteEtag))
        assertEquals("local-etag", ThumbnailsRequester.getThumbnailCacheToken(fileWithBlankRemoteEtag))
    }

    @Test
    fun `thumbnail cache token is blank without any etag`() {
        val file = file(remoteEtag = null, etag = "")

        val token = ThumbnailsRequester.getThumbnailCacheToken(file, explicitEtag = " ")

        assertEquals("", token)
    }

    @Test
    fun `preview uri for personal file uses legacy webdav path`() {
        val uri = ThumbnailsRequester.buildPreviewUri(
            accountBaseUrl = "https://server.url/",
            remotePath = "/Photos/image.jpg",
            spaceId = null,
            spaceWebDavUrl = null,
            etag = "etag",
            width = 1024,
            height = 768,
        )

        assertEquals(
            "https://server.url/webdav/Photos/image.jpg?x=1024&y=768&c=etag&preview=1",
            uri
        )
    }

    @Test
    fun `preview uri for space file uses space webdav url from sync info`() {
        val uri = ThumbnailsRequester.buildPreviewUri(
            accountBaseUrl = "https://server.url",
            remotePath = "/MyFolder/test.jpg",
            spaceId = "ignored-space-id",
            spaceWebDavUrl = "https://server.url/dav/spaces/space-id\$opaque/",
            etag = "space-etag",
            width = 512,
            height = 512,
        )

        assertEquals(
            "https://server.url/dav/spaces/space-id\$opaque/MyFolder/test.jpg?x=512&y=512&c=space-etag&preview=1",
            uri
        )
    }

    @Test
    fun `preview uri for space file falls back to account base url and space id`() {
        val uri = ThumbnailsRequester.buildPreviewUri(
            accountBaseUrl = "https://server.url/",
            remotePath = "/MyFolder/test.jpg",
            spaceId = "space-id\$opaque",
            spaceWebDavUrl = null,
            etag = "space-etag",
            width = 256,
            height = 256,
        )

        assertEquals(
            "https://server.url/dav/spaces/space-id\$opaque/MyFolder/test.jpg?x=256&y=256&c=space-etag&preview=1",
            uri
        )
    }

    @Test
    fun `preview uri preserves subfolders and encodes spaces`() {
        val uri = ThumbnailsRequester.buildPreviewUri(
            accountBaseUrl = "https://server.url",
            remotePath = "/My Folder/test image.jpg",
            spaceId = "space-id\$opaque",
            spaceWebDavUrl = "https://server.url/dav/spaces/space-id\$opaque",
            etag = null,
            width = 1024,
            height = 1024,
        )

        assertEquals(
            "https://server.url/dav/spaces/space-id\$opaque/My%20Folder/test%20image.jpg?x=1024&y=1024&c=&preview=1",
            uri
        )
    }

    private fun encodeSpaces(value: String): String =
        value.replace(" ", "%20")

    private fun file(remoteEtag: String?, etag: String?) =
        OCFile(
            owner = "owner",
            length = 1,
            modificationTimestamp = 1,
            remotePath = "/Photos/image.jpg",
            mimeType = "image/jpeg",
            remoteEtag = remoteEtag,
            etag = etag,
        )
}
