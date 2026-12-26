package com.dazix.caelis.data.horizon

import com.dazix.caelis.domain.horizon.DemResolution.COARSE
import com.dazix.caelis.domain.horizon.DemResolution.FULL
import com.dazix.caelis.domain.horizon.DemTileKey
import com.dazix.caelis.domain.horizon.DemTileRequest
import java.io.File
import java.io.IOException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.delay
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

class DemTileCacheTest {

    @get:Rule
    val folder = TemporaryFolder()

    private val directory get() = File(folder.root, "dem")
    private val key = DemTileKey.containing(50.0, 15.0)

    /** The smallest grid [DemTileCache.store] accepts: 601 x 601 posts, 722 kB. */
    private val tile = ByteArray(601 * 601 * 2) { (it % 7).toByte() }

    private fun cache(maxBytes: Long = DemTileCache.DEFAULT_MAX_BYTES) =
        DemTileCache(directory, File(folder.root, "dem_offline"), maxBytes)

    @Test
    fun `concurrent stores of one tile do not truncate each others transfer`() = runBlocking {
        // A download and a hand import of the same square, as two caches over one folder.
        val results = listOf(cache(), cache()).map { c ->
            async(Dispatchers.Default) {
                runCatching {
                    c.store(key) { out ->
                        out.write(tile, 0, tile.size / 2)
                        delay(50)
                        out.write(tile, tile.size / 2, tile.size - tile.size / 2)
                    }
                }
            }
        }.awaitAll()

        results.forEach { assertTrue("a store failed: ${it.exceptionOrNull()}", it.isSuccess) }
        assertTrue(tile.contentEquals(cache().fileFor(key).readBytes()))
        assertEquals("no temporary file survives", listOf(key.fileName), directory.list()!!.toList())
    }

    @Test
    fun `a stale part file from a crash is swept by the next store`() = runBlocking {
        directory.mkdirs()
        val stale = File(directory, "N49E014-crash.part").apply {
            writeBytes(ByteArray(5))
            setLastModified(System.currentTimeMillis() - 60 * 60 * 1000L)
        }

        cache().store(key) { it.write(tile) }

        assertFalse(stale.exists())
    }

    @Test
    fun `trim reclaims old tiles but not a transfer still being written`() {
        directory.mkdirs()
        val old = File(directory, "N49E014.hgt").apply {
            writeBytes(tile)
            setLastModified(System.currentTimeMillis() - 60 * 60 * 1000L)
        }
        val inFlight = File(directory, "N50E015-123.part").apply { writeBytes(tile) }

        cache(maxBytes = 1L).trim()

        assertFalse("an old tile is what trim is for", old.exists())
        assertTrue("deleting a live transfer only fails that download", inFlight.exists())
    }

    // ---- Two resolutions ----

    private val offline get() = File(folder.root, "dem_offline")
    private val coarseDirectory get() = File(folder.root, "dem3")
    private val coarseTile = ByteArray(COARSE.gridBytes.toInt()) { (it % 5).toByte() }

    @Test
    fun `a coarse tile goes to its own folder and never answers for a full one`() = runBlocking {
        cache().store(key, COARSE) { it.write(coarseTile) }

        assertEquals(listOf(key.fileName), coarseDirectory.list()!!.toList())
        assertFalse("dem/ is promoted into offline regions, so nothing coarse may land there", File(directory, key.fileName).exists())
        assertTrue(cache().contains(key, COARSE))
        assertFalse(cache().contains(key))
        assertNull(cache().open(key))
        assertEquals(1201, cache().open(key, COARSE)!!.gridSize)
        assertEquals("only full tiles count as on the device", emptyList<DemTileKey>(), cache().cachedKeys())
    }

    @Test
    fun `a full tile answers a coarse request, from the cache and from an offline region`() {
        for (home in listOf(directory, offline)) {
            home.mkdirs()
            File(home, key.fileName).writeBytes(tile)

            assertTrue(cache().contains(key, COARSE))
            assertEquals(601, cache().open(key, COARSE)!!.gridSize)
            home.deleteRecursively()
        }
    }

    @Test
    fun `with both on disk the full one is opened`() {
        directory.mkdirs()
        coarseDirectory.mkdirs()
        File(directory, key.fileName).writeBytes(tile)
        File(coarseDirectory, key.fileName).writeBytes(coarseTile)

        assertEquals(601, cache().open(key, COARSE)!!.gridSize)
    }

    @Test
    fun `missing goes by what each request needs`() = runBlocking {
        cache().store(key, COARSE) { it.write(coarseTile) }
        val other = DemTileKey(49, 14)

        val missing = cache().missing(
            listOf(DemTileRequest(key, COARSE), DemTileRequest(key, FULL), DemTileRequest(other, COARSE)),
        )

        assertEquals(listOf(DemTileRequest(key, FULL), DemTileRequest(other, COARSE)), missing)
    }

    @Test
    fun `a coarse store takes nothing but a whole coarse grid`() = runBlocking {
        // 601 x 601 is a plausible grid and an accepted hand import, but not what the host promised.
        for (wrong in listOf(tile, coarseTile.copyOf(coarseTile.size - 2))) {
            val error = runCatching { cache().store(key, COARSE) { it.write(wrong) } }.exceptionOrNull()

            assertTrue("got $error", error is IOException)
            assertFalse(cache().contains(key, COARSE))
            assertEquals(emptyList<String>(), coarseDirectory.list()!!.toList())
        }
    }

    @Test
    fun `a full tile replaces the coarse one it makes useless`() = runBlocking {
        cache().store(key, COARSE) { it.write(coarseTile) }

        cache().store(key) { it.write(tile) }

        assertEquals(emptyList<String>(), coarseDirectory.list()!!.toList())
    }

    @Test
    fun `size, trim and clear cover both folders`() {
        directory.mkdirs()
        coarseDirectory.mkdirs()
        val now = System.currentTimeMillis()
        fun put(home: File, name: String, ageHours: Int) = File(home, name).apply {
            writeBytes(tile)
            setLastModified(now - ageHours * 60 * 60 * 1000L)
        }
        val oldest = put(coarseDirectory, "N49E014.hgt", 4)
        val protectedCoarse = put(coarseDirectory, key.fileName, 5)
        val older = put(directory, "N49E015.hgt", 3)
        val newest = put(directory, "N49E016.hgt", 1)
        assertEquals(4L * tile.size, cache().totalBytes())

        // Room for two: the least recently used go first, whichever folder they are in.
        cache(maxBytes = 2L * tile.size).trim(protect = setOf(key))

        assertFalse(oldest.exists())
        assertFalse(older.exists())
        assertTrue("part of the working set", protectedCoarse.exists())
        assertTrue(newest.exists())

        cache().clear()
        assertEquals(0L, cache().totalBytes())
    }

    @Test
    fun `a stale part file among the coarse tiles is swept too`() = runBlocking {
        coarseDirectory.mkdirs()
        val stale = File(coarseDirectory, "N49E014-crash.part").apply {
            writeBytes(ByteArray(5))
            setLastModified(System.currentTimeMillis() - 60 * 60 * 1000L)
        }

        cache().store(key) { it.write(tile) }

        assertFalse(stale.exists())
    }
}
