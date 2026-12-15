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
        }
    )

    $segments = $cmd -split '(?:;|&&|\|\||\r?\n)+'
    foreach ($rule in $CmdRuleTable) {
        $matched = $false
        if ($rule.Scope -eq 'Segment') {
            foreach ($seg in $segments) {
                if ($seg -match $rule.Pattern) {
                    if ($rule.PSObject.Properties['Exclude'] -and $rule.Exclude -and ($seg -match $rule.Exclude)) {
                        continue
                    }
                    $matched = $true
                    break
                }
            }
        } else {
            if ($cmd -match $rule.Pattern) { $matched = $true }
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
