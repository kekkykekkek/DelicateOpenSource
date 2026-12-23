package dev.delicate.gui

import dev.delicate.gui.kit.Ui
import dev.delicate.module.modules.client.ClickGuiModule
import dev.delicate.render.Render2D
import net.minecraft.client.gui.GuiGraphicsExtractor
import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.atan2
import kotlin.math.cos
import kotlin.math.roundToInt
import kotlin.math.sin
import kotlin.math.sqrt
import kotlin.random.Random

/** The ClickGUI's background: dots that trail and circle the cursor, rising triangles, or a network of circles. */
internal object GuiParticles {
    /** The screen the particles move about, as of the last frame. */
    private var width = 0
    private var height = 0

    /** Tops the dots up to the Count setting for a screen [width] by [height], as the GUI opens. */
    fun fill(
        width: Int,
        height: Int,
    ) {
        this.width = width
        this.height = height
        syncParticles()
    }

    /** Moves the chosen style on a frame and draws it, faded by [alpha]. */
    fun draw(
        context: GuiGraphicsExtractor,
        width: Int,
        height: Int,
        cursorX: Float,
        cursorY: Float,
        alpha: Float,
    ) {
        this.width = width
        this.height = height
        when (ClickGuiModule.instance?.particleStyle?.value ?: 0) {
            1 -> {
                syncTriangles()
                updateTriangles()
                drawTriangles(context, alpha)
            }

            2 -> {
                syncCircles()
                updateCircles()
                drawNetwork(context, alpha)
            }

            else -> {
                syncParticles()
                updateParticles(cursorX, cursorY)
                drawParticles(context, alpha)
            }
        }
    }

    private fun particleCount() = ClickGuiModule.instance?.particleCount?.value ?: 15

    private fun particleSize() = ClickGuiModule.instance?.particleSize?.value ?: 3

    private fun particleSpeed() = ClickGuiModule.instance?.particleSpeed?.value?.toFloat() ?: 400f

    private val PARTICLE_STEP_MS = 8.0
    private val PARTICLE_MAX_DT_MS = 50.0

    private val PARTICLE_TRAIL_ALPHA = 0.6f

    // Trail = one thin line segment between each pair of remembered positions.

    private val TRAIL_WIDTH = 1.5f

    /** Capacity of a particle's trail; the Trail Length setting draws up to this many. */
    private val TRAIL_POINTS = 24
    private val TRAIL_SPACING = 6f // a new trail point every 6 px travelled

    private val ORBIT_CAPTURE_RADIUS = 70f // how close the cursor must be to grab a particle
    private val ORBIT_RADIUS = 28f // radius of the circle
    private val ORBIT_LINEAR_SPEED = 550f // px/s along the circle at its fastest
    private val ORBIT_TURNS = 1.5f // laps before it leaves
    private val ORBIT_EASE = 0.3f // share of the orbit spent easing in and easing out
    private val TWO_PI = (2.0 * PI).toFloat()

    private class Particle(var x: Float, var y: Float, var vx: Float, var vy: Float) {
        // Trail positions live in fixed arrays, so nothing is allocated per frame.
        val trailX = FloatArray(TRAIL_POINTS)
        val trailY = FloatArray(TRAIL_POINTS)
        var trailHead = 0
        var trailCount = 0

        fun pushTrail() {
            trailX[trailHead] = x
            trailY[trailHead] = y
            trailHead = (trailHead + 1) % TRAIL_POINTS
            if (trailCount < TRAIL_POINTS) trailCount++
        }

        fun pushTrailIfFar(minDist: Float) {
            if (trailCount > 0) {
                val last = (trailHead - 1 + TRAIL_POINTS) % TRAIL_POINTS
                val dx = x - trailX[last]
                val dy = y - trailY[last]
                if (dx * dx + dy * dy < minDist * minDist) return
            }
            pushTrail()
        }

        // Cursor circle state
        var orbiting = false
        var armed = true
        var orbitAngle = 0f
        var orbitDir = 1f
        var orbitEntryRadius = 0f
        var orbitTravelled = 0f
    }

    private val particles = mutableListOf<Particle>()
    private var particleAccumMs = 0.0

    private var particleLastNs = 0L

    private class TriangleParticle(
        var x: Float,
        var y: Float,
        var speed: Float,
        var size: Float,
        var ageMs: Float,
        var lifeMs: Float,
    )

    private val triangles = mutableListOf<TriangleParticle>()
    private var triangleLastNs = 0L

