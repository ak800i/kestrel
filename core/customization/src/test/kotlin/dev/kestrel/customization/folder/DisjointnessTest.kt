package dev.kestrel.customization.folder

import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Test

/** Whether two picked folders overlap, by the provider's own identity and ancestry (main spec 22.9.1; plan 8D). */
class DisjointnessTest {
    private val outer = FolderTree("t1", "external", "primary:Documents/KestrelEval")
    private val inner = FolderTree("t2", "external", "primary:Documents/KestrelEval/s1")
    private val apart = FolderTree("t3", "external", "primary:Documents/Kestrel")

    private class Relations(private val children: Set<Pair<String, String>>, private val unanswered: Set<String> = emptySet()) : TreeRelations {
        override suspend fun contains(parent: FolderTree, child: FolderTree): Boolean? =
            if (parent.root in unanswered) null else (parent.root to child.root) in children
    }

    @Test
    fun foldersAreSameOrOverlappingOrDisjointByTheProvidersAncestry() = runTest {
        val relations = Relations(setOf(outer.root to inner.root))

        assertEquals(Relation.SAME, Disjointness.of(outer, outer.copy(uri = "another address"), relations))
        assertEquals(Relation.OVERLAP, Disjointness.of(outer, inner, relations))
        assertEquals(Relation.OVERLAP, Disjointness.of(inner, outer, relations))
        assertEquals(Relation.DISJOINT, Disjointness.of(inner, apart, relations))
    }

    // Spec 22.9.1: the check fails closed: another provider, or a provider that cannot answer, is never disjoint.
    @Test
    fun anotherProviderOrNoAnswerIsUnknown() = runTest {
        val relations = Relations(emptySet(), unanswered = setOf(apart.root))

        assertEquals(Relation.UNKNOWN, Disjointness.of(inner, apart.copy(authority = "a sync app's provider"), relations))
        assertEquals(Relation.UNKNOWN, Disjointness.of(inner, apart, relations))
    }

    // Review round 3: the external storage provider's ids hold their ancestry by whole segments on one volume; a sibling
    // that shares a prefix is apart, another volume is apart, and another provider is unknown.
    @Test
    fun theExternalStoragesIdsAnswerTheirAncestry() {
        fun tree(root: String) = FolderTree("t", ExternalStorageIds.AUTHORITY, root)

        assertEquals(true, ExternalStorageIds.contains(tree("primary:Documents"), tree("primary:Documents/Kestrel")))
        assertEquals(true, ExternalStorageIds.contains(tree("primary:"), tree("primary:Documents")))
        assertEquals(false, ExternalStorageIds.contains(tree("primary:Documents/Kestrel"), tree("primary:Documents/KestrelEval")))
        assertEquals(false, ExternalStorageIds.contains(tree("primary:Documents"), tree("1234-5678:Documents/Kestrel")))
        assertEquals(null, ExternalStorageIds.contains(tree("primary:Documents"), FolderTree("t", "a sync app's provider", "x")))
        // Review round 4: an id outside the provider's canonical form is unknown, never disjoint.
        assertEquals(null, ExternalStorageIds.contains(tree("primary:Documents"), tree("primary:Documents/../Kestrel")))
        assertEquals(null, ExternalStorageIds.contains(tree("primary:Documents/"), tree("primary:Documents/Kestrel")))
        assertEquals(null, ExternalStorageIds.contains(tree("home:Documents"), tree("home:Documents/Kestrel")))
        assertEquals(null, ExternalStorageIds.contains(tree("Documents"), tree("primary:Documents/Kestrel")))
    }

    // The whole-plan review, M2: the one rule of the primary volume's ids, both ways: a path's id, and the path of a tree
    // only when it is the external storage provider's, on the primary volume, and canonical.
    @Test
    fun thePrimaryVolumesIdsAreMadeAndReadByOneRule() {
        fun tree(root: String, authority: String = ExternalStorageIds.AUTHORITY) = FolderTree("t", authority, root)

        assertEquals("primary:Documents/Kestrel", ExternalStorageIds.primaryId("Documents/Kestrel"))
        assertEquals("Documents/Kestrel", ExternalStorageIds.primaryPath(tree(ExternalStorageIds.primaryId("Documents/Kestrel"))))
        assertEquals("", ExternalStorageIds.primaryPath(tree("primary:")))
        assertEquals(null, ExternalStorageIds.primaryPath(tree("primary:Documents/Kestrel", authority = "a sync app's provider")))
        assertEquals(null, ExternalStorageIds.primaryPath(tree("1234-5678:Documents/Kestrel")))
        assertEquals(null, ExternalStorageIds.primaryPath(tree("primary:Documents/../Kestrel")))
        assertEquals(null, ExternalStorageIds.primaryPath(tree("Documents/Kestrel")))
    }
}
