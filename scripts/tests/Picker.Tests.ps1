BeforeAll {
    . "$PSScriptRoot\..\lib\Kestrel.ps1"
    . "$PSScriptRoot\..\lib\Picker.ps1"
    # Android's folder picker on kestrel-api37 (API 37), shortened, as spike S11 recorded it: its "USE THIS FOLDER" and,
    # after it, the dialog that asks to allow access, whose "ALLOW" has the same id.
    $script:pickerDump = '<hierarchy><node text="" resource-id="com.google.android.documentsui:id/toolbar" bounds="[0,0][1080,200]" />' +
        '<node text="USE THIS FOLDER" resource-id="android:id/button1" clickable="true" bounds="[37,2211][1043,2337]" /></hierarchy>'
    $script:dialogDump = '<hierarchy><node text="Allow Kestrel to access files in KestrelEval?" resource-id="android:id/message" bounds="[80,900][1000,1100]" />' +
        '<node text="CANCEL" resource-id="android:id/button2" clickable="true" bounds="[500,1200][740,1300]" />' +
        '<node text="ALLOW" resource-id="android:id/button1" clickable="true" bounds="[760,1200][1000,1300]" /></hierarchy>'
}

Describe 'Get-PickerTap' {
    It 'finds the picker''s button by its id and label, at its centre' {
        Get-PickerTap -Dump $pickerDump -Step Use | Should -Be '540 2274'
    }

    It 'finds the dialog''s Allow by its id and label, not by the Cancel beside it' {
        Get-PickerTap -Dump $dialogDump -Step Allow | Should -Be '880 1250'
    }

    It 'never takes the picker''s button for Allow, though both have the id android:id/button1' {
        Get-PickerTap -Dump $pickerDump -Step Allow | Should -BeNullOrEmpty
    }

    It 'falls back to the label when no node has the id, in any letter case' {
        $older = '<hierarchy><node text="Use this folder" resource-id="com.android.documentsui:id/action_menu_select" clickable="true" bounds="[0,0][100,50]" /></hierarchy>'
        Get-PickerTap -Dump $older -Step Use | Should -Be '50 25'
    }

    It 'answers nothing for a screen without the step''s button, so that nothing else is tapped' {
        Get-PickerTap -Dump $dialogDump -Step Use | Should -BeNullOrEmpty
    }
}
