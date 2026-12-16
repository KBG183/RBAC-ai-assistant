<#
.SYNOPSIS
    Generates deterministic SSOT audit metrics from audit/runs, audit/finding_queue.json, and audit/evidence.
#>
[CmdletBinding()]
param(
    [Parameter(Mandatory = $false)]
    [string]$ProjectRoot = '',

    [Parameter(Mandatory = $false)]
    [string]$OutputPath = '',

    [Parameter(Mandatory = $false)]
    [switch]$CheckDocs = $false,

    [Parameter(Mandatory = $false)]
    [switch]$CheckOnly = $false,

    [Parameter(Mandatory = $false)]
    [string]$CutoffUtc = ''
)

Set-StrictMode -Version Latest
$ErrorActionPreference = 'Stop'
$utf8NoBom = New-Object System.Text.UTF8Encoding($false)
[Console]::OutputEncoding = $utf8NoBom
$OutputEncoding = $utf8NoBom

$canonicalRoot = [System.IO.Path]::GetFullPath((Join-Path $PSScriptRoot '..'))
$pathCmp = if ([System.IO.Path]::DirectorySeparatorChar -eq '/') { [System.StringComparison]::Ordinal } else { [System.StringComparison]::OrdinalIgnoreCase }
if ([string]::IsNullOrWhiteSpace($ProjectRoot)) {
    $ProjectRoot = $canonicalRoot
} else {
    $ProjectRoot = [System.IO.Path]::GetFullPath($ProjectRoot)
    if (-not $ProjectRoot.Equals($canonicalRoot, $pathCmp)) {
        throw "METRICS_ERROR: ProjectRoot override '$ProjectRoot' does not match canonical repository root '$canonicalRoot'."
    }
}
$rootPrefix = $ProjectRoot.TrimEnd([System.IO.Path]::DirectorySeparatorChar, [System.IO.Path]::AltDirectorySeparatorChar) + [System.IO.Path]::DirectorySeparatorChar
if ([string]::IsNullOrWhiteSpace($OutputPath)) {
    $OutputPath = [System.IO.Path]::Combine($ProjectRoot, 'audit', 'metrics_summary.json')
} else {
    if ([System.IO.Path]::IsPathRooted($OutputPath)) {
        throw "METRICS_ERROR: External or rooted OutputPath '$OutputPath' is not permitted."
    }
    $OutputPath = [System.IO.Path]::GetFullPath((Join-Path $ProjectRoot $OutputPath))
}

if (-not $OutputPath.StartsWith($rootPrefix, $pathCmp)) {
    throw "METRICS_ERROR: OutputPath '$OutputPath' escapes ProjectRoot '$ProjectRoot'."
}
$expectedAuditDir = [System.IO.Path]::Combine($ProjectRoot, 'audit')
$outDir = [System.IO.Path]::GetDirectoryName($OutputPath)
$outName = [System.IO.Path]::GetFileName($OutputPath)
if (-not $outDir.Equals($expectedAuditDir, $pathCmp) -or $outName -notlike 'metrics_*.json') {
    throw "METRICS_ERROR: OutputPath '$OutputPath' must match audit/metrics_*.json."
}
if (($OutputPath.Length -gt 2 -and $OutputPath.Substring(2).Contains(':')) -or ($OutputPath.Length -le 2 -and $OutputPath.Contains(':'))) {
    throw "METRICS_ERROR: OutputPath '$OutputPath' contains invalid colon/ADS component."
}
$checkDir = [System.IO.Path]::GetDirectoryName($OutputPath)
while ($checkDir -and $checkDir.StartsWith($ProjectRoot, [System.StringComparison]::OrdinalIgnoreCase)) {
    if (Test-Path -LiteralPath $checkDir) {
        $di = Get-Item -LiteralPath $checkDir -Force
        if (($di.Attributes -band [System.IO.FileAttributes]::ReparsePoint) -ne 0) {
            throw "METRICS_ERROR: ReparsePoint detected in output path '$checkDir'."
        }
    }
    if ($checkDir.Equals($ProjectRoot, [System.StringComparison]::OrdinalIgnoreCase)) { break }
    $checkDir = [System.IO.Path]::GetDirectoryName($checkDir)
}
if (Test-Path -LiteralPath $OutputPath) {
    $outItem = Get-Item -LiteralPath $OutputPath -Force
    if (($outItem.Attributes -band [System.IO.FileAttributes]::ReparsePoint) -ne 0) {
        throw "METRICS_ERROR: OutputPath '$OutputPath' is a ReparsePoint."
    }
}

