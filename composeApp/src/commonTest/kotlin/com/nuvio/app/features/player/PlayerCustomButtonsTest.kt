package com.nuvio.app.features.player

import kotlin.test.Test
import kotlin.test.assertEquals

class PlayerCustomButtonsTest {
    @Test
    fun customButtonSettingsRoundTripScriptsShortcutsAndOrientationPositions() {
        val buttons = listOf(
            MpvCustomButton(
                id = "intro-skip",
                title = "Skip intro",
                script = "mp.commandv('seek', 90, 'relative')",
                longPressScript = "mp.commandv('set', 'pause', 'yes')",
                startupScript = "mp.msg.info('ready')",
                language = MpvCustomButtonLanguage.JavaScript,
                portraitSide = MpvCustomButtonSide.Left,
                landscapeSide = MpvCustomButtonSide.Right,
                shortcutKeyCode = 42L,
            ),
        )

        assertEquals(buttons, MpvCustomButtonCodec.decode(MpvCustomButtonCodec.encode(buttons)))
    }

    @Test
    fun blankSettingsDecodeToNoButtons() {
        assertEquals(emptyList(), MpvCustomButtonCodec.decode(""))
    }
}
