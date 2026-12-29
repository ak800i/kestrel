package dev.kestrel.commands

/** The phone commands of the command list. Every example must parse to a command (`CommandHelpTest`). */
internal object HelpPhone {
    val groups: List<HelpGroup> = listOf(
        HelpGroup(
            "Apps and the system",
            listOf(
                "go back", "go home", "show notifications", "show quick settings", "show recent apps", "show previous app",
                "lock screen", "turn off device", "take a screenshot", "open apps", "circle to search",
            ),
        ),
        HelpGroup("Open apps", listOf("open Chrome", "open work Gmail", "open Gmail in the work profile")),
        HelpGroup("Wi-Fi and Bluetooth", listOf("turn on Wi-Fi", "turn off Bluetooth")),
        HelpGroup(
            "Volume and media",
            listOf(
                "volume up", "turn down the alarm volume", "volume max", "volume min", "set the volume to 50 percent",
                "volume up 10 percent", "mute", "unmute the ringer", "sound off", "silence", "media play", "media pause",
            ),
        ),
        HelpGroup("Brightness", listOf("brightness max", "brightness up", "dim the screen", "set the brightness to 50 percent")),
        HelpGroup("Magnification", listOf("zoom in", "zoom in all the way", "pan left", "scroll down", "zoom out", "stop magnification")),
        HelpGroup("Calls", listOf("call Ana", "call Ana mobile", "call 064 123 4567", "copy this phone number")),
    )
}
