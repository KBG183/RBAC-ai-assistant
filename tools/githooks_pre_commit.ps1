<#
.SYNOPSIS
    Fast pre-commit gate for staged Git index blobs (Zero-Korean, sanitization, forbidden files, engine sync).
#>
[CmdletBinding()]
param()

Set-StrictMode -Version Latest
$ErrorActionPreference = 'Stop'
$utf8Strict = New-Object System.Text.UTF8Encoding($false, $true)
$utf8Lenient = New-Object System.Text.UTF8Encoding($false, $false)
[Console]::OutputEncoding = $utf8Lenient
$OutputEncoding = $utf8Lenient

$repoRoot = (& git rev-parse --show-toplevel 2>$null)
if ($LASTEXITCODE -ne 0 -or [string]::IsNullOrWhiteSpace($repoRoot)) {
    throw "PRE_COMMIT_ERROR: Failed to resolve git repository root."
}
$repoRoot = $repoRoot.Trim()

$stagedRaw = @(& git -C $repoRoot -c core.quotepath=false diff --cached --name-only --diff-filter=ACMRT)
if ($LASTEXITCODE -ne 0) {
    throw "PRE_COMMIT_ERROR: Failed to list staged files."
}
$stagedFiles = @($stagedRaw | Where-Object { -not [string]::IsNullOrWhiteSpace($_) })
if ($stagedFiles.Count -eq 0) { exit 0 }

function Read-StagedBlobBytes([string]$Root, [string]$PathInIndex) {
    if ($PathInIndex.Contains('"')) { return $null }
    $psi = New-Object System.Diagnostics.ProcessStartInfo
    $psi.FileName = 'git'
    $psi.Arguments = "-C `"$Root`" cat-file -p `":$PathInIndex`""
    $psi.RedirectStandardOutput = $true
    $psi.RedirectStandardError = $true
    $psi.UseShellExecute = $false
    $psi.CreateNoWindow = $true
    $proc = [System.Diagnostics.Process]::Start($psi)
    $ms = New-Object System.IO.MemoryStream
    $proc.StandardOutput.BaseStream.CopyTo($ms)
    $proc.WaitForExit()
    if ($proc.ExitCode -ne 0) { return $null }
    return ,$ms.ToArray()
}

$krPattern = '[\u1100-\u11FF\u3130-\u318F\uA960-\uA97F\uAC00-\uD7A3\uD7B0-\uD7FF]'
$sanPatterns = @(
    '(?i)[A-Za-z]:[\\\/]+Users[\\\/]+',
    '(?i)(?:^|[\s"''=:(])/(?:Users|home)/[^\s"''<>]+',
    '(?<!\d)100\.(?:6[4-9]|[7-9]\d|1[01]\d|12[0-7])\.\d{1,3}\.\d{1,3}(?!\d)',
    '(?i)\b[a-z0-9-]+\.ts\.net\b'
)
$textExts = @('.java', '.xml', '.sql', '.html', '.yaml', '.yml', '.properties', '.json', '.md', '.ps1', '.gradle', '.sh', '.js', '.ts', '.css', '.txt')
$violations = @()

foreach ($rel in $stagedFiles) {
    $normRel = $rel.Replace('\', '/')
    if ($normRel -like '*_KO*' -or $normRel -eq 'docs/daily_audit_temp.log') {
        $violations += "FORBIDDEN_STAGED_FILE: $normRel"
        continue
    }
    $stageLines = @(& git -C $repoRoot ls-files --stage -- $normRel 2>$null)
    $stageExit = $LASTEXITCODE
    $stageLine = if ($stageLines.Count -gt 0) { $stageLines[0] } else { '' }
    if ($stageExit -ne 0 -or [string]::IsNullOrWhiteSpace($stageLine)) {
        $violations += "STAGED_OBJECT_TYPE_CHECK_FAILED: $normRel"
        continue
    }
    $stageParts = @($stageLine -split '\s+')
    $stageMode = $stageParts[0]
    $stageSha = if ($stageParts.Count -ge 2) { $stageParts[1] } else { '' }
    if ($stageMode -eq '120000') {
        $violations += "FORBIDDEN_SYMLINK_STAGED: $normRel"
        continue
    }
    if ($normRel -eq 'tools/universal-audit-core') {
        if ($stageMode -ne '160000') {
            $violations += "EXPECTED_GITLINK_FOR_ENGINE: $normRel ($stageMode)"
            continue
        }
        $engDir = Join-Path $repoRoot 'tools\universal-audit-core'
        $engHead = (& git -C $engDir rev-parse HEAD 2>$null)
        if ($LASTEXITCODE -ne 0 -or [string]::IsNullOrWhiteSpace($engHead) -or ($engHead.Trim() -ne $stageSha)) {
            $violations += "ENGINE_SUBMODULE_SHA_MISMATCH: staged=$stageSha worktree=$($engHead.Trim())"
            continue
        }
        $syncScript = Join-Path $engDir 'check_engine_sync.ps1'
        if (-not (Test-Path -LiteralPath $syncScript -PathType Leaf)) {
            $violations += "ENGINE_SYNC_SCRIPT_MISSING: $syncScript"
        } else {
            & powershell -NoProfile -NonInteractive -ExecutionPolicy Bypass -File $syncScript -ManifestOnly | Out-Null
            if ($LASTEXITCODE -ne 0) {
                $violations += "ENGINE_SYNC_FAILED: tools/universal-audit-core"
            }
        }
        continue
    }
    if ($stageMode -eq '160000') {
        $violations += "UNEXPECTED_GITLINK_STAGED: $normRel"
        continue
    }

    $ext = [System.IO.Path]::GetExtension($normRel).ToLowerInvariant()
    $isHookFile = $normRel.StartsWith('.githooks/')
    if (-not $isHookFile -and ($textExts -notcontains $ext)) { continue }

    # Inspect staged Git index blob bytes directly with strict UTF-8 decoding
    $blobBytes = Read-StagedBlobBytes -Root $repoRoot -PathInIndex $normRel
    if ($null -eq $blobBytes) {
        $violations += "STAGED_BLOB_READ_FAILED: $normRel"
        continue
    }
    try {
        $blobText = $utf8Strict.GetString($blobBytes)
    } catch [System.Text.DecoderFallbackException] {
        $violations += "INVALID_UTF8_BLOB: $normRel"
        continue
    }
    $lines = @($blobText -split "\r?\n")
    for ($i = 0; $i -lt $lines.Count; $i++) {
        if ($lines[$i] -match $krPattern) {
            $violations += "ZERO_KOREAN: ${normRel}:L$($i + 1)"
        }
        foreach ($sp in $sanPatterns) {
            if ($lines[$i] -match $sp) {
                $violations += "SANITIZATION: ${normRel}:L$($i + 1)"
            }
        }
    }
}

if ($violations.Count -gt 0) {
    [Console]::Error.WriteLine("PRE_COMMIT_GATE_FAILED:`n" + ($violations -join "`n"))
    exit 1
}
exit 0
