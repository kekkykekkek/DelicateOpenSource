package dev.delicate.util

import java.awt.Image
import java.awt.Toolkit
import java.awt.datatransfer.DataFlavor
import java.awt.datatransfer.Transferable
import java.awt.datatransfer.UnsupportedFlavorException
import java.awt.image.BufferedImage
import java.io.File
import javax.imageio.ImageIO

/** Puts a picture on the system clipboard. */
object ImageClipboard {
    /** Reads the image in [file] and puts it on the clipboard. Throws when either fails; never on macOS. */
    fun copy(file: File) {
        check(!System.getProperty("os.name", "").startsWith("Mac")) { "not on macOS" }
        val read = ImageIO.read(file) ?: error("not an image")
        // Drops the alpha channel, which some programs paste as black.
        val image = BufferedImage(read.width, read.height, BufferedImage.TYPE_INT_RGB)
        val graphics = image.createGraphics()
        graphics.drawImage(read, 0, 0, null)
        graphics.dispose()

        // Minecraft starts with the desktop classes off; the first use here decides it for the session.
        System.setProperty("java.awt.headless", "false")
        Toolkit.getDefaultToolkit().systemClipboard.setContents(Picture(image), null)
    }

    private class Picture(
        private val image: Image,
    ) : Transferable {
        override fun getTransferDataFlavors(): Array<DataFlavor> = arrayOf(DataFlavor.imageFlavor)

        override fun isDataFlavorSupported(flavor: DataFlavor): Boolean = flavor == DataFlavor.imageFlavor

        override fun getTransferData(flavor: DataFlavor): Any {
            if (!isDataFlavorSupported(flavor)) throw UnsupportedFlavorException(flavor)
            return image
        }
    }
}
