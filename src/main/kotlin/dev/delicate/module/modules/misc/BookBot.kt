package dev.delicate.module.modules.misc

import dev.delicate.command.CommandManager
import dev.delicate.event.events.TickEvent
import dev.delicate.module.Category
import dev.delicate.module.Module
import dev.delicate.module.setting.visibleWhen
import net.fabricmc.loader.api.FabricLoader
import net.minecraft.client.player.LocalPlayer
import net.minecraft.core.component.DataComponents
import net.minecraft.network.chat.Style
import net.minecraft.network.protocol.game.ServerboundEditBookPacket
import net.minecraft.world.item.Items
import java.io.File
import java.util.Optional

/** Writes a text file into book and quills, page by page, and can sign each one. */
class BookBot :
    Module(
        name = "BookBot",
        description = "Writes a text file from config/delicate/books into your blank book and quills, and signs them",
        category = Category.MISC,
    ) {
    private val fileName = text("File", "Text file in config/delicate/books to write", "book.txt", 64)
    private val delay = int("Delay", "Ticks between books; under 5 risks writing over a book the server has not confirmed yet", 20, 5, 200)
    private val sign = bool("Sign", "Sign each book once written", true)
    private val title = text("Title", "Title for signed books", "Delicate", TITLE_LENGTH).visibleWhen { sign.value }
    private val number = bool("Number", "Add the book's number to the title", true).visibleWhen { sign.value }

    /** The file's pages still to write, and how many books so far. */
    private var pages: ArrayDeque<String> = ArrayDeque()
    private var written = 0
    private var wait = 0

    override fun onEnable() {
        written = 0
        wait = 0
        pages = load() ?: run {
            disable()
            return
        }
        onEvent<TickEvent> {
            val player = mc.player ?: return@onEvent
            if (--wait > 0) return@onEvent
            wait = delay.value
            writeNext(player)
        }
    }

    /** The file, wrapped to the book's width and cut into pages. */
    private fun load(): ArrayDeque<String>? {
        val folder = FabricLoader.getInstance().configDir.resolve("delicate").resolve("books").toFile().apply { mkdirs() }
        val file = File(folder, fileName.value)
        if (!file.isFile) {
            CommandManager.chat("§cBookBot: put a text file at §f${file.path}")
            return null
        }
        val splitter = mc.font.splitter
        val lines = splitter.splitLines(file.readText().replace("\r", ""), PAGE_WIDTH, Style.EMPTY).map { it.getString(Int.MAX_VALUE) }
        val out = ArrayDeque<String>()
        for (chunk in lines.chunked(LINES_PER_PAGE)) out.addLast(chunk.joinToString("\n").take(PAGE_LENGTH))
        if (out.isEmpty()) {
            CommandManager.chat("§cBookBot: ${file.name} is empty")
            return null
        }
        return out
    }

    private fun writeNext(player: LocalPlayer) {
        if (pages.isEmpty()) return finish("the whole file is written")
        val slot =
            (0..HOTBAR_END).firstOrNull {
                val stack = player.inventory.getItem(it)
                stack.`is`(Items.WRITABLE_BOOK) && stack.get(DataComponents.WRITABLE_BOOK_CONTENT)?.pages()?.isEmpty() != false
            } ?: return finish("no blank book and quill in the hotbar")

        val book = ArrayList<String>(BOOK_PAGES)
        while (book.size < BOOK_PAGES && pages.isNotEmpty()) book.add(pages.removeFirst())
        written++
        val bookTitle =
            if (sign.value) {
                val base = if (number.value) "${title.value} #$written" else title.value
                Optional.of(base.take(TITLE_LENGTH))
            } else {
                Optional.empty()
            }
        player.connection.send(ServerboundEditBookPacket(slot, book, bookTitle))
    }

    private fun finish(why: String) {
        CommandManager.chat("§dBookBot §7$why; $written book${if (written == 1) "" else "s"} written")
        disable()
    }

    private companion object {
        /** A book page's text area: 114 pixels wide, 14 lines. */
        const val PAGE_WIDTH = 114
        const val LINES_PER_PAGE = 14
        const val PAGE_LENGTH = 1024
        const val BOOK_PAGES = 100
        const val TITLE_LENGTH = 32
        const val HOTBAR_END = 8
    }
}
