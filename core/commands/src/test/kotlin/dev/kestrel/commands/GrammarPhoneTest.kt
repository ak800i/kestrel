package dev.kestrel.commands

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class GrammarPhoneTest {
    private fun assertParses(expected: Command, vararg phrases: String) {
        for (phrase in phrases) assertEquals(phrase, expected, CommandParser.parse(phrase))
    }

    private fun assertBare(vararg phrases: String) {
        for (phrase in phrases) assertTrue(phrase, CommandParser.parse(phrase) is Command.Bare)
    }

    @Test
    fun theGlobalActionsHaveSeveralPhrasingsAndBackAndHomeAloneAreGlobalActions() {
        assertParses(PhoneCommand.Global(GlobalCommand.BACK), "Back.", "Go back.", "go back please", "Navigate back")
        assertParses(PhoneCommand.Global(GlobalCommand.HOME), "Home", "Go home.", "Go to the home screen.")
        assertParses(PhoneCommand.Global(GlobalCommand.NOTIFICATIONS), "Show notifications.", "Open the notifications.")
        assertParses(PhoneCommand.Global(GlobalCommand.QUICK_SETTINGS), "Show Quick Settings.", "Open quick settings")
        assertParses(PhoneCommand.Global(GlobalCommand.RECENT_APPS), "Show recent apps.", "Recent apps.", "Show recents")
        assertParses(PhoneCommand.Global(GlobalCommand.LOCK_SCREEN), "Lock screen.", "Lock the phone.")
        assertParses(PhoneCommand.Global(GlobalCommand.POWER_MENU), "Turn off device.", "Show the power menu.")
        assertParses(PhoneCommand.Global(GlobalCommand.SCREENSHOT), "Take a screenshot.", "Screenshot", "Take screenshot")
        assertParses(PhoneCommand.Global(GlobalCommand.ALL_APPS), "Open apps.", "Show all apps.", "Open the app drawer.")
        assertParses(PhoneCommand.PreviousApp, "Show previous app.", "Previous app.", "Go to the previous app.", "Switch apps")
        assertParses(PhoneCommand.CircleToSearch, "Circle to search.", "Start Circle to Search.")
    }

    @Test
    fun tapHomeTapsALabelAndLongerSentencesStayBare() {
        assertEquals(Command.Tap(Target.Label("home")), CommandParser.parse("tap home"))
        assertBare("I think we should go back later.", "Back to the drawing board.", "Home sweet home.")
    }

    @Test
    fun openTakesTheAppsNameWithItsCaseAndTheWorkProfile() {
        assertParses(PhoneCommand.OpenApp("Chrome", work = false), "Open Chrome.", "Launch Chrome", "open Chrome please")
        assertParses(PhoneCommand.OpenApp("the Play Store", work = false), "Open the Play Store.")
        assertParses(PhoneCommand.OpenApp("Gmail", work = true), "Open work Gmail.", "Open Gmail in the work profile.")
        assertParses(PhoneCommand.OpenApp("Gmail", work = true), "Open work Gmail in the work profile.", "Launch work Gmail from the work profile")
        assertParses(PhoneCommand.Global(GlobalCommand.ALL_APPS), "Open apps.")
        assertParses(Command.Help(HelpKind.TUTORIAL), "Open tutorial.")
    }

    @Test
    fun openNeverOpensTheSpokenPunctuationOfDictation() {
        for (phrase in listOf("open quote", "Open quote hello close quote", "open parenthesis", "open bracket one", "open double quote")) {
            assertFalse(phrase, CommandParser.parse(phrase) is PhoneCommand.OpenApp)
        }
    }

    @Test
    fun wifiAndBluetoothTurnOnAndOffAndOtherSwitchesStayScreenCommands() {
        assertParses(PhoneCommand.Radio(RadioKind.WIFI, on = true), "Turn on Wi-Fi.", "Turn the WiFi on", "Enable wifi", "Wi-Fi on.")
        assertParses(PhoneCommand.Radio(RadioKind.WIFI, on = false), "Turn off Wi‑Fi.", "Switch off the Wi-Fi", "Disable Wi Fi")
        assertParses(PhoneCommand.Radio(RadioKind.BLUETOOTH, on = true), "Turn on Bluetooth.", "Switch Bluetooth on.", "Bluetooth on")
        assertParses(PhoneCommand.Radio(RadioKind.BLUETOOTH, on = false), "Turn off Bluetooth.", "Turn Bluetooth off", "disable bluetooth")
        assertParses(PhoneCommand.Radio(RadioKind.WIFI, on = true), "Turn on Wi-Fi please.", "turn on wifi now")
        assertParses(PhoneCommand.Radio(RadioKind.BLUETOOTH, on = false), "Turn off Bluetooth now.", "Turn off blue tooth.")
        assertParses(Command.Switch(Target.Label("the flashlight"), on = true), "Turn on the flashlight.")
        assertParses(Command.Switch(null, on = false), "Switch off.")
        // "Turn off" alone is Kestrel's own verb, whose name the recogniser may lose; it is no command.
        assertBare("Turn off.")
        assertParses(Command.Check(Target.Label("Wi-Fi"), on = true), "check Wi-Fi")
    }

    @Test
    fun theVolumeNeedsTheWordVolumeAndAtMostOneStream() {
        assertParses(PhoneCommand.Volume(null, LevelTarget.Step(up = true)), "Volume up.", "Turn the volume up.", "Turn up the volume", "Increase the volume.")
        assertParses(PhoneCommand.Volume(null, LevelTarget.Step(up = false)), "Volume down", "Lower the volume.", "turn the volume down a bit")
        assertParses(PhoneCommand.Volume(StreamKind.MEDIA, LevelTarget.Step(up = true)), "Turn up the media volume.", "Music volume up.")
        assertParses(PhoneCommand.Volume(StreamKind.ALARM, LevelTarget.Step(up = false)), "Turn the alarm volume down.", "Decrease the alarm volume")
        assertParses(PhoneCommand.Volume(StreamKind.RING, LevelTarget.Step(up = true)), "Ring volume up.", "Increase the ringer volume.")
        assertParses(PhoneCommand.Volume(StreamKind.CALL, LevelTarget.Step(up = false)), "Call volume down.", "Turn down the phone volume.")
        assertParses(PhoneCommand.Volume(StreamKind.NOTIFICATION, LevelTarget.Step(up = true)), "Notification volume up.")
        // A polite word at the end, as the radio and "open" rules take it.
        assertParses(PhoneCommand.Volume(null, LevelTarget.Step(up = true)), "Volume up please.", "Turn the volume up now.", "Increase the volume, please.")
        assertParses(PhoneCommand.Volume(null, LevelTarget.Step(up = false)), "Lower the volume now.", "Decrease the volume please")
        assertParses(PhoneCommand.Volume(StreamKind.ALARM, LevelTarget.Step(up = false)), "Turn the alarm volume down, please.")
        assertBare("Volume.", "Turn up the volume and the lights.", "The volume is too high.", "volume up down", "media alarm volume up")
        assertParses(Command.Slider(increase = true, target = null), "Increase.")
        // The recogniser may write "up" as "app", which counts only right after "volume".
        assertParses(PhoneCommand.Volume(StreamKind.CALL, LevelTarget.Step(up = true)), "Phone volume app", "Phone volume app.")
        assertParses(PhoneCommand.Volume(null, LevelTarget.Step(up = true)), "Turn the volume app please.")
        assertBare("Turn app the volume.", "App volume.", "Volume app down.", "Volume of the app.")
    }

    @Test
    fun aVolumeGoesToItsHighestAndItsLowest() {
        assertParses(
            PhoneCommand.Volume(null, LevelTarget.HIGHEST),
            "Volume max.", "Max volume.", "Maximum volume", "Full volume.", "Volume to the max.", "Turn the volume all the way up.",
            "Turn the volume up all the way", "Turn the volume up to the maximum.", "Set the volume to max, please.", "Put the volume on full.",
        )
        assertParses(PhoneCommand.Volume(StreamKind.MEDIA, LevelTarget.HIGHEST), "Media volume max.", "Max media volume")
        assertParses(PhoneCommand.Volume(StreamKind.ALARM, LevelTarget.HIGHEST), "Turn the alarm volume all the way up.")
        assertParses(
            PhoneCommand.Volume(null, LevelTarget.LOWEST),
            "Volume min.", "Minimum volume.", "Volume all the way down.", "Turn the volume down to the minimum.", "Lowest volume",
        )
        assertParses(PhoneCommand.Volume(StreamKind.RING, LevelTarget.LOWEST), "Ringer volume to the minimum.")
        // What the recogniser may write for "volume max", which counts only right after "volume". "Mix" may also be "min".
        assertParses(PhoneCommand.Volume(null, LevelTarget.HIGHEST), "Volume Max", "Volume maxed.", "Volume macs.")
        assertBare("Volume mix.", "Macs volume.", "Maxed volume.", "Volume of the Macs.")
        assertBare(
            "The volume is at the maximum.", "The volume is maxed.", "Volume all the way.", "Volume max min.", "Turn the volume down to the max.",
            "Turn the volume up to the minimum.", "Volume max a bit.", "Set the volume.", "Set up the volume.", "Volume to the.",
        )
    }

    @Test
    fun aVolumeGoesToALevelWhoseBareNumberIsAPercentage() {
        fun level(percent: Int, stream: StreamKind? = null) = PhoneCommand.Volume(stream, LevelTarget.Level(percent))
        assertParses(
            level(50),
            "Volume 50 percent.", "Set the volume to 50%.", "Volume at half.", "Half volume", "Volume fifty per cent", "Volume 50.",
            "Turn the volume up to 50 percent.", "Lower the volume to 50.", "Turn the volume halfway up.",
        )
        assertParses(level(7, StreamKind.ALARM), "Set the alarm volume to 7.", "Alarm volume seven percent", "Set the volume of the alarm to 7%")
        assertParses(level(25), "Volume twenty five percent now.")
        assertParses(LevelTarget.HIGHEST.let { PhoneCommand.Volume(null, it) }, "Volume 100 percent.", "Volume a hundred percent.", "Volume one hundred")
        assertParses(LevelTarget.LOWEST.let { PhoneCommand.Volume(null, it) }, "Volume zero.", "Volume 0%")
        assertParses(level(150), "Volume 150 percent.")
        // A number that belongs to other words is no level.
        assertBare(
            "Turn the volume down by half.", "Volume by 20 percent.", "Volume 7.5", "Volume 20 30", "Volume number 5.", "Volume percent.", "The volume is 50 percent.", "Volume 3 of the book.",
            "The volume of work is up 50 percent.", "Volume to", "Volume 50 a bit.",
        )
    }

    @Test
    fun aVolumeChangesByAnAmount() {
        fun change(up: Boolean, percent: Int, stream: StreamKind? = null) = PhoneCommand.Volume(stream, LevelTarget.Change(up, percent))
        assertParses(change(true, 10), "Volume up 10 percent.", "Volume up by 10%.", "Turn up the volume by ten percent please", "Volume 10 percent louder")
        assertParses(change(false, 20), "Turn the volume down by 20 percent.", "Lower the volume 20 percent.", "Volume down 20")
        assertParses(change(true, 30, StreamKind.MEDIA), "Media volume up 30 percent.")
        assertParses(change(false, 100), "Volume down 100 percent.")
        // "To" names a place, not an amount.
        assertParses(PhoneCommand.Volume(null, LevelTarget.Level(30)), "Turn the volume down to 30 percent.")
        assertBare("Volume up 0 percent.", "Volume up by.", "Turn the volume all the way up 10 percent.", "Volume up by to 10.", "Volume up down 10 percent.")
    }

    @Test
    fun theBrightnessGoesUpAndDownAndToALevel() {
        fun to(percent: Int) = PhoneCommand.Brightness(LevelTarget.Level(percent))
        fun by(up: Boolean, percent: Int = 20) = PhoneCommand.Brightness(LevelTarget.Change(up, percent))
        assertParses(to(100), "Brightness max.", "Maximum brightness", "Full brightness.", "Turn the brightness all the way up.", "Screen brightness to the max")
        assertParses(to(0), "Brightness min.", "Brightness to the minimum, please.", "Lowest brightness")
        assertParses(to(50), "Brightness 50 percent.", "Set the brightness to 50%.", "Brightness at half", "Turn the brightness down to 50")
        assertParses(by(up = true), "Brightness up.", "Turn up the brightness.", "Increase the brightness a bit", "Brighten the screen.", "Make the screen brighter.")
        assertParses(by(up = false), "Brightness down.", "Lower the screen brightness", "Dim the screen.", "Make the screen darker", "Dim the display please")
        assertParses(by(up = true, percent = 10), "Brightness up 10 percent.", "Increase the brightness by 10 percent")
        assertParses(to(150), "Brightness 150 percent.")
        assertBare(
            "Brightness.", "Brightness level", "The brightness is too low.", "Set the brightness", "Brightness up down", "Media brightness up",
            "Volume brightness up", "Dim the lights.", "Brightness app",
        )
        assertParses(Command.Switch(Target.Label("adaptive brightness"), on = false), "Turn off adaptive brightness.")
    }

    @Test
    fun soundAndVolumeOffMuteAndOnUnmutes() {
        assertParses(
            PhoneCommand.Mute(null, on = true),
            "Volume off.", "Sound off.", "Turn off the sound.", "Turn the volume off, please.", "Switch the sound off",
        )
        assertParses(PhoneCommand.Mute(null, on = false), "Volume on.", "Sound on", "Turn the sound on.", "Turn on the volume now")
        assertParses(PhoneCommand.Mute(StreamKind.MEDIA, on = true), "Media volume off.")
        assertParses(PhoneCommand.Mute(StreamKind.RING, on = true), "Turn off the ringer volume.", "Phone sound off")
        assertParses(PhoneCommand.Mute(StreamKind.NOTIFICATION, on = true), "Turn off notification sounds.")
        assertParses(PhoneCommand.Volume(null, LevelTarget.HIGHEST), "Volume on max.")
        assertBare("The sound is off.", "Sound of music.", "Sound off the alarm.", "Volume on off.")
        assertParses(Command.Switch(Target.Label("Sound effects"), on = false), "Turn off Sound effects.")
        assertParses(Command.Switch(Target.Label("the ringer"), on = false), "Turn off the ringer.")
    }

    @Test
    fun muteSilenceAndMediaKeys() {
        assertParses(PhoneCommand.Mute(null, on = true), "Mute.", "Mute the sound.")
        assertParses(PhoneCommand.Mute(null, on = false), "Unmute.", "Un-mute.")
        assertParses(PhoneCommand.Mute(StreamKind.RING, on = true), "Mute the ringer.", "Mute the ringtone")
        assertParses(PhoneCommand.Mute(StreamKind.RING, on = false), "Unmute the ringer.", "Turn off vibrate.", "Vibrate off.")
        assertParses(PhoneCommand.Mute(StreamKind.RING, on = true), "Mute the phone.")
        assertParses(PhoneCommand.Mute(StreamKind.ALARM, on = true), "Mute the alarm.", "Mute the alarm volume.")
        assertParses(PhoneCommand.Mute(StreamKind.MEDIA, on = true), "Mute the music.")
        assertParses(PhoneCommand.Mute(null, on = true), "Mute please.", "Mute the sound now.", "Please mute please.")
        assertParses(PhoneCommand.Mute(StreamKind.RING, on = false), "Unmute the ringer, please.")
        assertParses(PhoneCommand.Silence, "Silence.", "Vibrate.", "Silent mode.", "Silence the phone.", "Turn on vibrate.")
        assertParses(PhoneCommand.Media(play = true), "Media play.", "Play media.", "Play the music.")
        assertParses(PhoneCommand.Media(play = false), "Media pause.", "Pause the music.", "Pause media.")
        assertBare("Play.", "Pause.", "Mute the TV.", "Play the next song for me.")
    }

    @Test
    fun magnificationZoomsPansAndStops() {
        assertParses(PhoneCommand.Magnify(MagnifyAction.IN), "Start magnification.", "Start zooming.", "Magnify.", "Zoom in.", "Enhance.")
        assertParses(PhoneCommand.Magnify(MagnifyAction.IN_FULLY), "Zoom in all the way.", "Zoom all the way in", "Maximum zoom.", "Zoom max.")
        assertParses(PhoneCommand.Magnify(MagnifyAction.OUT), "Zoom out.")
        assertParses(PhoneCommand.Magnify(MagnifyAction.STOP), "Stop magnification.", "Stop zooming.", "Cancel zooming.")
        assertParses(PhoneCommand.Magnify(MagnifyAction.STOP), "Zoom out all the way.", "Zoom all the way out")
        assertParses(PhoneCommand.Pan(Direction.LEFT), "Pan left.", "Move left.", "Go left.")
        assertParses(PhoneCommand.Pan(Direction.UP), "Pan up.", "Move up")
        assertParses(Command.Scroll(Direction.DOWN, null), "Scroll down.")
    }

    @Test
    fun callTakesANumberOrANameWithAKind() {
        assertParses(
            PhoneCommand.Call(CallTarget.Number("0641234567")),
            "Call 064 123 4567.", "Dial 064-123-4567", "call zero six four one two three four five six seven",
        )
        assertParses(
            PhoneCommand.Call(CallTarget.Number("+381641234567")),
            "Call +381 64 123 4567.", "call plus three eight one six four one two three four five six seven",
        )
        assertParses(PhoneCommand.Call(CallTarget.Number("*123#")), "Dial star one two three hash.")
        assertParses(PhoneCommand.Call(CallTarget.Number("*#06#")), "Dial *#06#.")
        assertParses(PhoneCommand.Call(CallTarget.Number("112")), "Call 112.")
        assertParses(PhoneCommand.Call(CallTarget.Name("Ana Petrović", null)), "Call Ana Petrović.")
        assertParses(PhoneCommand.Call(CallTarget.Name("Mom", null)), "Call Mom.", "Call Mom now.", "Call Mom please")
        assertParses(PhoneCommand.Call(CallTarget.Number("0641234567")), "Call 064 123 4567 now.")
        assertParses(PhoneCommand.Call(CallTarget.Name("Ana", "mobile")), "Call Ana mobile.", "Call Ana on mobile.", "Call Ana's mobile number.")
        assertParses(PhoneCommand.Call(CallTarget.Name("Ana", "work")), "call Ana's work number", "Dial Ana at work.")
        assertParses(PhoneCommand.Call(CallTarget.Name("Ana", "gym")), "Call Ana's gym number.")
        assertParses(PhoneCommand.Call(CallTarget.Name("Ana", null)), "Call Ana's number.")
        assertParses(PhoneCommand.Call(CallTarget.Name("home", null)), "Call home.")
        assertParses(PhoneCommand.Volume(StreamKind.CALL, LevelTarget.Step(up = true)), "Call volume up.")
        assertBare("Call.", "I'll call you later, okay?", "Call please.", "Dial now.")
    }

    @Test
    fun copyThisPhoneNumber() {
        assertParses(PhoneCommand.CopyPhoneNumber, "Copy this phone number.", "Copy the phone number.", "Copy the number.")
    }
}
