package com.rootbeergroup.rootbeer.ai

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class RootyParserTest {

    private fun actionOf(
        text: String,
        requireWake: Boolean = true,
        exact: Boolean = false,
    ): RootyAction? = (RootyParser.parse(text, requireWake, exact) as? RootyCommand.Act)?.action

    @Test
    fun `wake phrase is required in hands free mode`() {
        assertEquals(RootyCommand.None, RootyParser.parse("open root", requireWake = true))
    }

    @Test
    fun `wake phrase is optional in push to talk`() {
        assertEquals(RootyAction.ROOT, actionOf("open root", requireWake = false))
    }

    @Test
    fun `hey rooty is stripped before matching`() {
        assertEquals(RootyAction.ROOT, actionOf("Hey Rooty, open root"))
        assertEquals(RootyAction.SETTINGS, actionOf("hey rooty open settings"))
    }

    @Test
    fun `longest alias wins`() {
        assertEquals(RootyAction.ROOT_APPS, actionOf("Hey Rooty, open root apps"))
        assertEquals(RootyAction.DISCONNECT_ADB, actionOf("Hey Rooty, disconnect adb"))
        assertEquals(RootyAction.CANCEL_ROOT, actionOf("Hey Rooty, stop rooting"))
        assertEquals(RootyAction.WIRELESS_SETTINGS, actionOf("Hey Rooty, wireless settings"))
    }

    @Test
    fun `punctuation and case are ignored`() {
        assertEquals(RootyAction.STATUS, actionOf("HEY ROOTY... WHAT IS THE STATUS?"))
        assertEquals(RootyAction.CHECK_UPDATES, actionOf("Hey, Rooty, check for updates!"))
    }

    @Test
    fun `freeform text becomes a question`() {
        assertEquals(
            RootyCommand.Ask("explain SELinux to me"),
            RootyParser.parse("Hey Rooty, explain SELinux to me", requireWake = true),
        )
    }

    @Test
    fun `questions about an action are not the action`() {
        assertEquals(
            RootyCommand.Ask("how do I open root?"),
            RootyParser.parse("Hey Rooty, how do I open root?", requireWake = true),
        )
        assertEquals(RootyAction.SETTINGS, actionOf("Hey Rooty, please open settings"))
        assertEquals(RootyAction.ROOT, actionOf("Hey Rooty, can you open root"))
    }

    @Test
    fun `natural phrasings reach their actions`() {
        assertEquals(RootyAction.SETTINGS, actionOf("Hey Rooty, open the settings"))
        assertEquals(RootyAction.ROOT, actionOf("Hey Rooty, go to root"))
        assertEquals(RootyAction.STATUS, actionOf("Hey Rooty, show me the status"))
        assertEquals(RootyAction.START_ROOT, actionOf("Hey Rooty, open the root flow"))
        assertEquals(RootyAction.STOP, actionOf("Hey Rooty, stop talking"))
    }

    @Test
    fun `wake phrase alone asks for help`() {
        assertEquals(RootyAction.HELP, actionOf("Hey Rooty,"))
    }

    @Test
    fun `the model guide lists every action and forbids claiming them`() {
        val guide = RootyParser.promptGuide()
        RootyAction.entries.forEach { action ->
            assertTrue(guide.contains(action.examples.first()))
        }
        assertTrue(guide.contains("cannot execute"))
    }

    @Test
    fun `typed imperatives work without the wake phrase`() {
        assertEquals(RootyAction.SETTINGS, actionOf("open settings", requireWake = false, exact = true))
        assertEquals(RootyAction.STOP, actionOf("stop", requireWake = false, exact = true))
        assertEquals(
            RootyCommand.Ask("how do I open root?"),
            RootyParser.parse("how do I open root?", requireWake = false, exact = true),
        )
    }

    @Test
    fun `typed chat does not overmatch ordinary sentences`() {
        listOf(
            "settings keep resetting after reboot",
            "status bar is black",
            "copy this into the file",
            "tools are missing",
        ).forEach { sentence ->
            assertEquals(
                RootyCommand.Ask(sentence),
                RootyParser.parse(sentence, requireWake = false, exact = true),
            )
        }
        assertEquals(
            RootyAction.SETTINGS,
            actionOf("open settings please", requireWake = false, exact = true),
        )
    }

    @Test
    fun `all 33 actions parse from their first example`() {
        assertEquals(33, RootyAction.entries.size)
        RootyAction.entries.forEach { action ->
            assertEquals(action, actionOf("Hey Rooty, ${action.examples.first()}"))
        }
    }

    @Test
    fun `v135 actions parse cleanly`() {
        assertEquals(RootyAction.MAGISK_DOCTOR, actionOf("Hey Rooty, repair magisk"))
        assertEquals(RootyAction.MAGISK_MODULES, actionOf("Hey Rooty, open magisk modules"))
        assertEquals(RootyAction.ROOT_SHELL, actionOf("Hey Rooty, open root shell"))
        assertEquals(RootyAction.POWER_CONTROLS, actionOf("Hey Rooty, open power controls"))
        assertEquals(RootyAction.RESTART_MAGISK, actionOf("Hey Rooty, restart magisk"))
        assertEquals(RootyAction.OPEN_MAGISK, actionOf("Hey Rooty, open magisk"))
        assertEquals(RootyAction.FRIDA_DOCTOR, actionOf("Hey Rooty, fix frida"))
        assertEquals(RootyAction.SYSTEM_MONITOR, actionOf("Hey Rooty, system monitor"))
    }

    @Test
    fun `status and help are spoken dynamically`() {
        assertTrue(RootyAction.STATUS.spoken.isEmpty())
        assertTrue(RootyAction.HELP.spoken.isEmpty())
        assertTrue(RootyParser.helpText().contains("33 actions"))
    }
}
