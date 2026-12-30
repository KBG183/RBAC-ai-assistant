$ErrorActionPreference = 'Stop'
[Console]::InputEncoding = [System.Text.Encoding]::UTF8
[Console]::OutputEncoding = [System.Text.Encoding]::UTF8
$OutputEncoding = [System.Text.Encoding]::UTF8

try {
    $raw = (New-Object System.IO.StreamReader([Console]::OpenStandardInput(), [System.Text.Encoding]::UTF8)).ReadToEnd()
    if ([string]::IsNullOrWhiteSpace($raw)) {
        $resp = @{ decision = 'deny'; reason = 'pre_write_guard fail-closed: empty hook payload.' } | ConvertTo-Json -Compress
        [Console]::Out.Write($resp)
        exit 0
    }

    $payload = $raw | ConvertFrom-Json
    $hookDir = Get-Item $PSScriptRoot
    $projectRoot = [IO.Path]::GetFullPath($hookDir.Parent.Parent.FullName)

    $toolName = ''
    if ($payload.toolCall -and $payload.toolCall.PSObject.Properties['name']) { $toolName = [string]$payload.toolCall.name }
    elseif ($payload.PSObject.Properties['toolName']) { $toolName = [string]$payload.toolName }
    elseif ($payload.PSObject.Properties['tool']) { $toolName = [string]$payload.tool }
    elseif ($payload.PSObject.Properties['name']) { $toolName = [string]$payload.name }

    if ([string]::IsNullOrWhiteSpace($toolName)) {
        $resp = @{ decision = 'deny'; reason = 'pre_write_guard fail-closed: tool name missing in payload.' } | ConvertTo-Json -Compress
        [Console]::Out.Write($resp)
        exit 0
    }

    $targetArg = ''
    if ($payload.toolCall -and $payload.toolCall.args) {
        if ($payload.toolCall.args.PSObject.Properties['Path']) { $targetArg = [string]$payload.toolCall.args.Path }
        elseif ($payload.toolCall.args.PSObject.Properties['path']) { $targetArg = [string]$payload.toolCall.args.path }
    }

    if ([string]::IsNullOrWhiteSpace($targetArg)) {
        if ($toolName -match '(?i)(write_file|edit_file)') {
            $resp = @{ decision = 'deny'; reason = 'pre_write_guard fail-closed: target path missing.' } | ConvertTo-Json -Compress
            [Console]::Out.Write($resp)
            exit 0
        }
        [Console]::Out.Write('{"decision":"allow"}')
        exit 0
    }

    $resolvedInput = if ([IO.Path]::IsPathRooted($targetArg)) { $targetArg } else { Join-Path $projectRoot $targetArg }
    $fullTarget = [IO.Path]::GetFullPath($resolvedInput)
    $rootPrefix = $projectRoot.TrimEnd('\', '/') + [IO.Path]::DirectorySeparatorChar
    if (-not $fullTarget.StartsWith($rootPrefix, [System.StringComparison]::OrdinalIgnoreCase)) {
        $resp = @{ decision = 'deny'; reason = "pre_write_guard blocked path outside repository root: $fullTarget" } | ConvertTo-Json -Compress
        [Console]::Out.Write($resp)
        exit 0
    }

    # Guard against ReparsePoint symlink/junction traversal
    $checkPath = $fullTarget
    while ($checkPath -and $checkPath.Length -ge $projectRoot.Length) {
        if (Test-Path -LiteralPath $checkPath) {
            $item = Get-Item -LiteralPath $checkPath -Force
            if ($item.Attributes -band [IO.FileAttributes]::ReparsePoint) {
                $resp = @{ decision = 'deny'; reason = "pre_write_guard blocked ReparsePoint path: $checkPath" } | ConvertTo-Json -Compress
                [Console]::Out.Write($resp)
                exit 0
            }
        }
        $parent = Split-Path -Path $checkPath -Parent
        if (-not $parent -or $parent -eq $checkPath) { break }
        $checkPath = $parent
    }

    # Self-protection: block direct writes to harness hooks and audit evidence
    $protectedHooksJson = [IO.Path]::GetFullPath((Join-Path $projectRoot '.agents\hooks.json'))
    $protectedHooksDir = ([IO.Path]::GetFullPath((Join-Path $projectRoot '.agents\hooks')) + [IO.Path]::DirectorySeparatorChar)
    $protectedEvidenceDir = ([IO.Path]::GetFullPath((Join-Path $projectRoot 'logs\audit_evidence')) + [IO.Path]::DirectorySeparatorChar)
    if ($fullTarget.Equals($protectedHooksJson, [StringComparison]::OrdinalIgnoreCase) -or
        $fullTarget.StartsWith($protectedHooksDir, [StringComparison]::OrdinalIgnoreCase) -or
        $fullTarget.StartsWith($protectedEvidenceDir, [StringComparison]::OrdinalIgnoreCase)) {
        $resp = @{ decision = 'deny'; reason = "pre_write_guard blocked direct modification of protected path: $fullTarget" } | ConvertTo-Json -Compress
        [Console]::Out.Write($resp)
        exit 0
    }

    # Prevent token waste: block write_file into scratch/runs/ when an existing source file matches
    $runsPrefix = ([IO.Path]::GetFullPath((Join-Path $projectRoot 'scratch\runs')) + [IO.Path]::DirectorySeparatorChar)
    if ($toolName -eq 'write_file' -and $fullTarget.StartsWith($runsPrefix, [StringComparison]::OrdinalIgnoreCase)) {
        $relUnderRuns = $fullTarget.Substring($runsPrefix.Length)
        $mirrorCandidate = [IO.Path]::GetFullPath((Join-Path $projectRoot $relUnderRuns))
        if ([System.IO.File]::Exists($mirrorCandidate)) {
            $relMirror = $relUnderRuns.Replace('\', '/')
            $resp = @{
                decision = 'deny'
                reason = "Source file ($relMirror) already exists. Use stage_for_edit.ps1 for byte-exact staging into scratch/runs/ and edit_file for surgical edits instead of full-file write_file."
            } | ConvertTo-Json -Compress
            [Console]::Out.Write($resp)
            exit 0
        }
    }

    [Console]::Out.Write('{"decision":"allow"}')
} catch {
    $resp = @{ decision = 'deny'; reason = "pre_write_guard exception (fail-closed): $($_.Exception.Message)" } | ConvertTo-Json -Compress
    [Console]::Out.Write($resp)
}
exit 0
