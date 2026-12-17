<#
.SYNOPSIS
    Validates 1-Shot evidence cross-review input bundle before invoking Nvidia 550B.
.DESCRIPTION
    Enforces deterministic presence of audit/metrics_summary.json, the 6-row section 2 draft,
    section 3-6 status/diff markers, and numeric consistency against metrics_summary.json.
#>
[CmdletBinding()]
param(
    [Parameter(Mandatory = $true)]
    [string]$ContextFile,

    [Parameter(Mandatory = $false)]
    [string]$MetricsFile = "audit/metrics_summary.json"
)

$ErrorActionPreference = 'Stop'
[Console]::OutputEncoding = [System.Text.Encoding]::UTF8
$OutputEncoding = [System.Text.Encoding]::UTF8

if (-not (Test-Path -LiteralPath $ContextFile -PathType Leaf)) {
    Write-Error "INVALID: ContextFile not found: $ContextFile"
    exit 1
}
if (-not (Test-Path -LiteralPath $MetricsFile -PathType Leaf)) {
    Write-Error "INVALID: MetricsFile not found: $MetricsFile"
    exit 1
}

$metricsRaw = [System.IO.File]::ReadAllText((Resolve-Path -LiteralPath $MetricsFile).Path, [System.Text.Encoding]::UTF8)
$metrics = $metricsRaw | ConvertFrom-Json
if ($null -eq $metrics.finding_queue -or $null -eq $metrics.audit_runs) {
    Write-Error "INVALID: metrics_summary.json missing finding_queue or audit_runs."
    exit 1
}

$contextText = [System.IO.File]::ReadAllText((Resolve-Path -LiteralPath $ContextFile).Path, [System.Text.Encoding]::UTF8)
$requiredRows = @(
    "発生日時・ツール/モデル",
    "エラー/所見",
    "根本原因",
    "是正措置",
    "再発防止・改善策",
    "検証証明"
)
$missingRows = @($requiredRows | Where-Object { $contextText -notmatch [regex]::Escape($_) })
if ($missingRows.Count -gt 0) {
    Write-Error "INVALID: Missing required §2 6-row field(s): $($missingRows -join ', ')"
    exit 1
}

if ($contextText -notmatch '(?i)metrics_summary\.json|finding_queue|audit_runs') {
    Write-Error "INVALID: ContextFile must bundle metrics_summary.json data."
    exit 1
}
if ($contextText -notmatch '§3|§4|§5|§6') {
    Write-Error "INVALID: ContextFile must include §3~§6 status or diff."
    exit 1
}

$queueTotal = [string]$metrics.finding_queue.total
$runsTotal = [string]$metrics.audit_runs.total
$queuePattern = "(?is)(?:finding_queue[^\r\n\}]{0,80}`"total`"|queue(?:_total)?|total)[^0-9\r\n]{0,20}\b$([regex]::Escape($queueTotal))\b"
$runsPattern = "(?is)(?:audit_runs[^\r\n\}]{0,80}`"total`"|runs(?:_total)?|RUNS)[^0-9\r\n]{0,20}\b$([regex]::Escape($runsTotal))\b"
if ($contextText -notmatch $queuePattern -or $contextText -notmatch $runsPattern) {
    Write-Error "INVALID: ContextFile metrics out of sync with metrics_summary.json (expected runs=$runsTotal, queue=$queueTotal)."
    exit 1
}

Write-Output "VALID: Cross-review input verified (runs=$runsTotal, queue=$queueTotal, open=$($metrics.finding_queue.open))."
exit 0
