[CmdletBinding()]
param(
    [switch]$ServicesOnly,
    [ValidatePattern('^192\.168\.\d{1,3}\.\d{1,3}$')][string]$LanAddress
)

$ErrorActionPreference = 'Stop'
$root = (Resolve-Path -LiteralPath (Join-Path $PSScriptRoot '..')).Path
$state = Join-Path $PSScriptRoot '.local-session'
$compose = Join-Path $PSScriptRoot 'docker-compose.yml'
$project = Join-Path $root 'apps/miniapp/target/phone-preview'
$relay = Join-Path $PSScriptRoot 'phone-preview.cjs'
$pidFile = Join-Path $state 'phone-preview.pid'
$port = 18081

function Get-ListeningPid([string]$Address) {
    $endpoint = [regex]::Escape(('{0}:{1}' -f $Address, $port))
    $line = netstat.exe -ano -p tcp | Select-String "^\s*TCP\s+$endpoint\s+\S+\s+LISTENING\s+(\d+)\s*$" | Select-Object -First 1
    if ($line) { return [int]$line.Matches[0].Groups[1].Value }
}

function Start-PhoneRelay([string]$Address, [int]$Prefix) {
    $listenerPid = Get-ListeningPid $Address
    if ($listenerPid) {
        $listener = Get-CimInstance Win32_Process -Filter "ProcessId=$listenerPid"
        $arguments = [regex]::Escape("$Address $Prefix $port")
        $absoluteScript = [regex]::Escape($relay)
        $recordedPid = Get-Content -LiteralPath $pidFile -ErrorAction SilentlyContinue
        $matchesScript = $listener.CommandLine -match ('\s"?' + $absoluteScript + '"?\s+' + $arguments + '\s*$')
        $matchesPrevious = ($recordedPid -eq "$listenerPid") -and
            ($listener.CommandLine -match ('\s"?deploy[/\\]phone-preview\.cjs"?\s+' + $arguments + '\s*$'))
        if ($listener.Name -ne 'node.exe' -or (-not $matchesScript -and -not $matchesPrevious)) {
            throw "Preview port $port is already used by PID $listenerPid. Check that process before retrying."
        }
        Write-Host "Reusing phone preview proxy (PID $listenerPid)."
    } else {
        $node = (Get-Command node.exe -CommandType Application).Source
        $start = @{
            FilePath = $node
            ArgumentList = ('"{0}" {1} {2} {3}' -f $relay, $Address, $Prefix, $port)
            WorkingDirectory = $root
            WindowStyle = 'Hidden'
            PassThru = $true
            RedirectStandardOutput = Join-Path $state 'phone-preview.stdout.log'
            RedirectStandardError = Join-Path $state 'phone-preview.stderr.log'
        }
        $process = Start-Process @start
        $deadline = (Get-Date).AddSeconds(10)
        do {
            Start-Sleep -Milliseconds 200
            $process.Refresh()
            if ($process.HasExited) { break }
            $listenerPid = Get-ListeningPid $Address
        } until ($listenerPid -or (Get-Date) -ge $deadline)
        if ($process.HasExited -or $listenerPid -ne $process.Id) {
            throw "Phone preview proxy failed to listen. See $state\phone-preview.stderr.log."
        }
        Write-Host "Started phone preview proxy (PID $listenerPid)."
    }
    Set-Content -LiteralPath $pidFile -Value $listenerPid -Encoding Ascii
}