    private val TRIANGLE_FADE_IN_SHARE = 0.12f
    private val TRIANGLE_FADE_OUT_SHARE = 0.25f
    private val TRIANGLE_OUTLINE_THICKNESS = 1.4f

    private class CircleParticle(
        var x: Float,
        var y: Float,
        var vx: Float,
        var vy: Float,
        var radius: Float,
        val speedRatio: Float,
        val sizeRatio: Float,
    )

    private val circleParticles = mutableListOf<CircleParticle>()
    private var circleLastNs = 0L

    private val NETWORK_LINE_THICKNESS = 1f

    /** Line alpha at zero distance; fades to 0 at the Connect Distance setting. */
    private val NETWORK_LINE_ALPHA = 0.55f

    /** Adds or drops particles until there are as many as the Count setting asks for. */
    private fun syncParticles() {
        val want = particleCount()
        while (particles.size > want) particles.removeAt(particles.size - 1)
        while (particles.size < want) {
            val angle = (particles.size % 4) * (PI / 2) + Random.nextDouble(0.35, 1.2)
            val speed = particleSpeed()
            particles.add(
                Particle(
                    Random.nextFloat() * (width - particleSize()).coerceAtLeast(1),
                    Random.nextFloat() * (height - particleSize()).coerceAtLeast(1),
                    (cos(angle) * speed).toFloat(),
                    (sin(angle) * speed).toFloat(),
                ),
            )
        }
    }

    /** One thin line from A to B that fades from colA to colB. */
    private fun trailSegment(
        context: GuiGraphicsExtractor,
        ax: Float,
        ay: Float,
        bx: Float,
        by: Float,
        colA: Int,
        colB: Int,
    ) {
        val dx = bx - ax
        val dy = by - ay
        val len = sqrt(dx * dx + dy * dy)
        if (len < 0.5f) return

        // Draw one gradient quad in a rotated coordinate system: local +y points from A to B.
        val pose = context.pose()
        pose.pushMatrix()
        pose.translate(ax, ay)
        pose.rotate(atan2(-dx, dy))
        pose.scale(TRAIL_WIDTH / 2f, len) // x: -1..1 becomes the line width, y: 0..1 becomes the length
        Render2D.gradientV(context, -1, 0, 1, 1, colA, colB)
        pose.popMatrix()
    }

    private fun drawParticles(context: GuiGraphicsExtractor, alpha: Float) {
        val style = ClickGuiModule.instance
        val color = Ui.accent
        val size = particleSize()
        val half = size / 2f
        val trailPoints = if (style?.trails?.value == false) 0 else style?.trailLength?.value ?: TRAIL_POINTS
        val n = trailPoints.toFloat()
        val base = PARTICLE_TRAIL_ALPHA * alpha

        for (p in particles) {
            var ax = p.x + half
            var ay = p.y + half
            var aFade = 1f

            // Walk from the head back through the remembered positions, one line per step.
            for (k in 0 until minOf(p.trailCount, trailPoints)) {
                val life = 1f - (k + 1) / n
                if (life <= 0f) break

                val idx = (p.trailHead - 1 - k + TRAIL_POINTS) % TRAIL_POINTS
                val bx = p.trailX[idx] + half
                val by = p.trailY[idx] + half
                val bFade = life * life

                trailSegment(
                    context,
                    ax,
                    ay,
                    bx,
                    by,
                    Render2D.scaleAlpha(color, aFade * base),
                    Render2D.scaleAlpha(color, bFade * base),
                )
                ax = bx
                ay = by
                aFade = bFade
            }

            val hx = p.x.roundToInt()
            val hy = p.y.roundToInt()
            Render2D.rect(context, hx, hy, hx + size, hy + size, Render2D.scaleAlpha(color, alpha))
        }
    }

    private fun smooth01(t: Float): Float {
        val c = t.coerceIn(0f, 1f)
        return c * c * (3f - 2f * c)
    }
    private fun triangleLife() = ClickGuiModule.instance?.triangleLife?.value?.toFloat() ?: 2500f

    /**
     * One new triangle. [scatter] places it anywhere with a random age, for the initial fill; later respawns start at
     * the bottom edge.
     */
    private fun spawnTriangle(scatter: Boolean): TriangleParticle {
        val baseSize = particleSize().toFloat() * 3f // reads better a few sizes larger than a dot
        val size = baseSize * (0.7f + Random.nextFloat() * 0.6f) // 0.7x .. 1.3x, so they differ
        val life = triangleLife() * (0.8f + Random.nextFloat() * 0.4f)
        val speed = particleSpeed() * (0.4f + Random.nextFloat() * 0.9f) // each one its own speed
        val x = Random.nextFloat() * width.coerceAtLeast(1)
        val y = if (scatter) Random.nextFloat() * (height + baseSize) - baseSize else height.toFloat() + size
        val age = if (scatter) Random.nextFloat() * life else 0f
        return TriangleParticle(x, y, speed, size, age, life)
    }

