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
    if ($cmd -match '(?i)/PURGE') {
        $resp = @{ decision = 'deny'; reason = 'Blocked dangerous /PURGE flag.' } | ConvertTo-Json -Compress
        [Console]::Out.Write($resp)
        exit 0
    }
    [Console]::Out.Write('{"decision":"allow"}')
} catch {
    $resp = @{ decision = 'deny'; reason = "pre_cmd_guard parse failure (fail-closed): $($_.Exception.Message)" } | ConvertTo-Json -Compress
    [Console]::Out.Write($resp)
}
exit 0
