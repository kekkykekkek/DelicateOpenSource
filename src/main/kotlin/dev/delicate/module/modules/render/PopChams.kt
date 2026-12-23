package dev.delicate.module.modules.render

import com.mojang.blaze3d.vertex.PoseStack
import com.mojang.math.Axis
import dev.delicate.event.ResetReason
import dev.delicate.event.events.RenderWorldEvent
import dev.delicate.event.events.TickEvent
import dev.delicate.module.Category
import dev.delicate.module.Module
import dev.delicate.module.setting.ModColor
import dev.delicate.render.RenderPhase
import dev.delicate.util.input.Keys
import it.unimi.dsi.fastutil.ints.Int2ObjectOpenHashMap
import net.minecraft.client.model.geom.ModelLayers
import net.minecraft.client.model.`object`.crystal.EndCrystalModel
import net.minecraft.client.model.player.PlayerModel
import net.minecraft.client.player.AbstractClientPlayer
import net.minecraft.client.renderer.SubmitNodeCollector
import net.minecraft.client.renderer.rendertype.RenderTypes
import net.minecraft.client.renderer.texture.OverlayTexture
import net.minecraft.resources.Identifier
import net.minecraft.world.entity.boss.enderdragon.EndCrystal
import net.minecraft.world.entity.player.Player
import net.minecraft.world.entity.player.PlayerModelType

