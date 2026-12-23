package dev.delicate.render

import org.joml.Matrix4f

object BobState {
    /** The view-bob and hurt-tilt pose the game folds into this frame's level projection. */
    val bobPose = Matrix4f()

    /** What [dev.delicate.render.drawNoBob] puts on the pose stack to cancel [bobPose]. */
    val noBobCorrection = Matrix4f()
}
