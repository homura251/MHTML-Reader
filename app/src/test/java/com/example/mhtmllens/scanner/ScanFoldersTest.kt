package com.example.mhtmllens.scanner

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

    @Test fun anEmptyDirectoryIsObservedButExcludedAndUnvisitedOnesAreNot() {
        val root = temp.newFolder("root")
        val downloads = File(root, "Download").apply { mkdir() }
        fun listed(recursive: Boolean, rules: ScanRules): Set<File> {
            val result = mutableSetOf<File>()
            discoverLocalFiles(
                root, recursive, rules, {}, { error("unexpected skip") }, { result.add(it) }
            ) { _, _ -> error("directories are empty") }
            return result
        }
        val skip = ScanFolder("content://one", "Download", downloads.path)
        assertEquals(setOf(root, downloads), listed(true, ScanRules()))
        assertEquals(setOf(root), listed(false, ScanRules()))
        assertEquals(setOf(root), listed(true, ScanRules(excluded = listOf(skip))))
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
