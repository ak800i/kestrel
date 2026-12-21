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

Describe 'Get-PickerPackage and Test-PickerClosed' {
    # Plan 8D, Task 10's device run: Back first goes up one folder in the picker, so a cancel knows the picker by the
    # package of its "Use this folder" and presses Back until a whole dump shows no node of that package.
    It 'know the picker by its package until a whole dump shows it gone, and take a failed dump for no proof' {
        $shown = '<hierarchy><node package="com.google.android.documentsui" text="USE THIS FOLDER" resource-id="android:id/button1" bounds="[37,2211][1043,2337]" /></hierarchy>'
        $launcher = '<hierarchy><node package="com.google.android.apps.nexuslauncher" text="" resource-id="" bounds="[0,0][1080,2400]" /></hierarchy>'

        $package = Get-PickerPackage -Dump $shown

        $package | Should -Be 'com.google.android.documentsui'
        Get-PickerPackage -Dump $launcher | Should -BeNullOrEmpty
        Test-PickerClosed -Dump $shown -Package $package | Should -BeFalse
        Test-PickerClosed -Dump $launcher -Package $package | Should -BeTrue
        Test-PickerClosed -Dump 'ERROR: could not get idle state.' -Package $package | Should -BeFalse
    }
}

# Plan 9C, Task 21: on the A71 the picker did not open at the requested folder, and "Use this folder" was pressed where it
# opened. A pick presses it only while the picker's header names the requested folder.
Describe 'Invoke-DocumentsPicker -Folder' {
    BeforeAll {
        function Show-Folder([string]$Name) {
            '<hierarchy><node package="com.google.android.documentsui" text="' + $Name + '" resource-id="com.google.android.documentsui:id/header_title" bounds="[40,300][600,380]" />' +
                '<node package="com.google.android.documentsui" text="USE THIS FOLDER" resource-id="android:id/button1" clickable="true" bounds="[37,2211][1043,2337]" /></hierarchy>'
        }
    }

    It 'knows the requested folder by the header''s exact name' {
        Test-PickerFolder -Dump (Show-Folder '0123abcd') -Folder '0123abcd' | Should -BeTrue
        Test-PickerFolder -Dump (Show-Folder 'Download') -Folder '0123abcd' | Should -BeFalse
        Test-PickerFolder -Dump (Show-Folder '0123ABCD') -Folder '0123abcd' | Should -BeFalse
        Test-PickerFolder -Dump $pickerDump -Folder '0123abcd' | Should -BeFalse
    }

    It 'presses nothing while the picker shows another folder' {
        Mock Read-PickerScreen { Show-Folder 'Download' }
        Mock Invoke-SettingsCommand {}
        Mock Start-Sleep {}

        Invoke-DocumentsPicker -Serial R58N66RVD7Z -Choice Use -Folder '0123abcd' -TimeoutSeconds 1 | Should -Be 'the picker did not show the requested folder within 1 s'

        Should -Invoke Invoke-SettingsCommand -Times 0 -Exactly
    }

    It 'presses Use and then Allow on the requested folder' {
        $script:reads = 0
        Mock Read-PickerScreen { $script:reads++; if ($script:reads -eq 1) { Show-Folder '0123abcd' } else { $dialogDump } }
        Mock Invoke-SettingsCommand {}

        Invoke-DocumentsPicker -Serial R58N66RVD7Z -Choice Use -Folder '0123abcd' | Should -Be 'used'

        Should -Invoke Invoke-SettingsCommand -Times 2 -Exactly
    }
}
