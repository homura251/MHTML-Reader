package com.example.mhtmllens.scanner

import com.example.mhtmllens.storage.ArchiveIndexSnapshot
import com.example.mhtmllens.storage.FileFingerprint
import java.io.File
import java.io.IOException
import java.nio.file.Files
import java.util.concurrent.CancellationException
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

class ScanFoldersTest {
    @get:Rule val temp = TemporaryFolder()

    private fun discover(
        root: File, recursive: Boolean, rules: ScanRules = ScanRules(), check: () -> Unit = {}
    ): Set<String> {
        val files = mutableSetOf<String>()
        discoverLocalFiles(root, recursive, rules, check, { error("Unexpected skipped path") }) { file, _ ->
            files += file.relativeTo(root).invariantSeparatorsPath
        }
        return files
    }

    @Test fun browseShowsImmediateFoldersEvenWhenTheParentHasNoWebFiles() {
        val root = temp.newFolder("Download")
        val series = File(root, "中文 1").apply { mkdir() }
        val deeper = File(series, "章节").apply { mkdir() }
        val empty = File(root, "空文件夹").apply { mkdir() }
        val masked = File(root, "Skip").apply { mkdir() }
        val sibling = File(root, "SkipExtra").apply { mkdir() }
        val hidden = File(masked, "private").apply { mkdir() }
        File(hidden, "private.html").writeText("secret")
        File(deeper, "document").writeText("archive")
        File(series, "current.html").writeText("html")
        val exclusion = ScanFolder("file://private", masked.name, masked.absolutePath)
        val rules = ScanRules(excluded = listOf(exclusion))
        fun browse(dir: File): Pair<Set<File>, Set<File>> {
            val children = mutableSetOf<File>()
            val files = mutableSetOf<File>()
            discoverLocalFiles(
                dir, recursive = false, rules = rules, checkActive = {},
                onSkipped = { error("Unexpected skipped file") },
                onDirectory = { children.add(it) }
            ) { file, _ -> files.add(file) }
            return children to files
        }
        assertEquals(setOf(series, empty, sibling) to emptySet<File>(), browse(root))
        assertEquals(setOf(deeper) to setOf(File(series, "current.html")), browse(series))
        assertEquals(emptySet<File>() to setOf(File(deeper, "document")), browse(deeper))
        assertEquals(emptySet<File>() to emptySet<File>(), browse(empty))
        assertEquals(emptySet<File>() to emptySet<File>(), browse(masked))
        // Back then tap again: discovery is fresh, not just a cached file list.
        File(series, "current.html").delete()
        File(series, "new.mht").writeText("new page")
        assertEquals(setOf(deeper) to setOf(File(series, "new.mht")), browse(series))
        assertEquals(setOf("中文 1/章节/document", "中文 1/new.mht"), discover(root, true, rules))
    }

    @Test fun childExclusionPreservesTheGrantAndDoesNotBlockSiblings() {
        val grant = "content://example.docs/tree/root%3Aabc"
        val root = ScanFolder(grant, "root")
        val child = ScanFolder(grant + "/document/item%2F01%3A123%20X", "folder")
        val sibling = ScanFolder(grant + "/document/item%2F02", "folder")
        val rules = ScanRules(included = listOf(root)).add(child, exclude = true)
        assertEquals(grant, child.grantUri)
        assertEquals(grant, root.grantUri)
        assertEquals(null, ScanFolder("file:///storage/test", "local").grantUri)
        assertFalse(rules.blocks(root))
        assertFalse(rules.blocks(sibling))
        assertTrue(rules.blocks(child))
        assertEquals(listOf(root), rules.remove(child, true).included)
        assertEquals("content://example.docs/tree/document",
            ScanFolder("content://example.docs/tree/document/document/other", "child").grantUri)
    }

    @Test fun removingRootAndExclusionInEitherOrderReleasesOnlyTheLastReference() {
        val uri = "content://example.docs/tree/root"
        val root = ScanFolder(uri, "root")
        val child = ScanFolder("$uri/document/child", "child")
        val rules = ScanRules(included = listOf(root), excluded = listOf(child))
        val rootRemoved = rules.remove(root, exclude = false)
        assertFalse(rootRemoved.includesGrant(uri))
        assertTrue(rootRemoved.referencesGrant(uri))
        assertFalse(rootRemoved.remove(child, exclude = true).referencesGrant(uri))
        val childRestored = rules.remove(child, exclude = true)
        assertTrue(childRestored.includesGrant(uri))
        assertTrue(childRestored.referencesGrant(uri))
        assertFalse(childRestored.remove(root, exclude = false).referencesGrant(uri))
    }

