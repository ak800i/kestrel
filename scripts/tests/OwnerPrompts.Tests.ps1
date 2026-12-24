using namespace System.Management.Automation.Language

Describe 'The A71 prompts that reach the run log' {
    BeforeAll {
        # Allow complete expressions, not just the variable names inside arbitrary code.
        function Test-ItemText($Expression, [string[]]$Allowed) {
            if ($Expression -is [StringConstantExpressionAst]) { return $true }
            if ($Expression -is [VariableExpressionAst]) { return $Expression.Extent.Text -in $Allowed }
            if ($Expression -isnot [ExpandableStringExpressionAst]) { return $false }
            foreach ($part in $Expression.NestedExpressions) {
                if ($part.Extent.Text -notin $Allowed) { return $false }
            }
            $true
        }

        function Test-ItemAssignment($Value, [string[]]$Allowed) {
            if ($Value -is [IfStatementAst]) {
                foreach ($body in @($Value.Clauses.Item2) + $Value.ElseClause) {
                    if ($body.Statements.Count -ne 1 -or !(Test-ItemAssignment $body.Statements[0] $Allowed)) { return $false }
                }
                return $true
            }
            if ($Value -is [PipelineAst] -and $Value.PipelineElements.Count -eq 1) { $Value = $Value.PipelineElements[0] }
            $Value -is [CommandExpressionAst] -and (Test-ItemText $Value.Expression $Allowed)
        }

        # The logged answer: one of the fixed answers, or the dry run's, which its parameter's ValidateSet limits to them.
        function Test-ChoiceAssignment($Value, $Function) {
            if ($Value -is [IfStatementAst]) {
                foreach ($body in @($Value.Clauses.Item2) + $Value.ElseClause) {
                    if (!$body -or $body.Statements.Count -ne 1 -or !(Test-ChoiceAssignment $body.Statements[0] $Function)) { return $false }
                }
                return $true
            }
            if ($Value -is [PipelineAst] -and $Value.PipelineElements.Count -eq 1) { $Value = $Value.PipelineElements[0] }
            if ($Value -isnot [CommandExpressionAst]) { return $false }
            $expression = $Value.Expression
            if ($expression -is [StringConstantExpressionAst]) { return $expression.Value -in 'no answer', 'go', 'skip', 'quit' }
            if ($expression.Extent.Text -ne '$DryRunAnswer.ToLowerInvariant()') { return $false }
            $parameter = @($Function.Parameters) + @($Function.Body.ParamBlock.Parameters) |
                Where-Object { $_ -and $_.Name.VariablePath.UserPath -eq 'DryRunAnswer' }
            $sets = @($parameter.Attributes | Where-Object { $_ -is [AttributeAst] -and $_.TypeName.FullName -eq 'ValidateSet' })
            if ($sets.Count -ne 1 -or $sets[0].NamedArguments.Count) { return $false }
            $values = @($sets[0].PositionalArguments)
            if ($values.Count -eq 0 -or ($values | Where-Object { $_ -isnot [StringConstantExpressionAst] -or $_.Value -notin 'go', 'skip', 'quit' })) {
                return $false
            }
            # PowerShell never checks a parameter's default against its ValidateSet, so the default must be a fixed answer too.
            $default = $parameter.DefaultValue
            !$default -or ($default -is [StringConstantExpressionAst] -and $default.Value -in 'go', 'skip', 'quit')
        }

        # The variables that an assignment's target or a foreach sets, without their scope: also typed, parenthesized and
        # several targets, and the variable whose element or member a target sets. '?' is a target that names no variable.
        function Get-AssignedName($Target) {
            if ($Target -is [AttributedExpressionAst]) { return Get-AssignedName $Target.Child }
            if ($Target -is [ParenExpressionAst]) { return Get-AssignedName $Target.Pipeline }
            if ($Target -is [PipelineAst]) { return $Target.PipelineElements | ForEach-Object { Get-AssignedName $_ } }
            if ($Target -is [CommandExpressionAst]) { return Get-AssignedName $Target.Expression }
            if ($Target -is [ArrayLiteralAst]) { return $Target.Elements | ForEach-Object { Get-AssignedName $_ } }
            if ($Target -is [MemberExpressionAst]) { return Get-AssignedName $Target.Expression }
            if ($Target -is [IndexExpressionAst]) { return Get-AssignedName $Target.Target }
            if ($Target -is [VariableExpressionAst]) { return '$' + ($Target.VariablePath.UserPath -replace '^(?i)(local|script|global|private|variable):', '') }
            '?'
        }

        # The reviewed sources of the protected variables, by file, function ('' for the script's own scope) and variable.
        $script:ProtectedSources = @{
            'a71-agent.ps1/Invoke-FingerCheck/$prompt' = { param($Value) Test-ItemAssignment $Value '$preview' }
            'a71-agent.ps1/Invoke-FingerCheck/$preview' = { param($Value) $Value.Extent.Text -eq 'Get-RealTouchPreview -Target $target -Seconds $seconds -Device ''the A71''' }
            'a71-agent.ps1/Invoke-OwnerStep2/$prompt' = { param($Value) Test-ItemAssignment $Value '$name' }
            'a71-agent.ps1/Invoke-OwnerStep2/$name' = { param($Value) $Value.Extent.Text -eq 'Get-DeviceName $device' }
            'a71-agent.ps1//$CompareModel' = { $false }
            'a71-agent.ps1//$compareRefused' = { param($Value) Test-ItemAssignment $Value '$CompareModel' }
            'lib/Session.ps1/Request-OwnerItemAnswer/$mode' = { param($Value) Test-ItemAssignment $Value @() }
            'lib/Session.ps1/Request-OwnerItemAnswer/$choice' = { param($Value, $Function) Test-ChoiceAssignment $Value $Function }
            'lib/Session.ps1/Request-OwnerItemAnswer/$Prompt' = { $false }
        }

        # The prompt wrapper's approved shape: only these commands and method calls, so that nothing but its assignments
        # sets the logged answer.
        $script:WrapperCommands = 'Write-OwnerItemLine', 'Invoke-Beep', 'Read-OwnerAnswer'
        $script:WrapperCalls = '$DryRunAnswer.ToLowerInvariant()', '$answer.Trim()', '$answer.Trim().ToLowerInvariant()'
        $script:VariableCmdlets = 'Set-Variable', 'New-Variable', 'Clear-Variable', 'Remove-Variable', 'Invoke-Expression'
        $script:ItemCmdlets = 'Set-Item', 'New-Item', 'Clear-Item', 'Remove-Item', 'Rename-Item', 'Copy-Item', 'Move-Item',
            'Set-Content', 'Add-Content', 'Clear-Content', 'Set-ItemProperty', 'New-ItemProperty'
        $script:VariableParameters = '^(?i)(OutVariable|ov|PipelineVariable|pv|ErrorVariable|ev|WarningVariable|wv|InformationVariable|iv)$'

        # A command's name as PowerShell runs it: an alias resolved to its command, also a quoted name after &, and a
        # module-qualified name, such as Microsoft.PowerShell.Utility\Set-Variable, resolved to the command that it names.
        function Resolve-CommandName([string]$Name) {
            if ($Name -match '^[A-Za-z0-9_.-]+\\(?<command>[^\\]+)$') { return Resolve-CommandName $Matches.command }
            $alias = Get-Alias -Name $Name -ErrorAction Ignore
            if ($alias) { return $alias.ResolvedCommandName }
            $Name
        }

        # Why [Command] may set a variable without an assignment, or nothing: a variable cmdlet, the variable provider or a
        # common parameter that stores its output.
        function Get-VariableWrite($Command) {
            $name = $Command.GetCommandName()
            $resolved = if ($name) { Resolve-CommandName $name }
            if ($resolved -in $script:VariableCmdlets) { return "variable-writing command $name" }
            if ($resolved -in $script:ItemCmdlets -and ($Command.CommandElements | Where-Object { $_.Extent.Text -match '(?i)variable:' })) {
                return "variable-writing command $name"
            }
            if ($Command.CommandElements | Where-Object { $_ -is [CommandParameterAst] -and $_.ParameterName -match $script:VariableParameters }) {
                return "variable-writing parameter in $($Command.Extent.Text)"
            }
        }

        function Find-UnsafeItemText($Tree, [string]$File) {
            if ($File -eq 'a71-agent.ps1') {
                $model = $Tree.ParamBlock.Parameters | Where-Object { $_.Name.VariablePath.UserPath -eq 'CompareModel' }
                if ('ValidatePattern' -notin $model.Attributes.TypeName.FullName) {
                    "$File needs a validated CompareModel parameter"
                }
            }
            $protectedScopes = @($script:ProtectedSources.Keys | ForEach-Object { $_.Substring(0, $_.LastIndexOf('/')) } | Select-Object -Unique)
            $hasProtected = @($protectedScopes | Where-Object { $_.StartsWith("$File/") }).Count -gt 0
            $nodes = $Tree.FindAll({
                param($Node)
                $Node -is [AssignmentStatementAst] -or $Node -is [ForEachStatementAst] -or ($Node -is [FunctionDefinitionAst] -and $Node.Name -eq 'Get-RealTouchPreview') -or
                    $Node -is [CommandAst] -or $Node -is [InvokeMemberExpressionAst]
            }, $true)
            foreach ($node in $nodes) {
                $parent = $node.Parent
                while ($parent -and $parent -isnot [FunctionDefinitionAst]) { $parent = $parent.Parent }
                $scope = "$File/$($parent.Name)"
                $where = "${File}:$($node.Extent.StartLineNumber)"
                $wrapper = $scope -eq 'lib/Session.ps1/Request-OwnerItemAnswer'
                if ($node -is [InvokeMemberExpressionAst]) {
                    if ($wrapper -and $node.Extent.Text -notin $script:WrapperCalls) { "$where unapproved call in the prompt wrapper" }
                    continue
                }
                if ($node -is [CommandAst]) {
                    if ($hasProtected) { Get-VariableWrite $node | ForEach-Object { "$where $_" } }
                    if ($wrapper -and $node.GetCommandName() -notin $script:WrapperCommands) { "$where unapproved command in the prompt wrapper" }
                    if (!($node.GetCommandName() -in 'Request-OwnerItem', 'Request-OwnerItemAnswer', 'Write-OwnerItemLine' -or
                        $node.CommandElements[0].Extent.Text -eq '$Mirror')) { continue }
                }
                if ($node -is [FunctionDefinitionAst]) {
                    $statements = $node.Body.EndBlock.Statements
                    if ($statements.Count -ne 2 -or $statements[0] -isnot [AssignmentStatementAst] -or
                        !(Test-ItemAssignment $statements[0].Right @()) -or
                        !(Test-ItemAssignment $statements[1] @('$Device', '$Seconds', '$what'))) {
                        "$where unapproved touch preview"
                    }
                    continue
                }
                if ($node -is [AssignmentStatementAst] -or $node -is [ForEachStatementAst]) {
                    $targets = @(if ($node -is [ForEachStatementAst]) { Get-AssignedName $node.Variable } else { Get-AssignedName $node.Left })
                    # A foreach variable, one of several targets or a compound assignment takes no value that one right side gives.
                    $value = if ($node -is [AssignmentStatementAst] -and $targets.Count -eq 1 -and $node.Operator -eq 'Equals') { $node.Right }
                    foreach ($target in $targets) {
                        if ($parent.Name -eq 'Request-OwnerItem' -and $target -eq '$Prompt') {
                            "$where wrapper changes the reviewed prompt"
                        }
                        if ($target -eq '?' -and $scope -in $protectedScopes) {
                            "$where unapproved target $($node.Extent.Text)"
                            continue
                        }
                        $rule = $script:ProtectedSources["$scope/$target"]
                        if ($rule -and !(& $rule $value $parent)) { "$where unapproved source for $target" }
                    }
                    continue
                }
                $argsGiven = @($node.CommandElements | Select-Object -Skip 1)
                if ($node.GetCommandName() -eq 'Request-OwnerItem' -and $argsGiven.Count -gt 2 -and
                    !($argsGiven | Where-Object { $_ -is [CommandParameterAst] })) {
                    "$where extra positional arguments truncate the prompt"
                }
                $allowed = @()
                if ($node.CommandElements[0].Extent.Text -eq '$Mirror') {
                    if ($scope -eq 'lib/RealTouch.ps1/Invoke-RealTouch') {
                        $allowed = '$($armed.Big)', '${Seconds}', '$($armed.Small)', '$($shown.Big)', '$($shown.Small)'
                    }
                } elseif ($node.GetCommandName() -eq 'Write-OwnerItemLine') {
                    if ($scope -eq 'lib/Session.ps1/Request-OwnerItemAnswer') { $allowed = '$mode', '$Prompt', '$choice' }
                    if ($scope -eq 'lib/RealTouch.ps1/Invoke-RealTouch') { $allowed = '$Line' }
                } else {
                    if ($scope -in 'a71-agent.ps1/Invoke-FingerCheck', 'a71-agent.ps1/Invoke-OwnerStep2') { $allowed = @('$prompt') }
                    if ($scope -eq 'a71-agent.ps1/Invoke-OwnerStep2') { $allowed += '$compareRefused' }
                    if ($scope -in 'a71-agent.ps1/Request-OwnerItem', 'a71-session.ps1/Request-OwnerItem',
                        'a71-commands.ps1/Request-OwnerItem', 'a71-providers.ps1/Request-OwnerItem') { $allowed = '$Prompt' }
                }
                # Only the first positional argument or an explicit -Prompt is supported. Reject ambiguous binding.
                $named = @($argsGiven | Where-Object { $_ -is [CommandParameterAst] -and $_.ParameterName -eq 'Prompt' })
                $text = $argsGiven[0]
                if ($named.Count -eq 1) {
                    $text = $named[0].Argument
                    if (!$text) { $text = $argsGiven[[array]::IndexOf($argsGiven, $named[0]) + 1] }
                }
                if ($named.Count -gt 1 -or ($argsGiven | Where-Object { $_ -is [VariableExpressionAst] -and $_.Splatted }) -or
                    !(Test-ItemText $text $allowed)) { "$where unapproved prompt argument" }
            }
        }
    }

    It 'allows only reviewed script values in every item and touch mirror' {
        $root = (Resolve-Path "$PSScriptRoot\..").Path
        $problems = foreach ($file in Get-ChildItem -LiteralPath $root -Recurse -Filter *.ps1) {
            $name = $file.FullName.Substring($root.Length + 1).Replace('\', '/')
            $tree = [Parser]::ParseFile($file.FullName, [ref]$null, [ref]$null)
            Find-UnsafeItemText $tree $name
        }
        $problems | Should -BeNullOrEmpty
    }

    It 'refuses a logged answer that takes the owner''s typed text' {
        $source = (Get-Content -Raw -LiteralPath "$PSScriptRoot\..\lib\Session.ps1").Replace(
            "`$choice = if (`$typed -eq 'q')", "`$choice = `$answer`n            `$unused = if (`$typed -eq 'q')")
        $tree = [Parser]::ParseInput($source, [ref]$null, [ref]$null)
        Find-UnsafeItemText $tree 'lib/Session.ps1' | Should -Match 'unapproved source for \$choice'
    }

    It 'refuses a dry-run answer that its parameter does not limit to the fixed answers' {
        $source = (Get-Content -Raw -LiteralPath "$PSScriptRoot\..\lib\Session.ps1").Replace(
            "[ValidateSet('go', 'skip', 'quit')][string]`$DryRunAnswer", "[string]`$DryRunAnswer")
        $tree = [Parser]::ParseInput($source, [ref]$null, [ref]$null)
        Find-UnsafeItemText $tree 'lib/Session.ps1' | Should -Match 'unapproved source for \$choice'
    }

    # PowerShell checks a ValidateSet against the arguments that a caller gives, never against the parameter's default.
    It 'refuses a dry-run answer whose default is not one of the fixed answers' {
        $source = (Get-Content -Raw -LiteralPath "$PSScriptRoot\..\lib\Session.ps1").Replace(
            "[string]`$DryRunAnswer = 'go'", "[string]`$DryRunAnswer = `$Prompt")
        $tree = [Parser]::ParseInput($source, [ref]$null, [ref]$null)
        Find-UnsafeItemText $tree 'lib/Session.ps1' | Should -Match 'unapproved source for \$choice'
    }

    It 'refuses the owner''s typed text in the logged answer through <Case>' -ForEach @(
        @{ Case = 'a typed assignment'; Statement = '[string]$choice = $answer' }
        @{ Case = 'a parenthesized target'; Statement = '($choice) = $answer' }
        @{ Case = 'a scoped variable'; Statement = '$local:choice = $answer' }
        @{ Case = 'a multiple assignment'; Statement = '$unused, $choice = $answer, $typed' }
        @{ Case = 'a foreach variable'; Statement = 'foreach ($choice in $typed) { }' }
    ) {
        $source = (Get-Content -Raw -LiteralPath "$PSScriptRoot\..\lib\Session.ps1").Replace(
            "`$choice = if (`$typed -eq 'q')", "$Statement`n            `$unused = if (`$typed -eq 'q')")
        $tree = [Parser]::ParseInput($source, [ref]$null, [ref]$null)
        Find-UnsafeItemText $tree 'lib/Session.ps1' | Should -Match 'unapproved source for \$choice'
    }

    # A command can set a variable without an assignment: by its name, an alias, the variable provider, a common
    # parameter, a name that only a variable holds, or a command that no script defines.
    It 'refuses a command that sets the logged answer through <Case>' -ForEach @(
        @{ Case = 'Set-Variable'; Statement = 'Set-Variable -Name choice -Value $typed' }
        @{ Case = 'the alias sv'; Statement = 'sv choice $typed' }
        @{ Case = 'the alias set'; Statement = 'set choice $typed' }
        @{ Case = 'New-Variable'; Statement = 'New-Variable -Name choice -Value $typed -Force' }
        @{ Case = 'a quoted command name'; Statement = '& ''Set-Variable'' choice $typed' }
        @{ Case = 'the variable provider'; Statement = 'Set-Item -Path variable:choice -Value $typed' }
        @{ Case = 'a common parameter'; Statement = 'Write-Output $typed -OutVariable choice' }
        @{ Case = 'a command in a variable'; Statement = '& $writer choice $typed' }
        @{ Case = 'an unresolved command'; Statement = 'Set-AnswerVariable choice $typed' }
        @{ Case = 'the variable''s object'; Statement = '(Get-Variable choice).Value = $typed' }
        @{ Case = 'the session state'; Statement = '$ExecutionContext.SessionState.PSVariable.Set(''choice'', $typed)' }
    ) {
        $source = (Get-Content -Raw -LiteralPath "$PSScriptRoot\..\lib\Session.ps1").Replace(
            "`$choice = if (`$typed -eq 'q')", "$Statement`n            `$unused = if (`$typed -eq 'q')")
        $tree = [Parser]::ParseInput($source, [ref]$null, [ref]$null)
        Find-UnsafeItemText $tree 'lib/Session.ps1' | Should -Not -BeNullOrEmpty
    }

    # The script scope's protected variables can be set from any function of the file, with -Scope Script.
    It 'refuses a variable-writing command on a protected variable anywhere in its file' {
        $source = (Get-Content -Raw -LiteralPath "$PSScriptRoot\..\a71-agent.ps1") + "`nfunction Set-Refusal { Set-Variable -Scope Script -Name compareRefused -Value `$args[0] }`n"
        $tree = [Parser]::ParseInput($source, [ref]$null, [ref]$null)
        Find-UnsafeItemText $tree 'a71-agent.ps1' | Should -Match 'variable-writing command'
    }

    # The review of 23cca8b1..3f03015e: outside the prompt wrapper only the variable-writing rule applies, so a
    # module-qualified name must resolve to the cmdlet that it runs.
    It 'refuses the module-qualified <Command> on a protected variable outside the prompt wrapper' -ForEach @(
        @{ Command = 'Microsoft.PowerShell.Utility\Set-Variable'; Arguments = '-Scope Script -Name compareRefused -Value $args[0]' }
        @{ Command = 'Microsoft.PowerShell.Management\Set-Item'; Arguments = '-Path variable:script:compareRefused -Value $args[0]' }
    ) {
        $source = (Get-Content -Raw -LiteralPath "$PSScriptRoot\..\a71-agent.ps1") + "`nfunction Set-Refusal { $Command $Arguments }`n"
        $tree = [Parser]::ParseInput($source, [ref]$null, [ref]$null)
        Find-UnsafeItemText $tree 'a71-agent.ps1' | Should -Match 'variable-writing command'
    }
}