$queuePath = [System.IO.Path]::Combine($ProjectRoot, 'audit', 'finding_queue.json')
$runsDir = [System.IO.Path]::Combine($ProjectRoot, 'audit', 'runs')
$evDir = [System.IO.Path]::Combine($ProjectRoot, 'audit', 'evidence')

$queueTotal = 0; $queueOpen = 0; $queueResolved = 0; $queueWaived = 0; $queueQuarantined = 0
if (-not (Test-Path -LiteralPath $queuePath -PathType Leaf)) {
    throw "METRICS_ERROR: finding_queue.json not found at $queuePath"
}
$qJson = ([System.IO.File]::ReadAllText($queuePath, $utf8NoBom)) | ConvertFrom-Json
if ($null -eq $qJson -or -not $qJson.PSObject.Properties['items'] -or -not ($qJson.items -is [System.Array])) {
    throw "METRICS_ERROR: Invalid finding_queue.json structure (expected object with array 'items')."
}
foreach ($it in @($qJson.items)) {
    $queueTotal++
    $st = [string]$it.status
    switch ($st) {
        'OPEN'        { $queueOpen++ }
        'RESOLVED'    { $queueResolved++ }
        'WAIVED'      { $queueWaived++ }
        'QUARANTINED' { $queueQuarantined++ }
        default       { throw "METRICS_ERROR: Unrecognized finding status '$st' in finding_queue.json." }
    }
}
if (($queueOpen + $queueResolved + $queueWaived + $queueQuarantined) -ne $queueTotal) {
    throw "METRICS_ERROR: Queue status counts do not sum to total ($queueTotal)."
}

$cutoffDt = $null
if (-not [string]::IsNullOrWhiteSpace($CutoffUtc)) {
    $cutoffDt = [DateTimeOffset]::Parse($CutoffUtc, [System.Globalization.CultureInfo]::InvariantCulture).UtcDateTime
} elseif ($CheckOnly -and (Test-Path -LiteralPath $OutputPath -PathType Leaf)) {
    $existingSummary = ([System.IO.File]::ReadAllText($OutputPath, $utf8NoBom)) | ConvertFrom-Json
    if ($existingSummary.PSObject.Properties['snapshot_cutoff_utc'] -and -not [string]::IsNullOrWhiteSpace([string]$existingSummary.snapshot_cutoff_utc)) {
        $CutoffUtc = [string]$existingSummary.snapshot_cutoff_utc
        $cutoffDt = [DateTimeOffset]::Parse($CutoffUtc, [System.Globalization.CultureInfo]::InvariantCulture).UtcDateTime
    }
}

