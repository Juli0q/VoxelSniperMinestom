package de.ionnetwork.voxelsniper.minestom.state

import com.github.kevindagame.VoxelBrushManager
import com.github.kevindagame.snipe.SnipeAction
import com.github.kevindagame.snipe.SnipeData
import com.github.kevindagame.snipe.SnipeTool
import com.github.kevindagame.snipe.Sniper
import com.github.kevindagame.util.VoxelList
import com.github.kevindagame.voxelsniper.blockdata.IBlockData
import com.github.kevindagame.voxelsniper.entity.player.IPlayer
import com.github.kevindagame.voxelsniper.material.VoxelMaterial
import com.google.gson.Gson
import de.ionnetwork.minestomconversion.extension.state.PlayerStateStore
import de.ionnetwork.minestomconversion.extension.state.PlayerStates
import de.ionnetwork.voxelsniper.minestom.entity.MinestomPlayers
import de.ionnetwork.voxelsniper.minestom.work.MapWork
import org.slf4j.LoggerFactory
import java.util.UUID
import java.util.concurrent.ConcurrentHashMap

/**
 * Keeps a builder's VoxelSniper setup - every tool's bound items, brush, brush size, materials,
 * voxel list, height, centre and range - across disconnects, node restarts and node moves, through
 * the server's [PlayerStates] store. Before this a Sniper lived and died with the connection.
 *
 * Saved after every VoxelSniper command (the only way that state changes), and only when the
 * snapshot actually differs; restored once on spawn. A brush's own extra parameters (`/b e` erode
 * settings and the like) live in private fields of each brush class and are not kept - the brush
 * comes back with its defaults.
 */
object SniperPersistence {
    private val log = LoggerFactory.getLogger(SniperPersistence::class.java)
    private const val KEY = "voxelsniper"
    private val gson = Gson()

    /** The snapshot last saved or restored, per player; a command that changed nothing writes nothing. */
    private val last = ConcurrentHashMap<UUID, String>()

    /** `Sniper.tools` - private in VoxelSniperCore 8.14.0, and the only list of a sniper's tool ids. */
    private val toolsField = Sniper::class.java.getDeclaredField("tools").apply { isAccessible = true }

    internal data class Stored(val version: Int = 1, val tools: List<StoredTool> = emptyList())

    internal data class StoredTool(
        /** Null is VoxelSniper's own default tool, the one every sniper starts with. */
        val id: String?,
        val actions: Map<String, String> = emptyMap(),
        val brush: String? = null,
        val size: Int? = null,
        val voxel: String? = null,
        val replace: String? = null,
        val voxelList: List<String> = emptyList(),
        val height: Int? = null,
        val center: Int? = null,
        val range: Int? = null,
        val ranged: Boolean? = null,
    )

    /** The server's store, or null - on a server that keeps none, or one older than the store itself. */
    private fun store(): PlayerStateStore? = try {
        PlayerStates.get()
    } catch (e: LinkageError) {
        null
    }

    /** Reads what [player] had and applies it in line with their snipes and commands, unless they already changed something. */
    fun restore(player: IPlayer) {
        val store = store() ?: return
        val uuid = player.uniqueId
        store.load(uuid, KEY).whenComplete { raw, error ->
            if (error != null) {
                log.warn("Could not load VoxelSniper setup of {}: {}", player.name, error.message)
                return@whenComplete
            }
            if (raw == null) return@whenComplete
            MapWork.submit(uuid, target = null) {
                // Left again before it was read.
                if (MinestomPlayers.byUuid(uuid) !== player) return@submit
                // A command already ran this visit: what the player did wins over what was stored.
                if (last.containsKey(uuid)) return@submit
                try {
                    apply(player.sniper, gson.fromJson(raw, Stored::class.java))
                    last[uuid] = snapshotJson(player.sniper)
                } catch (e: Exception) {
                    log.warn("Could not restore VoxelSniper setup of {}: {}", player.name, e.message)
                }
            }
        }
    }

