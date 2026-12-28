package org.autojs.autojs.model.explorer

import org.autojs.autojs.pio.PFile
import org.junit.Assert.assertEquals
import org.junit.Test

class ExplorerSorterTest {

    private fun sampleRoot() = ExplorerSamplePage.createRoot(PFile("/data/sample"))

    private fun dir(name: String) = ExplorerDirPage("/scripts/$name", null)

    @Test fun sampleFolderStaysOnTopWhenSortingByNameAscending() {
        val items = mutableListOf<ExplorerItem>(dir("aaa-project"), sampleRoot(), dir("zzz-project"))
        ExplorerSorter.sort(items, ExplorerSorter.NAME, true)
        assertEquals(listOf("sample", "aaa-project", "zzz-project"), items.map { it.name })
    }

    @Test fun sampleFolderStaysOnTopWhenSortingDescending() {
        val items = mutableListOf<ExplorerItem>(dir("aaa-project"), dir("zzz-project"), sampleRoot())
        ExplorerSorter.sort(items, ExplorerSorter.NAME, false)
        assertEquals(listOf("sample", "zzz-project", "aaa-project"), items.map { it.name })
    }

    @Test fun sampleFolderStaysOnTopForEverySortType() {
        for (comparator in listOf(ExplorerSorter.NAME, ExplorerSorter.DATE, ExplorerSorter.SIZE, ExplorerSorter.TYPE)) {
            for (ascending in listOf(true, false)) {
                val items = mutableListOf<ExplorerItem>(dir("new-project"), sampleRoot())
                ExplorerSorter.sort(items, comparator, ascending)
                assertEquals("sample", items.first().name)
            }
        }
    }

    @Test fun nonRootSampleFoldersAreNotPinned() {
        val nested = ExplorerSamplePage(PFile("/data/sample/aaa"), null)
        val items = mutableListOf<ExplorerItem>(nested, dir("zzz-project"))
        ExplorerSorter.sort(items, ExplorerSorter.NAME, false)
        assertEquals(listOf("zzz-project", "aaa"), items.map { it.name })
    }
}
