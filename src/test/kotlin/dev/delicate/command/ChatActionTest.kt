package dev.delicate.command

import dev.delicate.command.commands.ConfigCommand
import dev.delicate.config.GlobalSettings
import dev.delicate.config.ImportRequest
import dev.delicate.config.ImportSource
import net.minecraft.network.chat.ClickEvent
import net.minecraft.network.chat.Component
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertIs
import kotlin.test.assertTrue

class ChatActionTest {
    private fun everyPart(component: Component): List<Component> = listOf(component) + component.siblings.flatMap { everyPart(it) }

    @Test
    fun `the apply link fills the chat box with the player's prefix and never runs a command`() {
        GlobalSettings.prefix = "!"
        try {
            val line = CommandManager.line("x", ChatAction("Apply", ConfigCommand.confirmLine("7K2Q-X9MD", "3f2a9c"), "h"))
            val clicks = everyPart(line).mapNotNull { it.style.clickEvent }
            assertEquals(1, clicks.size, clicks.toString())
            val click = assertIs<ClickEvent.SuggestCommand>(clicks.single())
            assertEquals("!config import 7K2Q-X9MD confirm 3f2a9c", click.command())
            assertTrue(clicks.none { it is ClickEvent.RunCommand })
        } finally {
            GlobalSettings.prefix = "."
        }
    }

    @Test
    fun `the confirm line for a clipboard import has no argument`() {
        assertEquals(".config import confirm 3f2a9c", ConfigCommand.confirmLine(null, "3f2a9c"))
        val request = ImportRequest.of(listOf("confirm", "3f2a9c")) { false }
        assertEquals(ImportSource.Clipboard(null), request.source)
        assertTrue(request.confirm)
        assertEquals("3f2a9c", request.id)
    }
}