    /** Adds or drops triangles until there are as many as the Count setting asks for. */
    private fun syncTriangles() {
        val want = particleCount()
        while (triangles.size > want) triangles.removeAt(triangles.size - 1)
        while (triangles.size < want) triangles.add(spawnTriangle(scatter = true))
    }

    private fun updateTriangles() {
        val now = System.nanoTime()
        val dtMs = if (triangleLastNs == 0L) 0f else ((now - triangleLastNs) / 1_000_000.0).toFloat().coerceAtMost(50f)
        triangleLastNs = now
        val dtS = dtMs / 1000f

        for (i in triangles.indices) {
            val t = triangles[i]
            t.ageMs += dtMs
            t.y -= t.speed * dtS
            // Respawns either once its life runs out or once it has drifted above the screen.
            if (t.ageMs >= t.lifeMs || t.y < -t.size * 2f) {
                triangles[i] = spawnTriangle(scatter = false)
            }
        }
    }

    /** A solid-colour line of given [thickness], drawn as one rotated rect. */
    private fun solidLine(
        context: GuiGraphicsExtractor,
        ax: Float,
        ay: Float,
        bx: Float,
        by: Float,
        color: Int,
        thickness: Float,
    ) {
        val dx = bx - ax
        val dy = by - ay
        val len = sqrt(dx * dx + dy * dy)
        if (len < 0.5f) return

        val pose = context.pose()
        pose.pushMatrix()
        pose.translate(ax, ay)
        pose.rotate(atan2(-dx, dy))
        pose.scale(thickness / 2f, len)
        Render2D.rect(context, -1, 0, 1, 1, color)
        pose.popMatrix()
    }

    /** A filled triangle, apex up, drawn as a stack of horizontal bands. */
    private fun drawFilledTriangleUp(
        context: GuiGraphicsExtractor,
        cx: Float,
        apexY: Float,
        baseY: Float,
        halfBaseW: Float,
        color: Int,
    ) {
        val h = baseY - apexY
        if (h <= 0f) return
        val rows = h.roundToInt().coerceIn(4, 14)
        for (i in 0 until rows) {
            val t0 = i.toFloat() / rows
            val t1 = (i + 1).toFloat() / rows
            val y0 = (apexY + h * t0).roundToInt()
            val y1 = (apexY + h * t1).roundToInt().coerceAtLeast(y0 + 1)
            val wAvg = halfBaseW * (t0 + t1) / 2f
            val x0 = (cx - wAvg).roundToInt()
            val x1 = (cx + wAvg).roundToInt().coerceAtLeast(x0 + 1)
            Render2D.rect(context, x0, y0, x1, y1, color)
        }
    }

    private fun drawTriangles(context: GuiGraphicsExtractor, globalAlpha: Float) {
        val fill = Ui.accent
        val outline = Render2D.lerpArgb(fill, 0xFFFFFFFF.toInt(), 0.55f)

        for (t in triangles) {
            val fadeIn = (t.ageMs / (t.lifeMs * TRIANGLE_FADE_IN_SHARE)).coerceIn(0f, 1f)
            val fadeOutStart = t.lifeMs * (1f - TRIANGLE_FADE_OUT_SHARE)
            val fadeOut = if (t.ageMs <= fadeOutStart) {
                1f
            } else {
                (1f - (t.ageMs - fadeOutStart) / (t.lifeMs * TRIANGLE_FADE_OUT_SHARE)).coerceIn(0f, 1f)
            }
            val alpha = fadeIn * fadeOut * globalAlpha
            if (alpha < 0.02f) continue

            val halfBase = t.size * 0.58f
            val apexY = t.y - t.size
            val baseY = t.y

            drawFilledTriangleUp(context, t.x, apexY, baseY, halfBase, Render2D.scaleAlpha(fill, alpha * 0.85f))

            val lx = t.x - halfBase
            val rx = t.x + halfBase
            val outlineColor = Render2D.scaleAlpha(outline, alpha)
            solidLine(context, t.x, apexY, lx, baseY, outlineColor, TRIANGLE_OUTLINE_THICKNESS)
            solidLine(context, lx, baseY, rx, baseY, outlineColor, TRIANGLE_OUTLINE_THICKNESS)
            solidLine(context, rx, baseY, t.x, apexY, outlineColor, TRIANGLE_OUTLINE_THICKNESS)
        }
    }

