package de.ionnetwork.voxelsniper.minestom.work

import de.ionnetwork.minestomconversion.extension.edit.BlockSection
import de.ionnetwork.minestomconversion.extension.edit.EditTarget
import net.minestom.server.instance.block.Block

/**
 * A map as one snipe or command reads it, from a worker: [blockAt] answers from copies of the sections it touches
 * instead of the live map, which only the map's own thread may read. A section is copied when it is first asked for,
 * and that loads its chunk, so a brush may look anywhere.
 *
 * For one piece of work on one thread; the next one starts from fresh copies.
 */
internal class SnapshotTarget(private val map: EditTarget) : EditTarget by map {

    private val sections = HashMap<Triple<Int, Int, Int>, BlockSection>()
    private val floor = map.minY()
    private val ceiling = map.maxY()

    /** The section read last. A brush asks for neighbour after neighbour, nearly always in the same one. */
    private var last: BlockSection? = null
    private var lastX = 0
    private var lastY = 0
    private var lastZ = 0

    override fun blockAt(x: Int, y: Int, z: Int): Block {
        if (y < floor || y >= ceiling) return Block.AIR
        val sectionX = x shr 4
        val sectionY = y shr 4
        val sectionZ = z shr 4
        val held = last?.takeIf { sectionX == lastX && sectionY == lastY && sectionZ == lastZ }
        val section = held ?: sections.getOrPut(Triple(sectionX, sectionY, sectionZ)) { map.snapshotSection(sectionX, sectionY, sectionZ) }
        last = section
        lastX = sectionX
        lastY = sectionY
        lastZ = sectionZ
        return section.at(x, y, z)
    }
}
