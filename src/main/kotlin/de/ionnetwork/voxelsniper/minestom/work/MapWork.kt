package de.ionnetwork.voxelsniper.minestom.work

import com.github.kevindagame.voxelsniper.material.VoxelMaterial
import de.ionnetwork.minestomconversion.extension.edit.EditTarget
import net.minestom.server.coordinate.Pos
import org.slf4j.LoggerFactory
import java.util.UUID
import java.util.concurrent.CompletableFuture
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.Executor
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger

/**
 * Runs snipes and commands on workers, so that a brush never keeps the server's tick waiting. All maps of a node tick
 * on one thread: a brush that computed there, or waited there for chunks to load, stopped everybody.
 *
 * **One builder's work runs strictly in order, and the next piece starts only once the blocks of the one before it
 * have landed.** A brush reads what the last stroke wrote, and a command changes the brush the next click uses.
 *
 * While work runs, core sees the moment the builder clicked: the map through a [SnapshotTarget], and where they stood,
 * looked and what they held ([Stance]), however long the work had to wait.
 */
object MapWork {

    /** What a builder was doing when they clicked or typed. */
    class Stance(val position: Pos, val eyeHeight: Double, val held: VoxelMaterial, val sneaking: Boolean)

    private class Moment(val owner: UUID, val target: EditTarget?, val stance: Stance?) {
        /** Completes when what this work wrote is in the map. */
        var landed: CompletableFuture<Void?>? = null
    }

    /** One builder's work: the end of the line, and how many pieces are in it. */
    private class Line {
        var tail: CompletableFuture<Void?> = CompletableFuture.completedFuture(null)
        val waiting = AtomicInteger()
    }

    private val log = LoggerFactory.getLogger(MapWork::class.java)

    private val threads = AtomicInteger()

    /** Two, so that one builder's huge brush does not hold up another's small one. */
    private val workers: Executor = Executors.newFixedThreadPool(2) { work ->
        Thread(work, "voxelsniper-${threads.incrementAndGet()}").apply { isDaemon = true }
    }

    /** Test seam: `Runnable::run` makes everything here happen on the caller's thread. */
    @Volatile
    internal var executor: Executor = workers

    private val lines = ConcurrentHashMap<UUID, Line>()
    private val moment = ThreadLocal<Moment?>()

    /**
     * Queues [work] for [owner] on [target]'s map, after loading [chunks]. Without a [target] the work only takes its
     * place in the line; it is not about a map.
     *
     * With [droppable] it is dropped, and false returned, when [MAX_WAITING] pieces are in line already: a builder
     * who holds the button down on a brush that takes longer than the clicks come in would otherwise watch it go on
     * for minutes after letting go.
     */
    fun submit(
        owner: UUID,
        target: EditTarget?,
        stance: Stance? = null,
        chunks: LongArray = NONE,
        droppable: Boolean = false,
        work: () -> Unit,
    ): Boolean {
        val line = lines.computeIfAbsent(owner) { Line() }
        synchronized(line) {
            if (droppable && line.waiting.get() >= MAX_WAITING) return false
            line.waiting.incrementAndGet()
            line.tail = line.tail.thenComposeAsync({ run(owner, target, stance, chunks, work) }, executor).handle { _, failure ->
                line.waiting.decrementAndGet()
                if (failure != null) log.error("VoxelSniper work for {} failed", owner, failure)
                null
            }
        }
        return true
    }

    private fun run(owner: UUID, target: EditTarget?, stance: Stance?, chunks: LongArray, work: () -> Unit): CompletableFuture<Void?> {
        // All at once: read one by one, each of them would be waited for in turn.
        if (chunks.isNotEmpty()) target?.ensureLoaded(chunks)
        val now = Moment(owner, target?.let(::SnapshotTarget), stance)
        moment.set(now)
        try {
            work()
        } finally {
            moment.remove()
        }
        return now.landed?.completeOnTimeout(null, LANDING_TIMEOUT_SECONDS, TimeUnit.SECONDS) ?: CompletableFuture.completedFuture(null)
    }

    /**
     * Makes the builder's next piece of work wait until the returned function is called: from the commit callback, when
     * the blocks are in the map. Does nothing outside of work.
     */
    fun holdUntilLanded(): () -> Unit {
        val now = moment.get() ?: return {}
        val landed = CompletableFuture<Void?>()
        now.landed = landed
        return { landed.complete(null) }
    }

    /** The map [owner]'s running work reads, if this is the thread it runs on. */
    fun target(owner: UUID): EditTarget? = moment.get()?.takeIf { it.owner == owner }?.target

    /** What [owner] was doing when the work this thread runs was asked for. */
    fun stance(owner: UUID): Stance? = moment.get()?.takeIf { it.owner == owner }?.stance

    fun forget(owner: UUID) {
        lines.remove(owner)
    }

    /** A click every quarter second, so about two seconds of a held button. */
    const val MAX_WAITING = 8

    /** As long as the build server itself waits for an edit before it goes on without it. */
    private const val LANDING_TIMEOUT_SECONDS = 30L
    private val NONE = LongArray(0)
}