    private fun connectDistance() = ClickGuiModule.instance?.networkConnectDistance?.value?.toFloat() ?: 90f

    private fun spawnCircle(): CircleParticle {
        val speedRatio = 0.3f + Random.nextFloat() * 0.9f
        val sizeRatio = 0.8f + Random.nextFloat() * 0.6f
        val speed = particleSpeed() * speedRatio
        val angle = Random.nextFloat() * (2f * PI.toFloat())
        val radius = particleSize().toFloat() * sizeRatio
        return CircleParticle(
            Random.nextFloat() * width.coerceAtLeast(1),
            Random.nextFloat() * height.coerceAtLeast(1),
            cos(angle) * speed,
            sin(angle) * speed,
            radius,
            speedRatio,
            sizeRatio,
        )
    }

    /** Adds or drops circles until there are as many as the Count setting asks for. */
    private fun syncCircles() {
        val want = particleCount()
        while (circleParticles.size > want) circleParticles.removeAt(circleParticles.size - 1)
        while (circleParticles.size < want) circleParticles.add(spawnCircle())
    }

    private fun updateCircles() {
        val now = System.nanoTime()
        val dtS = if (circleLastNs == 0L) 0f else ((now - circleLastNs) / 1_000_000_000.0).toFloat().coerceAtMost(0.05f)
        circleLastNs = now

        val maxX = width.toFloat()
        val maxY = height.toFloat()
        val speed = particleSpeed()
        val targetSize = particleSize().toFloat()

        for (c in circleParticles) {
            // Rescaled to the Speed setting so a change applies to circles already on screen. Each keeps its own random
            // ratio.
            val v = sqrt(c.vx * c.vx + c.vy * c.vy)
            if (v > 0f) {
                val ratio = c.speedRatio
                val wanted = speed * ratio
                if (abs(v - wanted) > 0.5f) {
                    val k = wanted / v
                    c.vx *= k
                    c.vy *= k
                }
            }

            // Eased toward the Size setting rather than snapped, so a change doesn't pop.
            val wantedRadius = targetSize * c.sizeRatio
            c.radius += (wantedRadius - c.radius) * (10f * dtS).coerceAtMost(1f)

            c.x += c.vx * dtS
            c.y += c.vy * dtS

            if (c.x < c.radius) {
                c.x = c.radius
                c.vx = abs(c.vx)
            } else if (c.x > maxX - c.radius) {
                c.x = maxX - c.radius
                c.vx = -abs(c.vx)
            }
            if (c.y < c.radius) {
                c.y = c.radius
                c.vy = abs(c.vy)
            } else if (c.y > maxY - c.radius) {
                c.y = maxY - c.radius
                c.vy = -abs(c.vy)
            }
        }
    }

    private fun drawNetwork(context: GuiGraphicsExtractor, globalAlpha: Float) {
        val color = Ui.accent
        val connect = connectDistance()

        // Lines first, so the circles sit visibly on top of their own connections.
        for (i in circleParticles.indices) {
            val a = circleParticles[i]
            for (j in i + 1 until circleParticles.size) {
                val b = circleParticles[j]
                val dx = a.x - b.x
                val dy = a.y - b.y
                val dist = sqrt(dx * dx + dy * dy)
                if (dist >= connect) continue

                val fade = (1f - dist / connect).coerceIn(0f, 1f)
                val lineAlpha = fade * NETWORK_LINE_ALPHA * globalAlpha
                if (lineAlpha < 0.02f) continue

                solidLine(context, a.x, a.y, b.x, b.y, Render2D.scaleAlpha(color, lineAlpha), NETWORK_LINE_THICKNESS)
            }
        }

        for (c in circleParticles) {
            val d = (c.radius * 2f).roundToInt().coerceAtLeast(1)
            Render2D.circle(context, c.x.roundToInt(), c.y.roundToInt(), d, Render2D.scaleAlpha(color, globalAlpha))
        }
    }

