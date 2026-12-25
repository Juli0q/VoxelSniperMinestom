package de.ionnetwork.voxelsniper.minestom.work

import com.github.kevindagame.util.brushOperation.BlockOperation
import com.github.kevindagame.voxelsniper.location.BaseLocation
import de.ionnetwork.minestomconversion.extension.edit.EditGuards
import de.ionnetwork.voxelsniper.minestom.FakeEditGuard
import de.ionnetwork.voxelsniper.minestom.FakeEditTarget
import de.ionnetwork.voxelsniper.minestom.block.MinestomBlockData
import de.ionnetwork.voxelsniper.minestom.guard.SnipeGuard
import de.ionnetwork.voxelsniper.minestom.world.MinestomWorld
import net.minestom.server.instance.block.Block
import java.util.UUID
import java.util.concurrent.CompletableFuture
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import kotlin.test.AfterTest
import kotlin.test.BeforeTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue

class MapWorkTest {

    private val guard = FakeEditGuard()
    private val builder = UUID.randomUUID()
    private val map = FakeEditTarget()

    @BeforeTest
    fun register() {
        EditGuards.register(guard)
        guard.targets[builder] = map
    }

    @AfterTest
    fun deregister() {
        MapWork.forget(builder)
        EditGuards.register(null)
    }

    /** Runs [work] in line and hands back what it answered. */
    private fun <T> inLine(owner: UUID = builder, work: () -> T): CompletableFuture<T> = CompletableFuture<T>().also { result ->
        MapWork.submit(owner, map) {
            try {
                result.complete(work())
            } catch (failure: Throwable) {
                result.completeExceptionally(failure)
            }
        }
    }

    private fun <T> CompletableFuture<T>.now(): T = get(5, TimeUnit.SECONDS)

    /** What core does with a one-block brush: emits the operation and lets the guard write it. */
    private fun writeStone() {
        val world = MinestomWorld(builder)
        val before = MinestomBlockData(Block.AIR)
        SnipeGuard.guard(map, listOf(BlockOperation(BaseLocation(world, 1.0, 64.0, 1.0), before, MinestomBlockData(Block.STONE))), "ball")
    }

    @Test
    fun `work reads copies of the map, one per section, and never the live one`() {
        map.set(5, 64, 5, Block.STONE)
        map.set(-1, 64, -1, Block.DIRT)

        val seen = inLine {
            val read = MinestomWorld(builder).target
            listOf(read.blockAt(5, 64, 5), read.blockAt(-1, 64, -1), read.blockAt(5, 65, 5), read.blockAt(5, 64, 5))
        }.now()

        assertEquals(listOf(Block.STONE, Block.DIRT, Block.AIR, Block.STONE), seen)
        assertEquals(listOf(Triple(0, 4, 0), Triple(-1, 4, -1)), map.snapshots)
        assertEquals(0, map.liveReads)
    }

    @Test
    fun `there is only air above and below the map`() {
        val seen = inLine { MinestomWorld(builder).target.let { listOf(it.blockAt(0, -65, 0), it.blockAt(0, 320, 0)) } }.now()

        assertEquals(listOf(Block.AIR, Block.AIR), seen)
        assertEquals(emptyList(), map.snapshots)
    }

    @Test
    fun `the next piece of work waits for the blocks of the one before it`() {
        map.deferCommitCallback = true
        inLine { writeStone() }.now()
        val next = inLine { MinestomWorld(builder).target.blockAt(1, 64, 1) }

        Thread.sleep(100)
        assertFalse(next.isDone, "it would read the map as it was before the last stroke")

        // The map's tick: the blocks go in, then the callback.
        map.set(1, 64, 1, Block.STONE)
        map.runDeferredCommits()
        assertEquals(Block.STONE, next.now())
    }

    @Test
    fun `an edit that fails does not hold up the next piece of work`() {
        map.failOnCommit = IllegalStateException("no map")
        assertTrue(runCatching { inLine { writeStone() }.now() }.isFailure)

        inLine { }.now()
    }

    @Test
    fun `one builder does not wait for another`() {
        val release = CountDownLatch(1)
        inLine { release.await(5, TimeUnit.SECONDS) }
        val other = UUID.randomUUID()

        inLine(other) { }.now()

        release.countDown()
        MapWork.forget(other)
    }

    @Test
    fun `clicks past the limit are dropped, commands are not`() {
        val release = CountDownLatch(1)
        MapWork.submit(builder, map) { release.await(5, TimeUnit.SECONDS) }

        val clicks = (1..MapWork.MAX_WAITING + 3).map { MapWork.submit(builder, map, droppable = true) { } }
        assertEquals(MapWork.MAX_WAITING - 1, clicks.count { it })
        val command = inLine { }

        release.countDown()
        command.now()
        assertTrue(MapWork.submit(builder, map, droppable = true) { }, "there is room again once the line has moved")
    }

    @Test
    fun `a target is only pinned for its owner, and only while their work runs`() {
        val stranger = UUID.randomUUID()

        val (own, other) = inLine { MapWork.target(builder) to MapWork.target(stranger) }.now()

        assertTrue(own is SnapshotTarget)
        assertNull(other)
        assertNull(MapWork.target(builder))
    }
}