$runsTotal = 0
$byDateModel = @{}
if (Test-Path -LiteralPath $runsDir -PathType Container) {
    $runDirs = @(Get-ChildItem -LiteralPath $runsDir -Directory)
    foreach ($rd in $runDirs) {
        $manifestFile = Join-Path $rd.FullName 'manifest.json'
        $structFile = Join-Path $rd.FullName 'structured_result.json'
        $dateStr = if ($rd.Name -match '^(\d{4})(\d{2})(\d{2})_') { "$($Matches[1])-$($Matches[2])-$($Matches[3])" } else { 'unknown' }
        $modelStr = 'unknown'
        $createdDt = $null
        if (Test-Path -LiteralPath $manifestFile -PathType Leaf) {
            try {
                $m = ([System.IO.File]::ReadAllText($manifestFile, $utf8NoBom)) | ConvertFrom-Json
                if ($m.PSObject.Properties['model'] -and $m.model) { $modelStr = [string]$m.model }
                if ($m.PSObject.Properties['created_utc'] -and $m.created_utc) {
                    $createdDt = [DateTimeOffset]::Parse([string]$m.created_utc, [System.Globalization.CultureInfo]::InvariantCulture).UtcDateTime
                }
            } catch {
                $modelStr = 'unknown'
            }
        }
        if ($null -eq $createdDt -and $rd.Name -match '^(\d{4})(\d{2})(\d{2})_(\d{2})(\d{2})(\d{2})_') {
            # Fallback to local-time folder prefix converted to UTC only when manifest created_utc is absent
            try {
                $localDt = [DateTime]::ParseExact("$($Matches[1])$($Matches[2])$($Matches[3])_$($Matches[4])$($Matches[5])$($Matches[6])", 'yyyyMMdd_HHmmss', [System.Globalization.CultureInfo]::InvariantCulture)
                $createdDt = [DateTime]::SpecifyKind($localDt, [System.DateTimeKind]::Local).ToUniversalTime()
            } catch {}
        }
        if ($null -ne $cutoffDt -and ($null -eq $createdDt -or $createdDt -gt $cutoffDt)) {
            continue
        }
        $runsTotal++
        $verdictStr = 'OTHER'
        $rawFindings = 0
        if (Test-Path -LiteralPath $structFile -PathType Leaf) {
            try {
                $s = ([System.IO.File]::ReadAllText($structFile, $utf8NoBom)) | ConvertFrom-Json
                $doneOk = (-not $s.PSObject.Properties['done_reason']) -or ([string]$s.done_reason -eq 'stop')
                $schemaOk = (-not $s.PSObject.Properties['schema']) -or ([string]$s.schema -in @('audit-result/v1', 'audit-result/v2'))
                $hasValidStructure = ($null -ne $s) -and $s.PSObject.Properties['verdict'] -and $s.PSObject.Properties['findings'] -and ($s.findings -is [System.Array]) -and (-not ($s.PSObject.Properties['incomplete'] -and $s.incomplete)) -and $doneOk -and $schemaOk
                if ($hasValidStructure) {
                    $v = ([string]$s.verdict).ToUpperInvariant()
                    $rawFindings = @($s.findings).Count
                    $hasCriticalFinding = $false
                    $malformedFinding = $false
                    $validSeverities = @('P0', 'P1', 'P2', 'CRITICAL', 'HIGH', 'MEDIUM', 'LOW', 'INFO')
                    foreach ($f in @($s.findings)) {
                        if ($null -eq $f -or -not $f.PSObject.Properties['severity']) {
                            $malformedFinding = $true; break
                        }
                        $sev = ([string]$f.severity).ToUpperInvariant()
                        if ($sev -notin $validSeverities) {
                            $malformedFinding = $true; break
                        }
                        if ($sev -in @('P0', 'P1', 'CRITICAL', 'HIGH')) { $hasCriticalFinding = $true }
                    }
                    if ($malformedFinding -or ($v -eq 'PASS' -and $hasCriticalFinding)) {
                        $verdictStr = 'OTHER'
                    } elseif ($v -in @('PASS', 'WARN', 'FAIL')) {
                        $verdictStr = $v
                    }
                }
            } catch {
                $verdictStr = 'OTHER'
            }
        }
        if ($modelStr -eq 'qwen4-35b-96k:latest') { $modelStr = 'qwen4-unbound-128k:latest' }
        $key = "$dateStr|$modelStr"
        if (-not $byDateModel.ContainsKey($key)) {
            $byDateModel[$key] = [ordered]@{ date = $dateStr; model = $modelStr; runs = 0; pass = 0; warn = 0; fail = 0; other = 0; raw_findings = 0 }
        }
        $byDateModel[$key].runs++
        switch ($verdictStr) {
            'PASS' { $byDateModel[$key].pass++ }
            'WARN' { $byDateModel[$key].warn++ }
            'FAIL' { $byDateModel[$key].fail++ }
            default { $byDateModel[$key].other++ }
        }
        $byDateModel[$key].raw_findings += $rawFindings
    }
}

$evidenceTotal = 0
if (Test-Path -LiteralPath $evDir -PathType Container) {
    $evidenceTotal = @(Get-ChildItem -LiteralPath $evDir).Count
}

$totalPass = 0; $totalWarn = 0; $totalFail = 0; $totalOther = 0; $totalRawFindings = 0
foreach ($k in $byDateModel.Keys) {
    $row = $byDateModel[$k]
    $totalPass += $row.pass
    $totalWarn += $row.warn
    $totalFail += $row.fail
    $totalOther += $row.other
    $totalRawFindings += $row.raw_findings
}

$summary = [ordered]@{
    generated_utc = [DateTime]::UtcNow.ToString('o')
    snapshot_cutoff_utc = $CutoffUtc
    finding_queue = [ordered]@{ total = $queueTotal; open = $queueOpen; resolved = $queueResolved; waived = $queueWaived; quarantined = $queueQuarantined }
    audit_runs    = [ordered]@{ total = $runsTotal; pass = $totalPass; warn = $totalWarn; fail = $totalFail; other = $totalOther; raw_findings = $totalRawFindings; breakdown = @($byDateModel.Keys | Sort-Object | ForEach-Object { [pscustomobject]$byDateModel[$_] }) }
    audit_evidence_count = $evidenceTotal
}

