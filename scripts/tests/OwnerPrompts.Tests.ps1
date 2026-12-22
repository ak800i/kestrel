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

        function Find-UnsafeItemText($Tree, [string]$File) {
            if ($File -eq 'a71-agent.ps1') {
                $model = $Tree.ParamBlock.Parameters | Where-Object { $_.Name.VariablePath.UserPath -eq 'CompareModel' }
                if ('ValidatePattern' -notin $model.Attributes.TypeName.FullName) {
                    "$File needs a validated CompareModel parameter"
                }
            }
            $nodes = $Tree.FindAll({
                param($Node)
                $Node -is [AssignmentStatementAst] -or ($Node -is [FunctionDefinitionAst] -and $Node.Name -eq 'Get-RealTouchPreview') -or
                    ($Node -is [CommandAst] -and
                    ($Node.GetCommandName() -in 'Request-OwnerItem', 'Request-OwnerItemAnswer', 'Write-OwnerItemLine' -or
                        $Node.CommandElements[0].Extent.Text -eq '$Mirror'))
            }, $true)
            foreach ($node in $nodes) {
                $parent = $node.Parent
                while ($parent -and $parent -isnot [FunctionDefinitionAst]) { $parent = $parent.Parent }
                $scope = "$File/$($parent.Name)"
                $where = "${File}:$($node.Extent.StartLineNumber)"
                if ($node -is [FunctionDefinitionAst]) {
                    $statements = $node.Body.EndBlock.Statements
                    if ($statements.Count -ne 2 -or $statements[0] -isnot [AssignmentStatementAst] -or
                        !(Test-ItemAssignment $statements[0].Right @()) -or
                        !(Test-ItemAssignment $statements[1] @('$Device', '$Seconds', '$what'))) {
                        "$where unapproved touch preview"
                    }
                    continue
                }
                if ($node -is [AssignmentStatementAst]) {
                    if ($parent.Name -eq 'Request-OwnerItem' -and $node.Left.Extent.Text -eq '$Prompt') {
                        "$where wrapper changes the reviewed prompt"
                    }
                    $key = "$scope/$($node.Left.Extent.Text)"
                    $safe = switch ($key) {
                        'a71-agent.ps1/Invoke-FingerCheck/$prompt' { Test-ItemAssignment $node.Right '$preview' }
                        'a71-agent.ps1/Invoke-FingerCheck/$preview' { $node.Right.Extent.Text -eq 'Get-RealTouchPreview -Target $target -Seconds $seconds -Device ''the A71''' }
                        'a71-agent.ps1/Invoke-OwnerStep2/$prompt' { Test-ItemAssignment $node.Right '$name' }
                        'a71-agent.ps1/Invoke-OwnerStep2/$name' { $node.Right.Extent.Text -eq 'Get-DeviceName $device' }
                        'a71-agent.ps1//$CompareModel' { $false }
                        'a71-agent.ps1//$compareRefused' { Test-ItemAssignment $node.Right '$CompareModel' }
                        'lib/Session.ps1/Request-OwnerItemAnswer/$mode' { Test-ItemAssignment $node.Right @() }
                        'lib/Session.ps1/Request-OwnerItemAnswer/$Prompt' { $false }
                        default { $true }
                    }
                    if (!$safe) { "$where unapproved source for $($node.Left.Extent.Text)" }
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
}