    /** Returns true while the particle is circling the cursor, so normal movement is skipped. */
    private fun orbitCursor(p: Particle, cursorX: Float, cursorY: Float, stepS: Float): Boolean {
        val half = particleSize() / 2f

        if (!p.orbiting) {
            val dx = p.x + half - cursorX
            val dy = p.y + half - cursorY
            val dist = sqrt(dx * dx + dy * dy)

            if (dist > ORBIT_CAPTURE_RADIUS) {
                p.armed = true
                return false
            }
            if (!p.armed) return false
            if (p.vx * dx + p.vy * dy >= 0f) return false // only grab particles flying toward the cursor

            p.orbitDir = if (dx * p.vy - dy * p.vx >= 0f) 1f else -1f // keep its natural turning direction
            p.orbitAngle = atan2(dy, dx)
            p.orbitEntryRadius = dist
            p.orbitTravelled = 0f
            p.orbiting = true
            p.armed = false
        }

        val total = TWO_PI * ORBIT_TURNS
        val progress = (p.orbitTravelled / total).coerceIn(0f, 1f)

        // Radius glides from where it was grabbed onto the circle over the first part of the orbit.
        val t = (progress / ORBIT_EASE).coerceIn(0f, 1f)
        val radius = (p.orbitEntryRadius + (ORBIT_RADIUS - p.orbitEntryRadius) * (1f - (1f - t) * (1f - t)))
            .coerceAtLeast(8f)

        // Speed starts at normal, ramps up mid-orbit, and comes back to normal at the end.
        val fast = minOf(smooth01(progress / ORBIT_EASE), smooth01((1f - progress) / ORBIT_EASE))
        val cruise = particleSpeed()
        val speed = cruise + (maxOf(ORBIT_LINEAR_SPEED, cruise) - cruise) * fast

        // Angle step from linear speed, so it moves at a steady pace whatever the radius.
        val dAngle = minOf(speed / radius * stepS, total - p.orbitTravelled)
        p.orbitAngle += p.orbitDir * dAngle
        p.orbitTravelled += dAngle

        p.x = cursorX + cos(p.orbitAngle) * radius - half
        p.y = cursorY + sin(p.orbitAngle) * radius - half

        if (p.orbitTravelled >= total) {
            // Leave along the tangent at normal speed: same direction and speed, so nothing snaps.
            p.vx = -sin(p.orbitAngle) * p.orbitDir * cruise
            p.vy = cos(p.orbitAngle) * p.orbitDir * cruise
            p.orbiting = false
        }
        return true
    }

    private fun updateParticles(cursorX: Float, cursorY: Float) {
        val now = System.nanoTime()
        val dtMs = if (particleLastNs == 0L) 0.0 else ((now - particleLastNs) / 1_000_000.0).coerceAtMost(PARTICLE_MAX_DT_MS)
        particleLastNs = now
        particleAccumMs += dtMs

        val maxX = (width - particleSize()).coerceAtLeast(0).toFloat()
        val maxY = (height - particleSize()).coerceAtLeast(0).toFloat()
        val stepS = (PARTICLE_STEP_MS / 1000.0).toFloat()
        val speed = particleSpeed()
        // A particle already circling finishes its lap when the orbit is switched off.
        val orbit = ClickGuiModule.instance?.cursorOrbit?.value != false

        while (particleAccumMs >= PARTICLE_STEP_MS) {
            particleAccumMs -= PARTICLE_STEP_MS

            for (p in particles) {
                p.pushTrailIfFar(TRAIL_SPACING)

                // While circling, orbitCursor moves the particle, so skip the straight-line move.
                if (!((orbit || p.orbiting) && orbitCursor(p, cursorX, cursorY, stepS))) {
                    // Held to the Speed setting, so a change to it applies to particles in flight.
                    val v = sqrt(p.vx * p.vx + p.vy * p.vy)
                    if (v > 0f && abs(v - speed) > 0.5f) {
                        p.vx *= speed / v
                        p.vy *= speed / v
                    }
                    p.x += p.vx * stepS
                    p.y += p.vy * stepS

                    if (p.x < 0f) {
                        p.x = -p.x
                        p.vx = abs(p.vx)
                    } else if (p.x > maxX) {
                        p.x = 2f * maxX - p.x
                        p.vx = -abs(p.vx)
                    }
                    if (p.y < 0f) {
                        p.y = -p.y
                        p.vy = abs(p.vy)
                    } else if (p.y > maxY) {
                        p.y = 2f * maxY - p.y
                        p.vy = -abs(p.vy)
                    }
                }
                p.x = p.x.coerceIn(0f, maxX)
                p.y = p.y.coerceIn(0f, maxY)
            }
        }
    }
}