if (-not $CheckOnly) {
    $json = ($summary | ConvertTo-Json -Depth 6) -replace "`r`n", "`n"
    $tmpOut = "$OutputPath.tmp.$PID"
    [System.IO.File]::WriteAllText($tmpOut, "$json`n", $utf8NoBom)
    Move-Item -LiteralPath $tmpOut -Destination $OutputPath -Force
    Write-Output "METRICS_SUMMARY_OK RUNS=$runsTotal QUEUE=$queueTotal EVIDENCE=$evidenceTotal RAW=$totalRawFindings"
} else {
    Write-Output "METRICS_CHECK_ONLY RUNS=$runsTotal QUEUE=$queueTotal EVIDENCE=$evidenceTotal RAW=$totalRawFindings"
}

if ($CheckDocs) {
    $docErrors = @()
    $docChecks = @(
        @{ Rel = 'docs\EVIDENCE_REPORT_DETAILED.md'; Pattern = '\u5168\u9805\u76EE\u7DCF\u6570:\s*\*\*(\d+)\s*\u4EF6\*\*'; Expected = $queueTotal; Label = 'DETAILED_S4_QUEUE' },
        @{ Rel = 'docs\EVIDENCE_REPORT_DETAILED.md'; Pattern = '`audit/finding_queue\.json`\s*\u5168\s*(\d+)\s*\u4EF6'; Expected = $queueTotal; Label = 'DETAILED_TOC_QUEUE' },
        @{ Rel = 'docs\EVIDENCE_REPORT.md'; Pattern = '`finding_queue\.json`\s*(\d+)\s*\u4EF6\u53F0\u5E33'; Expected = $queueTotal; Label = 'SUMMARY_QUEUE' },
        @{ Rel = 'docs\EVIDENCE_REPORT_DETAILED_KO.md'; Pattern = '\uC804\uCCB4\s*\uD56D\uBAA9\s*\uCD1D\uC218:\s*\*\*(\d+)\uAC74\*\*'; Expected = $queueTotal; Label = 'DETAILED_KO_S4_QUEUE'; Optional = $true },
        @{ Rel = 'docs\EVIDENCE_REPORT_KO.md'; Pattern = '`finding_queue\.json`\s*(\d+)\uAC74\s*\uB300\uC7A5'; Expected = $queueTotal; Label = 'SUMMARY_KO_QUEUE'; Optional = $true }
    )
    foreach ($dc in $docChecks) {
        $p = Join-Path $ProjectRoot $dc.Rel
        if (-not (Test-Path -LiteralPath $p -PathType Leaf)) {
            if (-not $dc.Optional) { $docErrors += "$($dc.Label): missing $($dc.Rel)" }
            continue
        }
        $txt = [System.IO.File]::ReadAllText($p, $utf8NoBom)
        $m = [regex]::Match($txt, $dc.Pattern)
        if (-not $m.Success) {
            $docErrors += "$($dc.Label): pattern not found in $($dc.Rel)"
        } else {
            $val = [int]$m.Groups[1].Value
            if ($val -ne $dc.Expected) {
                $docErrors += "$($dc.Label): doc=$val != actual=$($dc.Expected) ($($dc.Rel))"
            }
        }
    }
    $detPath = Join-Path $ProjectRoot 'docs\EVIDENCE_REPORT_DETAILED.md'
    if (Test-Path -LiteralPath $detPath -PathType Leaf) {
        $detTxt = [System.IO.File]::ReadAllText($detPath, $utf8NoBom)
        $rm = [regex]::Match($detTxt, '\u5168 AI \u76E3\u67FB\u5B9F\u884C\u30C7\u30A3\u30EC\u30AF\u30C8\u30EA\u7DCF\u6570:\s*\*\*(\d+)\*\*')
        if ($rm.Success) {
            $docRuns = [int]$rm.Groups[1].Value
            if ($runsTotal -lt $docRuns) { $docErrors += "DETAILED_S3_RUNS: actual=$runsTotal < doc=$docRuns" }
            elseif ($runsTotal -gt $docRuns) { Write-Output "DOCS_SYNC_INFO DETAILED_S3_RUNS doc=$docRuns actual=$runsTotal" }
        }
        $sumRow = [regex]::Match($detTxt, '\|\s*\*\*\u5408\u8A08\*\*\s*\|\s*[^\|]+\|\s*\*\*(\d+)\*\*\s*\|\s*\*\*(\d+)\*\*\s*\|\s*\*\*(\d+)\*\*\s*\|\s*\*\*(\d+)\*\*\s*\|\s*\*\*(\d+)\*\*\s*\|\s*\*\*(\d+)\*\*\s*\|')
        if ($sumRow.Success) {
            if ([int]$sumRow.Groups[1].Value -ne $runsTotal) { $docErrors += "DETAILED_S3_TOTAL_RUNS: doc=$($sumRow.Groups[1].Value) != actual=$runsTotal" }
            if ([int]$sumRow.Groups[6].Value -ne $totalRawFindings) { $docErrors += "DETAILED_S3_RAW_FINDINGS: doc=$($sumRow.Groups[6].Value) != actual=$totalRawFindings" }
        }
        $em = [regex]::Match($detTxt, '`?audit/evidence/\*`?:\s*(\d+)\s*\u4EF6')
        if ($em.Success) {
            $docEv = [int]$em.Groups[1].Value
            if ($evidenceTotal -lt $docEv) { $docErrors += "DETAILED_S5_EVIDENCE: actual=$evidenceTotal < doc=$docEv" }
            elseif ($evidenceTotal -gt $docEv) { Write-Output "DOCS_SYNC_INFO DETAILED_S5_EVIDENCE doc=$docEv actual=$evidenceTotal" }
        }
    }
    $detKoPath = Join-Path $ProjectRoot 'docs\EVIDENCE_REPORT_DETAILED_KO.md'
    if (Test-Path -LiteralPath $detKoPath -PathType Leaf) {
        $detKoTxt = [System.IO.File]::ReadAllText($detKoPath, $utf8NoBom)
        $sumKoRow = [regex]::Match($detKoTxt, '\|\s*\*\*\uD569\uACC4\*\*\s*\|\s*[^\|]+\|\s*\*\*(\d+)\*\*\s*\|\s*\*\*(\d+)\*\*\s*\|\s*\*\*(\d+)\*\*\s*\|\s*\*\*(\d+)\*\*\s*\|\s*\*\*(\d+)\*\*\s*\|\s*\*\*(\d+)\*\*\s*\|')
        if ($sumKoRow.Success) {
            if ([int]$sumKoRow.Groups[1].Value -ne $runsTotal) { $docErrors += "DETAILED_KO_S3_TOTAL_RUNS: doc=$($sumKoRow.Groups[1].Value) != actual=$runsTotal" }
            if ([int]$sumKoRow.Groups[6].Value -ne $totalRawFindings) { $docErrors += "DETAILED_KO_S3_RAW_FINDINGS: doc=$($sumKoRow.Groups[6].Value) != actual=$totalRawFindings" }
        }
    }
    $manifestPath = Join-Path $ProjectRoot 'project_manifest.json'
    $qaProfilePath = Join-Path $ProjectRoot 'qa-profile.json'
    if ((Test-Path -LiteralPath $manifestPath -PathType Leaf) -and (Test-Path -LiteralPath $qaProfilePath -PathType Leaf)) {
        $pm = ([System.IO.File]::ReadAllText($manifestPath, $utf8NoBom)) | ConvertFrom-Json
        $qp = ([System.IO.File]::ReadAllText($qaProfilePath, $utf8NoBom)) | ConvertFrom-Json
        if ($pm.ai_endpoints.qwen.model -ne $qp.models.qwen_model) {
            $docErrors += "MODEL_MISMATCH: project_manifest=$($pm.ai_endpoints.qwen.model) != qa-profile=$($qp.models.qwen_model)"
        }
        foreach ($pt in @($pm.governance.proof_tests)) {
            $ptPath = Join-Path $ProjectRoot ([string]$pt)
            if (-not (Test-Path -LiteralPath $ptPath -PathType Leaf)) {
                $docErrors += "PROOF_TEST_MISSING: $pt"
            }
        }
    }
    if ($docErrors.Count -gt 0) {
        throw ("DOCS_CHECK_FAILED: " + ($docErrors -join '; '))
    }
    Write-Output "DOCS_CHECK_OK QUEUE=$queueTotal RUNS=$runsTotal EVIDENCE=$evidenceTotal RAW=$totalRawFindings"
}