class PopChams :
    Module(
        name = "PopChams",
        description = "Ghost pop models for totems and crystals",
        category = Category.RENDER,
        key = Keys.UNKNOWN,
    ) {
    val crystals = bool("Crystals", "Show crystal pops", true)
    val totems = bool("Totems", "Show totem pops", true)

    val crystalColor =
        color(
            "Crystal Color",
            default = ModColor(255, 60, 60, 120),
        )

    val totemColor =
        color(
            "Totem Color",
            default = ModColor(180, 110, 255, 120),
        )

    val alpha =
        float(
            "Alpha",
            "Transparency",
            60f,
            5f,
            255f,
        )

    val fadeTime =
        float(
            "Fade Time",
            "Fade duration",
            1.5f,
            .1f,
            5f,
        )

    val riseSpeed =
        float(
            "Rise Speed",
            "Upward motion",
            .5f,
            0f,
            2f,
        )

    val ghostScale =
        float(
            "Ghost Scale",
            "Pop size",
            1.03f,
            .5f,
            2f,
        )

    val wireframe =
        bool(
            "Wireframe",
            "Outline overlay",
            true,
        )

    val glow =
        bool(
            "Glow",
            "Soft halo around the ghost",
            true,
        )

    val flash =
        bool(
            "Flash",
            "Start white-hot and cool into the pop colour",
            true,
        )

    val expand =
        bool(
            "Expand",
            "Swell outward while fading",
            true,
        )

    private enum class PopType {
        CRYSTAL,
        TOTEM,
    }

    private data class Pop(
        val x: Double,
        val y: Double,
        val z: Double,
        val yaw: Float,
        val age: Float,
        val time: Long,
        val type: PopType,
        val skinTexture: Identifier? = null,
        val slim: Boolean = false,
        /** A crystal pop owns its model. */
        val crystalModel: EndCrystalModel? = null,
    )

    private data class CrystalSnapshot(
        val x: Double,
        val y: Double,
        val z: Double,
        val age: Float,
    )

    private val pops = mutableListOf<Pop>()
    private var trackedCrystals = Int2ObjectOpenHashMap<CrystalSnapshot>()
    private var scratchCrystals = Int2ObjectOpenHashMap<CrystalSnapshot>()

    private var playerModel: PlayerModel? = null
    private var slimModel: PlayerModel? = null

    /** A fresh crystal model with the base already hidden; one per live pop. */
    private fun bakeCrystalModel(): EndCrystalModel {
        val root =
            mc.entityModels.bakeLayer(ModelLayers.END_CRYSTAL)

        return EndCrystalModel(root).also {
            it.base.visible = false
        }
    }

    private fun getPlayerModel(slim: Boolean): PlayerModel {
        if (slim) {
            return slimModel ?: run {
                val root =
                    mc.entityModels.bakeLayer(ModelLayers.PLAYER_SLIM)

                PlayerModel(
                    root,
                    true,
                ).also {
                    slimModel = it
                }
            }
        }

        return playerModel ?: run {
            val root =
                mc.entityModels.bakeLayer(ModelLayers.PLAYER)

            PlayerModel(
                root,
                false,
            ).also {
                playerModel = it
            }
        }
    }

    fun addPop(player: Player) {
        if (!totems.value) {
            return
        }

        val skin =
            player as? AbstractClientPlayer

        val texture =
            skin
                ?.skin
                ?.body()
                ?.texturePath()

        val slim =
            skin?.skin?.model() ==
                PlayerModelType.SLIM

        pops.add(
            Pop(
                player.x,
                player.y,
                player.z,
                player.yBodyRot,
                player.tickCount.toFloat(),
                System.currentTimeMillis(),
                PopType.TOTEM,
                texture,
                slim,
            ),
        )
    }

    override fun onReset(reason: ResetReason) {
        trackedCrystals.clear()
        pops.clear()
    }

    override fun onEnable() {
        registerRenderListener()

        onEvent<TickEvent> { event ->
            val world =
                event.mc.level
                    ?: return@onEvent

            val current = scratchCrystals
            current.clear()

            for (e in world.entitiesForRendering()) {
                if (e is EndCrystal) {
                    current.put(e.id, CrystalSnapshot(e.x, e.y, e.z, e.tickCount.toFloat()))
                }
            }

            if (crystals.value) {
                val now = System.currentTimeMillis()

                val iterator = trackedCrystals.int2ObjectEntrySet().fastIterator()
                while (iterator.hasNext()) {
                    val entry = iterator.next()
                    if (current.containsKey(entry.intKey)) continue
                    val snap = entry.value
                    pops.add(
                        Pop(
                            snap.x,
                            snap.y,
                            snap.z,
                            0f,
                            snap.age,
                            now,
                            PopType.CRYSTAL,
                            crystalModel = bakeCrystalModel(),
                        ),
                    )
                }
            }

            scratchCrystals = trackedCrystals
            trackedCrystals = current
        }
    }

    private fun registerRenderListener() {
        onEvent<RenderWorldEvent> { event ->
            if (
                event.phase !=
                RenderPhase.END_MAIN
            ) {
                return@onEvent
            }

            val ctx = event.ctx

            val matrices = ctx.matrices()

            val collector = ctx.commandQueue()

            val cam =
                ctx
                    .gameRenderer()
                    .mainCamera
                    .position()

            val fadeMs =
                (fadeTime.value * 1000f)
                    .toLong()

            val now =
                System.currentTimeMillis()

            pops.removeAll {
                now - it.time >= fadeMs
            }

            for (pop in pops) {
                val elapsed =
                    now - pop.time

                val progress =
                    (elapsed.toFloat() / fadeMs)
                        .coerceIn(0f, 1f)

                // Ease-out so it bursts up then settles instead of drifting at a constant speed.
                val eased = 1f - (1f - progress) * (1f - progress)

                val rise =
                    riseSpeed.value *
                        eased

                val scale =
                    ghostScale.value *
                        if (expand.value) 1f + 0.18f * eased else 1f

                val c =
                    if (pop.type == PopType.CRYSTAL) {
                        crystalColor.value
                    } else {
                        totemColor.value
                    }

                val a =
                    (
                        c.a *
                            (alpha.value / 255f) *
                            (1f - progress) *
                            Math.sqrt((1f - progress).toDouble()).toFloat()
                        ).toInt()
                        .coerceIn(0, 255)

                if (a <= 0) {
                    continue
                }

                // Hot white at the moment of the pop, easing into the configured colour.
                val heat =
                    if (flash.value) {
                        (1f - progress) * (1f - progress) * (1f - progress) * 0.65f
                    } else {
                        0f
                    }

                val r = (c.r + (255 - c.r) * heat).toInt()
                val g = (c.g + (255 - c.g) * heat).toInt()
                val b = (c.b + (255 - c.b) * heat).toInt()

                val color =
                    (a shl 24) or
                        (r shl 16) or
                        (g shl 8) or
                        b

                val haloAlpha = (a * 0.35f).toInt().coerceIn(0, 255)

                val haloColor =
                    if (glow.value && haloAlpha > 0) {
                        (haloAlpha shl 24) or
                            (c.r shl 16) or
                            (c.g shl 8) or
                            c.b
                    } else {
                        0
                    }

                matrices.pushPose()

                matrices.translate(
                    pop.x - cam.x,
                    pop.y - cam.y + rise,
                    pop.z - cam.z,
                )

                when (pop.type) {
                    PopType.CRYSTAL ->
                        pop.crystalModel?.let { model ->
                            renderCrystalPop(
                                matrices,
                                collector,
                                color,
                                pop.age + elapsed / 50f,
                                model,
                                scale,
                                haloColor,
                            )
                        }

                    PopType.TOTEM ->
                        renderPlayerPop(
                            matrices,
                            collector,
                            color,
                            pop.yaw,
                            pop.skinTexture,
                            pop.slim,
                            scale,
                            haloColor,
                        )
                }

                matrices.popPose()
            }
        }
    }

    private fun renderCrystalPop(
        matrices: PoseStack,
        collector: SubmitNodeCollector,
        color: Int,
        age: Float,
        model: EndCrystalModel,
        scale: Float,
        haloColor: Int,
    ) {
        val texture = CRYSTAL_TEXTURE

        // transparency layer
        val layer =
            RenderTypes.itemEntityTranslucentCull(texture)

        matrices.pushPose()

        matrices.scale(scale, scale, scale)

        matrices.translate(
            0.0,
            -.5,
            0.0,
        )

        val spin = age * 3f

        model.outerGlass.yRot =
            Math
                .toRadians(
                    spin.toDouble(),
                ).toFloat()

        model.innerGlass.yRot =
            Math
                .toRadians(
                    spin.toDouble() * -1.5,
                ).toFloat()

        model.cube.yRot =
            Math
                .toRadians(
                    spin.toDouble() * 2,
                ).toFloat()

        if (haloColor != 0) {
            // Slightly larger, faint copy behind the body reads as a halo.
            matrices.pushPose()
            matrices.scale(1.14f, 1.14f, 1.14f)
            collector.order(0).submitModelPart(
                model.root(),
                matrices,
                layer,
                0xF000F0,
                OverlayTexture.NO_OVERLAY,
                null,
                haloColor,
                null,
            )
            matrices.popPose()
        }

        collector.order(0).submitModelPart(
            model.root(),
            matrices,
            layer,
            0xF000F0,
            OverlayTexture.NO_OVERLAY,
            null,
            color,
            null,
        )

        if (wireframe.value) {
            collector.order(0).submitModelPart(
                model.root(),
                matrices,
                RenderTypes.outline(texture),
                0xF000F0,
                OverlayTexture.NO_OVERLAY,
                null,
                color,
                null,
            )
        }

        matrices.popPose()
    }

    private fun renderPlayerPop(
        matrices: PoseStack,
        collector: SubmitNodeCollector,
        color: Int,
        yaw: Float,
        texture: Identifier?,
        slim: Boolean,
        scale: Float,
        haloColor: Int,
    ) {
        val model =
            getPlayerModel(slim)

        val skin = texture ?: DEFAULT_SKIN

        // transparency layer
        val layer =
            RenderTypes.itemEntityTranslucentCull(skin)

        matrices.pushPose()

        matrices.translate(
            0.0,
            1.501,
            0.0,
        )

        matrices.scale(
            scale,
            -scale,
            -scale,
        )

        matrices.rotateAround(Axis.YP.rotationDegrees(180f - yaw), 0f, 0f, 0f)

        model.resetPose()

        if (haloColor != 0) {
            matrices.pushPose()
            matrices.scale(1.08f, 1.08f, 1.08f)
            collector.order(0).submitModelPart(
                model.root(),
                matrices,
                layer,
                0xF000F0,
                OverlayTexture.NO_OVERLAY,
                null,
                haloColor,
                null,
            )
            matrices.popPose()
        }

        collector.order(0).submitModelPart(
            model.root(),
            matrices,
            layer,
            0xF000F0,
            OverlayTexture.NO_OVERLAY,
            null,
            color,
            null,
        )

        if (wireframe.value) {
            collector.order(0).submitModelPart(
                model.root(),
                matrices,
                RenderTypes.outline(skin),
                0xF000F0,
                OverlayTexture.NO_OVERLAY,
                null,
                color,
                null,
            )
        }

        matrices.popPose()
    }

    override fun onDisable() {
        pops.clear()
        trackedCrystals.clear()
    }

    private companion object {
        val CRYSTAL_TEXTURE: Identifier = Identifier.fromNamespaceAndPath("minecraft", "textures/entity/end_crystal/end_crystal.png")
        val DEFAULT_SKIN: Identifier = Identifier.fromNamespaceAndPath("minecraft", "textures/entity/player/wide/steve.png")
    }
}