function Export-PhonePreview([string]$Api) {
    $cli = Get-Command cli.bat -CommandType Application -ErrorAction SilentlyContinue
    if (-not $cli) { throw 'Add WeChat DevTools cli.bat to PATH to generate a preview QR code.' }

    $buildEnv = @{
        TODAYEAT_MINIAPP_API_BASE = $Api
        TODAYEAT_MINIAPP_APP_ID = 'wx3d07daa33a436854'
        TODAYEAT_MINIAPP_LOCAL_SESSION = $null
        TODAYEAT_MINIAPP_OUTPUT = 'target/phone-preview'
    }
    $previousEnv = @{}
    foreach ($name in $buildEnv.Keys) {
        $previousEnv[$name] = [Environment]::GetEnvironmentVariable($name)
    }
    try {
        foreach ($name in $buildEnv.Keys) {
            [Environment]::SetEnvironmentVariable($name, $buildEnv[$name])
        }
        if (-not (Test-Path -LiteralPath (Join-Path $root 'node_modules/typescript/bin/tsc'))) {
            npm.cmd ci --no-audit --no-fund
            if ($LASTEXITCODE -ne 0) { throw 'npm ci failed.' }
        }
        npm.cmd run preview:miniapp:phone
        if ($LASTEXITCODE -ne 0) { throw 'Phone preview build failed.' }
    } finally {
        foreach ($name in $previousEnv.Keys) {
            [Environment]::SetEnvironmentVariable($name, $previousEnv[$name])
        }
    }

    $qr = Join-Path $state ("phone-preview-qr-{0}.jpg" -f (Get-Date -Format 'yyyy-MM-dd-HHmmss'))
    & $cli.Source preview --project $project --qr-format image --qr-output $qr
    if ($LASTEXITCODE -ne 0 -or -not (Test-Path -LiteralPath $qr -PathType Leaf) -or (Get-Item -LiteralPath $qr).Length -eq 0) {
        throw 'WeChat DevTools did not export a QR code. Check that it is signed in and its CLI service is enabled.'
    }
    Write-Host "Preview QR code: $qr"
    Invoke-Item -LiteralPath $qr
}

$mutex = [Threading.Mutex]::new($false, 'Local\todayeat-dev-start')
try {
    if (-not $mutex.WaitOne(0)) { throw 'TodayEat is already starting in another window.' }
    Push-Location -LiteralPath $root
    try {
        foreach ($file in '.env.runtime', 'server.jar', 'allowlist.txt') {
            if (-not (Test-Path -LiteralPath (Join-Path $state $file) -PathType Leaf)) {
                throw "Missing $state\$file. Set up the local backend using deploy/start-local-session.ps1 and docs/10-deployment-ops.md first."
            }
        }
        try {
            docker.exe --context desktop-linux info --format '{{.ServerVersion}}' 2>$null | Out-Null
            $dockerReady = $LASTEXITCODE -eq 0
        } catch {
            $dockerReady = $false
        }
        if (-not $dockerReady) {
            Write-Host 'Starting Docker Desktop...'
            docker.exe desktop start --timeout 120
            if ($LASTEXITCODE -ne 0) { throw 'Docker Desktop could not start.' }
        }
        docker.exe --context desktop-linux compose -f $compose up -d --no-recreate --wait --wait-timeout 120 server mysql redis node
        if ($LASTEXITCODE -ne 0) { throw 'The local Docker services did not become healthy.' }

        $addresses = @(Get-NetIPConfiguration | Where-Object { $_.IPv4DefaultGateway -or $LanAddress } |
            ForEach-Object { $_.IPv4Address } |
            Where-Object {
                $_.IPAddress -like '192.168.*' -and $_.PrefixLength -ge 16 -and $_.PrefixLength -le 30 -and
                    (-not $LanAddress -or $_.IPAddress -eq $LanAddress)
            })
        if ($addresses.Count -ne 1) {
            throw 'Connect to a 192.168.x.x network. If several adapters qualify, pass -LanAddress with the IP of the adapter on your phone network.'
        }
        $address = $addresses[0].IPAddress
        Start-PhoneRelay $address $addresses[0].PrefixLength
        $api = 'http://{0}:{1}/api/v1' -f $address, $port
        $sessionJson = '{"code":"local-phone-preview"}' | curl.exe --noproxy '*' --max-time 10 --silent --show-error -H 'Content-Type: application/json' --data-binary '@-' "$api/sessions"
        if ($LASTEXITCODE -ne 0) { throw "The phone preview proxy could not be reached at $api." }
        $sessionCode = ($sessionJson | ConvertFrom-Json).code
        if ($sessionCode -ne 'OK') { throw "Phone preview session failed: $sessionCode." }

        Write-Host "Backend healthy. Phone preview session OK at $api."
        if (-not $ServicesOnly) { Export-PhonePreview $api }
    } finally {
        Pop-Location
        $mutex.ReleaseMutex()
    }
} finally {
    $mutex.Dispose()
}