    /** After a VoxelSniper command: saves the setup if it changed. On the thread that ran the command. */
    fun afterCommand(player: IPlayer) {
        val store = store() ?: return
        val json = try {
            snapshotJson(player.sniper)
        } catch (e: Exception) {
            log.warn("Could not read VoxelSniper setup of {}: {}", player.name, e.message)
            return
        }
        val changed = last.put(player.uniqueId, json) != json
        // A command can still be running when its player disconnects. Remembered past that, it would look like a
        // command of their next visit, and their setup would not be restored.
        if (MinestomPlayers.byUuid(player.uniqueId) !== player) last.remove(player.uniqueId)
        if (changed) store.save(player.uniqueId, KEY, json)
    }

    fun forget(player: UUID) {
        last.remove(player)
    }

    internal fun snapshotJson(sniper: Sniper): String = gson.toJson(snapshot(sniper))

    @Suppress("UNCHECKED_CAST")
    internal fun snapshot(sniper: Sniper): Stored {
        val tools = toolsField.get(sniper) as Map<String?, SnipeTool>
        return Stored(tools = tools.entries.sortedBy { it.key ?: "" }.map { (id, tool) ->
            val data = tool.snipeData
            StoredTool(
                id = id,
                actions = tool.actionTools.entries.associate { (material, action) -> material.id() to action.name },
                brush = tool.currentBrush?.let(::handleOf),
                size = data.brushSize,
                voxel = data.voxelSubstance?.asString,
                replace = data.replaceSubstance?.asString,
                voxelList = data.voxelList?.list?.map { it.id() } ?: emptyList(),
                height = data.voxelHeight,
                center = data.getcCen(),
                range = data.range,
                ranged = data.isRanged,
            )
        })
    }

    internal fun apply(sniper: Sniper, stored: Stored) {
        for (tool in stored.tools) {
            for ((materialId, actionName) in tool.actions) {
                val material = materialOf(materialId) ?: continue
                val action = SnipeAction.entries.firstOrNull { it.name == actionName } ?: continue
                sniper.setTool(tool.id, action, material)
            }
            val data = sniper.getSnipeData(tool.id) ?: continue
            tool.brush?.let { handle ->
                VoxelBrushManager.getInstance().getBrushForHandle(handle)?.let { brush ->
                    sniper.instantiateBrush(brush)?.let { sniper.setBrush(tool.id, it) }
                }
            }
            tool.size?.let(data::setBrushSize)
            tool.voxel?.let(::blockDataOf)?.let(data::setVoxelSubstance)
            tool.replace?.let(::blockDataOf)?.let(data::setReplaceSubstance)
            if (tool.voxelList.isNotEmpty()) {
                data.voxelList = VoxelList().apply { tool.voxelList.mapNotNull(::materialOf).forEach(::add) }
            }
            tool.height?.let(data::setVoxelHeight)
            tool.center?.let(data::setcCen)
            tool.range?.let(data::setRange)
            tool.ranged?.let(data::setRanged)
        }
    }

    /** The handle `/b` takes for this brush - the registry key whose data has the brush's name. */
    private fun handleOf(brush: com.github.kevindagame.brush.IBrush): String? =
        VoxelBrushManager.getInstance().registeredBrushesMap.entries
            .firstOrNull { it.value.name == brush.name }?.key

    private fun VoxelMaterial.id(): String = "${getNameSpace()}:${getKey()}"

    private fun materialOf(id: String): VoxelMaterial? {
        val colon = id.indexOf(':')
        return if (colon < 0) VoxelMaterial.getMaterial("minecraft", id)
        else VoxelMaterial.getMaterial(id.substring(0, colon), id.substring(colon + 1))
    }

    /** Parses what [IBlockData.getAsString] wrote: `namespace:key` plus an optional `[state]`. */
    private fun blockDataOf(text: String): IBlockData? {
        val bracket = text.indexOf('[')
        val id = if (bracket < 0) text else text.substring(0, bracket)
        return materialOf(id)?.createBlockData(text)
    }
}
