param(
    [Parameter(Mandatory = $true)][string]$CohortStartUtc,
    [Parameter(Mandatory = $true)][string]$CohortEndUtc,
    [Parameter(Mandatory = $true)][string]$ObserveEndUtc,
    [Parameter(Mandatory = $true)][string]$Approval,
    [Parameter(Mandatory = $true)][string]$Operator,
    [string]$OutputDirectory
)
$ErrorActionPreference = 'Stop'
$root = (Resolve-Path -LiteralPath (Join-Path $PSScriptRoot '..\..\..')).Path
$queryFile = Join-Path $root 'apps\server\src\main\resources\queries\phase1-metrics.sql'
if (-not $OutputDirectory) {
    $OutputDirectory = Join-Path $root 'deploy\.local-session\metrics'
}

function Convert-UtcStamp([string]$value, [string]$name) {
    $parsed = [datetimeoffset]::MinValue
    if (-not [datetimeoffset]::TryParse($value, [ref]$parsed)) {
        throw "$name must be an RFC 3339 UTC timestamp."
    }
    return $parsed.UtcDateTime.ToString('yyyy-MM-dd HH:mm:ss.fff')
}

function Assert-Label([string]$value, [string]$name) {
    if ([string]::IsNullOrWhiteSpace($value) -or $value.Length -gt 80 -or $value -match '[\x00-\x1f]') {
        throw "$name is missing or invalid."
    }
}

Assert-Label $Approval 'Approval'
Assert-Label $Operator 'Operator'
$start = Convert-UtcStamp $CohortStartUtc 'CohortStartUtc'
$end = Convert-UtcStamp $CohortEndUtc 'CohortEndUtc'
$observe = Convert-UtcStamp $ObserveEndUtc 'ObserveEndUtc'
if (-not (Test-Path -LiteralPath $queryFile)) { throw 'Metrics query file is missing.' }

$sql = Get-Content -LiteralPath $queryFile -Raw
$bound = $sql
foreach ($stamp in @($start, $end, $observe)) {
    $index = $bound.IndexOf('?')
    if ($index -lt 0) { throw 'Metrics query is missing a bound parameter.' }
    $bound = $bound.Remove($index, 1).Insert($index, "'$stamp'")
}
if ($bound.Contains('?')) { throw 'Metrics query still has unbound parameters.' }

$raw = $bound | docker exec -i todayeat-mysql sh -c 'export MYSQL_PWD=$MYSQL_ROOT_PASSWORD; exec mysql -uroot -N --batch --raw todayeat'
if ($LASTEXITCODE -ne 0) { throw 'Metrics query failed.' }

New-Item -ItemType Directory -Path $OutputDirectory -Force | Out-Null
$stampName = [datetime]::UtcNow.ToString('yyyyMMddTHHmmssZ')
$csvPath = Join-Path $OutputDirectory "phase1-metrics-$stampName.csv"
$auditPath = Join-Path $OutputDirectory "phase1-metrics-$stampName.audit.txt"
$rows = @('metric,reason,numerator,denominator,rate')
foreach ($line in @($raw)) {
    if ([string]::IsNullOrWhiteSpace($line)) { continue }
    $parts = $line -split "`t"
    if ($parts.Count -lt 5) { throw 'Metrics query returned an unexpected row.' }
    $rate = if ($parts[3] -eq '0' -or [string]::IsNullOrWhiteSpace($parts[4]) -or $parts[4] -eq 'NULL') { '暂无数据' } else { $parts[4] }
    $rows += ('{0},{1},{2},{3},{4}' -f $parts[0], $parts[1], $parts[2], $parts[3], $rate)
}
$rows | Set-Content -LiteralPath $csvPath -Encoding utf8
@(
    "approval=$Approval"
    "operator=$Operator"
    "exportedAtUtc=$([datetime]::UtcNow.ToString('o'))"
    "query=apps/server/src/main/resources/queries/phase1-metrics.sql"
    "cohortStartUtc=$start"
    "cohortEndUtc=$end"
    "observeEndUtc=$observe"
    "rowCount=$($rows.Count - 1)"
    "output=$csvPath"
) | Set-Content -LiteralPath $auditPath -Encoding utf8
Write-Output "exported_rows=$($rows.Count - 1)"
Write-Output "csv=$csvPath"
Write-Output "audit=$auditPath"