    @Test fun navigationCacheIsBoundedAndAHotDirectorySurvivesEviction() {
        val cache = FolderCache(maxFolders = 2, maxEntriesPerFolder = 1)
        val a = ArchiveIndexSnapshot(lastDownloadsScanMillis = 1L)
        val b = ArchiveIndexSnapshot(lastDownloadsScanMillis = 2L)
        cache.put("a", a)
        cache.put("b", b)
        assertEquals(a, cache.get("a"))
        cache.put("c", b)
        assertEquals(null, cache.get("b"))
        assertEquals(a, cache.get("a"))
        val large = listOf("x", "y").associateWith { FileFingerprint(it, 6L, 7L) }
        cache.put("c", ArchiveIndexSnapshot(fingerprints = large))
        assertEquals(null, cache.get("c"))
        assertEquals(a, cache.get("a"))
    }

    @Test fun quickIsShallowAndFullPrunesOnlyTheChosenSubtree() {
        val root = temp.newFolder("Download")
        File(root, "无后缀").writeText("direct")
        for (path in listOf("Skip", "Skip/sub", "SkipExtra", "网页/已保存")) {
            val folder = File(root, path).apply { mkdirs() }
            File(folder, "page.html").writeText("nested")
        }
        val skip = ScanFolder("content://one", "Skip", File(root, "Skip").path)
        val rules = ScanRules().add(skip, exclude = true)
        assertEquals(setOf("无后缀"), discover(root, false))
        assertEquals(
            setOf("无后缀", "SkipExtra/page.html", "网页/已保存/page.html"),
            discover(root, true, rules)
        )
        assertEquals(emptySet<String>(), discover(File(root, "Skip"), true, rules))
        assertEquals(5, discover(root, true, rules.remove(skip, true)).size)
    }

    @Test fun nestedFoldersBeyondOldDepthLimitAndLinks() {
        val root = temp.newFolder("root")
        var folder = root
        repeat(20) { folder = File(folder, "sub").apply { mkdir() } }
        File(folder, "deep").writeText("deep")
        val outside = temp.newFolder("outside")
        val file = File(outside, "private").apply { writeText("private") }
        Files.createSymbolicLink(File(root, "back").toPath(), root.toPath())
        Files.createSymbolicLink(File(root, "other").toPath(), outside.toPath())
        Files.createSymbolicLink(File(root, "alias").toPath(), file.toPath())
        assertEquals(setOf("sub/".repeat(20) + "deep"), discover(root, true))
    }

    @Test fun includeAndExclusionAreIndependentAndExclusionWins() {
        val folder = ScanFolder("content://one", "保存", "/Download/保存")
        val rules = ScanRules().add(folder, false).add(folder, false).add(folder, true)
        assertEquals(1, rules.included.size)
        assertTrue(rules.blocks("/Download/保存/网页"))
        assertFalse(rules.blocks("/Download/保存2/网页"))
        assertFalse(rules.remove(folder, true).blocks("/Download/保存/网页"))
        assertTrue(rules.remove(folder, false).blocks("/Download/保存"))
    }

    @Test fun staleOrUnsupportedExclusionGrantDoesNotPoisonAnotherRoot() {
        assertFalse(isBlockedRoot("ok", null, "private", null) { throw SecurityException("revoked") })
        assertFalse(isBlockedRoot("ok", null, "private", null) { throw UnsupportedOperationException() })
        assertFalse(isBlockedRoot("ok", null, "private", null) { throw IOException("unmounted") })
        assertTrue(isBlockedRoot("private", null, "private", null) { error("must not query") })
        assertTrue(isBlockedRoot("nested", null, "private", null) { true })
        assertTrue(isBlockedRoot("nested", "/a/b", "private", "/a") { error("use path") })
        assertFalse(isBlockedRoot("ok", "/ab", "private", "/a") { error("use path") })
    }

    @Test(expected = CancellationException::class)
    fun cancellationInterruptsDiscovery() {
        val root = temp.newFolder("cancel")
        File(root, "item").createNewFile()
        var steps = 0
        discover(root, true) { if (++steps > 1) throw CancellationException() }
    }

    @Test(expected = IOException::class)
    fun missingRootIsNotAnEmptySuccessfulScan() {
        discover(File(temp.root, "missing"), true)
    }
}
