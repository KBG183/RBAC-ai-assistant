$ErrorActionPreference = 'Stop'
[Console]::InputEncoding = [System.Text.Encoding]::UTF8
[Console]::OutputEncoding = [System.Text.Encoding]::UTF8
$OutputEncoding = [System.Text.Encoding]::UTF8

try {
    $raw = (New-Object System.IO.StreamReader([Console]::OpenStandardInput(), [System.Text.Encoding]::UTF8)).ReadToEnd()
    if ([string]::IsNullOrWhiteSpace($raw)) {
        $resp = @{ decision = 'deny'; reason = 'pre_cmd_guard fail-closed: empty hook payload.' } | ConvertTo-Json -Compress
        [Console]::Out.Write($resp)
        exit 0
    }
    $payload = $raw | ConvertFrom-Json
    $cmd = ''
    if ($payload.toolCall -and $payload.toolCall.args) {
        if ($payload.toolCall.args.PSObject.Properties['CommandLine']) { $cmd = [string]$payload.toolCall.args.CommandLine }
        elseif ($payload.toolCall.args.PSObject.Properties['commandLine']) { $cmd = [string]$payload.toolCall.args.commandLine }
    }
    if ([string]::IsNullOrWhiteSpace($cmd)) {
        $resp = @{ decision = 'deny'; reason = 'pre_cmd_guard fail-closed: CommandLine argument missing.' } | ConvertTo-Json -Compress
        [Console]::Out.Write($resp)
        exit 0
    }
    $CmdRuleTable = @(
        [PSCustomObject]@{
            Id      = 'QE-CMD-001'
            Scope   = 'Command'
            Pattern = '(?i)/PURGE'
            Reason  = 'Blocked dangerous /PURGE flag.'
        },
        [PSCustomObject]@{
            Id      = 'QE-CMD-002'
            Scope   = 'Segment'
            Pattern = '(?i)\bgit(?:\.exe)?\b(?:\s+(?:-[Cc]\s+\S+|--no-pager|--bare))*\s+push(?:\s|$)'
            Exclude = '(?:git_push_and_watch\.ps1|--dry-run)'
            Reason  = 'Direct git push is blocked by CI harness. Use ./tools/universal-audit-core/git_push_and_watch.ps1 instead.'
        },
        [PSCustomObject]@{
            Id      = 'QE-CMD-003'
            Scope   = 'Segment'
            Pattern = '(?i)(?:^\s*|\|\s*)(?:Remove-Item|ri|del|erase|rd|rmdir|rm)(?:\.exe)?\b'
            Reason  = 'Permanent deletion (Remove-Item/del/rm) is blocked. Use ./tools/universal-audit-core/move_to_recycle_bin.ps1 after approval.'
        },
        [PSCustomObject]@{
            Id      = 'QE-CMD-004'
            Scope   = 'Segment'
            Pattern = '(?i)\bgit(?:\.exe)?\b(?:\s+(?:-[Cc]\s+\S+|--no-pager|--bare))*\s+(?:reset\b.*?\s--hard\b|clean\b.*?(?:\s-[a-z]*f|\s--force\b)|checkout\s+(?:HEAD\s+--\s+\.|--\s+\.|\.(?:\s|$))|restore\s+(?:\.(?:\s|$)|--worktree\b))'
            Reason  = 'Destructive Git command (reset --hard, clean -f/--force, checkout ., restore .) is blocked.'
        },
        [PSCustomObject]@{
            Id      = 'QE-CMD-005'
            Scope   = 'Command'
            Pattern = '(?is)(?:>|>>|Set-Content|Add-Content|Out-File|New-Item|WriteAllText|WriteAllLines|WriteAllBytes|Copy-Item|Move-Item|Remove-Item|Rename-Item|\btee\b|\brobocopy\b|\bdel\b|\berase\b|\brm\b|\bmv\b|\bcp\b|\bcopy\b|\bmove\b|python(?:3)?\s+-c\b).*?(?:^|[\s"''/\\])\.agents[/\\]hooks(?:\.json|[/\\])'
            Reason  = 'Direct shell modification of .agents/hooks* is blocked.'
        },
        [PSCustomObject]@{
            Id      = 'QE-CMD-006'
            Scope   = 'Segment'
            Pattern = '(?i)(?:^|\s|&)\s*["'']?(?:[^\s"'']*[\\/])?(?:codex|claude)(?:\.exe|\.cmd)?["'']?(?=\s|$)'
            Exclude = '(?i)^\s*(?:(?:powershell|pwsh)(?:\.exe)?\b[^\r\n]*-File\s+|&\s*)?["'']?(?:[^\s"'']*[\\/])?(?:call_ai|call_claude|call_codex)\.ps1\b'
            Reason  = 'Direct codex/claude CLI invocation is blocked. Use ./tools/universal-audit-core/call_ai.ps1.'
        },
        [PSCustomObject]@{
            Id      = 'QE-CMD-007'
            Scope   = 'Segment'
            Pattern = '(?i)\b(?:powershell|pwsh)(?:\.exe)?\b[^\r\n]*-(?:Command|c)\b[^\r\n]*\$[A-Za-z_]'
            Reason  = 'Inline PowerShell (-Command with $ variable expansion) is blocked (INCIDENT-62). Write a script in scratch/*.ps1 and run via -File.'
        }
    )

    $regexTimeout = [TimeSpan]::FromMilliseconds(250)
    $segments = $cmd -split '(?:;|&&|\|\||\||\r?\n)+'
    foreach ($rule in $CmdRuleTable) {
        $matched = $false
        if ($rule.Scope -eq 'Segment') {
            foreach ($seg in $segments) {
                if ([regex]::IsMatch($seg, $rule.Pattern, [System.Text.RegularExpressions.RegexOptions]::None, $regexTimeout)) {
                    if ($rule.PSObject.Properties['Exclude'] -and $rule.Exclude -and ([regex]::IsMatch($seg, $rule.Exclude, [System.Text.RegularExpressions.RegexOptions]::None, $regexTimeout))) {
                        continue
                    }
                    $matched = $true
                    break
                }
            }
        } else {
            if ([regex]::IsMatch($cmd, $rule.Pattern, [System.Text.RegularExpressions.RegexOptions]::None, $regexTimeout)) {
                if (-not ($rule.PSObject.Properties['Exclude'] -and $rule.Exclude -and ([regex]::IsMatch($cmd, $rule.Exclude, [System.Text.RegularExpressions.RegexOptions]::None, $regexTimeout)))) {
                    $matched = $true
                }
            }
        }
        if ($matched) {
            $resp = @{ decision = 'deny'; ruleId = $rule.Id; reason = $rule.Reason } | ConvertTo-Json -Depth 3 -Compress
            [Console]::Out.Write($resp)
            exit 0
        }
    }
    [Console]::Out.Write('{"decision":"allow"}')
} catch {
    $resp = @{ decision = 'deny'; reason = "pre_cmd_guard parse failure (fail-closed): $($_.Exception.Message)" } | ConvertTo-Json -Compress
    [Console]::Out.Write($resp)
}
exit 0
