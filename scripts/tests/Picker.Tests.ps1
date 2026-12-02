BeforeAll {
    . "$PSScriptRoot\..\lib\Kestrel.ps1"
    . "$PSScriptRoot\..\lib\Picker.ps1"
    # Android's folder picker on API 37, shortened: its toolbar's button and, after it, the dialog that asks to allow access.
    $script:pickerDump = '<hierarchy><node text="" resource-id="com.google.android.documentsui:id/toolbar" bounds="[0,0][1080,200]" />' +
        '<node text="Use this folder" resource-id="com.google.android.documentsui:id/action_menu_select" clickable="true" bounds="[700,2200][1040,2320]" /></hierarchy>'
    $script:dialogDump = '<hierarchy><node text="Allow Kestrel to access files in KestrelEval?" resource-id="android:id/message" bounds="[80,900][1000,1100]" />' +
        '<node text="Cancel" resource-id="android:id/button2" clickable="true" bounds="[500,1200][740,1300]" />' +
        '<node text="Allow" resource-id="android:id/button1" clickable="true" bounds="[760,1200][1000,1300]" /></hierarchy>'
}

Describe 'Get-PickerTap' {
    It 'finds the picker''s button by its id, at its centre' {
        Get-PickerTap -Dump $pickerDump -Step Use | Should -Be '870 2260'
    }

    It 'finds the dialog''s Allow by its id, not by the Cancel beside it' {
        Get-PickerTap -Dump $dialogDump -Step Allow | Should -Be '880 1250'
    }

    It 'falls back to the label when the id is not there, in any letter case' {
        $older = '<hierarchy><node text="USE THIS FOLDER" resource-id="com.android.documentsui:id/button" clickable="true" bounds="[0,0][100,50]" /></hierarchy>'
        Get-PickerTap -Dump $older -Step Use | Should -Be '50 25'
    }

    It 'answers nothing for a screen without the step''s button, so that nothing else is tapped' {
        Get-PickerTap -Dump $dialogDump -Step Use | Should -BeNullOrEmpty
    }
}
