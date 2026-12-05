package de.ionnetwork.voxelsniper.minestom.state

import com.github.kevindagame.VoxelBrushManager
import com.github.kevindagame.VoxelSniper
import com.github.kevindagame.snipe.Sniper
import com.github.kevindagame.util.VoxelList
import com.github.kevindagame.voxelsniper.entity.IEntity
import com.github.kevindagame.voxelsniper.entity.entitytype.VoxelEntityType
import com.github.kevindagame.voxelsniper.entity.player.IPlayer
import com.github.kevindagame.voxelsniper.location.BaseLocation
import com.github.kevindagame.voxelsniper.material.VoxelMaterial
import com.github.kevindagame.voxelsniper.vector.VoxelVector
import com.github.kevindagame.voxelsniper.world.IWorld
import de.ionnetwork.voxelsniper.minestom.platform.MinestomVoxelSniper
import net.kyori.adventure.text.Component
import net.minestom.server.MinecraftServer
import java.nio.file.Files
import java.util.UUID
import kotlin.test.BeforeTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotEquals

/**
 * A setup snapshotted from one Sniper and applied to a fresh one reads back the same - which is what
 * a builder sees after a reconnect. Pins the reflective read of `Sniper.tools` too: a VoxelSniperCore
 * update that renames it fails here instead of silently saving nothing.
 */
class SniperPersistenceTest {

    @BeforeTest
    fun platform() {
        if (!initialised) {
            MinecraftServer.init()
            VoxelSniper.voxelsniper = MinestomVoxelSniper(Files.createTempDirectory("vs").toFile())
            VoxelBrushManager.initialize()
            initialised = true
        }
    }

    @Test
    fun `a sniper's setup survives a snapshot and restore`() {
        val original = Sniper(QuietPlayer(UUID.randomUUID()))
        val toolId = SniperPersistence.snapshot(original).tools.first().id
        val data = original.getSnipeData(toolId)
        data.brushSize = 7
        data.voxelHeight = 3
        data.setcCen(2)
        data.range = 40
        data.isRanged = true
        data.voxelSubstance = material("oak_slab").createBlockData("minecraft:oak_slab[type=top,waterlogged=false]")
        data.replaceSubstance = material("dirt").createBlockData("minecraft:dirt")
        data.voxelList = VoxelList().apply { add(material("stone")); add(material("glass")) }
        val ball = VoxelBrushManager.getInstance().getBrushForHandle("ball")
        original.setBrush(toolId, original.instantiateBrush(ball)!!)

        val json = SniperPersistence.snapshotJson(original)
        val restored = Sniper(QuietPlayer(UUID.randomUUID()))
        assertNotEquals(json, SniperPersistence.snapshotJson(restored), "a fresh sniper must start different")

        SniperPersistence.apply(restored, com.google.gson.Gson().fromJson(json, SniperPersistence.Stored::class.java))

        assertEquals(json, SniperPersistence.snapshotJson(restored))
    }

    private fun material(key: String): VoxelMaterial = VoxelMaterial.getMaterial("minecraft", key)!!

    private companion object {
        var initialised = false
    }
}

private class QuietPlayer(private val uuid: UUID) : IPlayer {
    override fun getUniqueId(): UUID = uuid
    override fun getName(): String = "builder"
    override fun getSniper(): Sniper = notModelled()
    override fun sendMessage(message: String) = Unit
    override fun sendMessage(message: Component) = Unit
    override fun hasPermission(permissionNode: String): Boolean = true
    override fun isSneaking(): Boolean = false
    override fun teleport(location: BaseLocation) = notModelled()
    override fun launchProjectile(type: VoxelEntityType, velocity: VoxelVector): IEntity = notModelled()
    override fun getItemInHand(): VoxelMaterial = notModelled()
    override fun getType(): VoxelEntityType = notModelled()
    override fun remove() = notModelled()
    override fun getEntityId(): Int = notModelled()
    override fun getLocation(): BaseLocation = notModelled()
    override fun getEyeLocation(): BaseLocation = notModelled()
    override fun getWorld(): IWorld = notModelled()
    override fun addPassenger(entity: IEntity) = notModelled()
    override fun getPassengers(): List<IEntity> = notModelled()
    override fun getNearbyEntities(x: Int, y: Int, z: Int): List<IEntity> = notModelled()
    override fun eject() = notModelled()
    override fun teleport(other: IEntity): Boolean = notModelled()

    private fun notModelled(): Nothing = throw NotImplementedError("not modelled")
}
