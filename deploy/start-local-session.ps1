param([ValidateSet('approved', 'denied')][string]$MiniappSession = 'approved')
$ErrorActionPreference = 'Stop'
$root = (Resolve-Path -LiteralPath (Join-Path $PSScriptRoot '..')).Path
$state = Join-Path $PSScriptRoot '.local-session'
$compose = Join-Path $PSScriptRoot 'docker-compose.local-session.yml'
$api = 'http://127.0.0.1:18080/api/v1'
$db = 'todayeat_phase1_local'

function Assert-NativeSuccess($message) {
    if ($LASTEXITCODE -ne 0) { throw $message }
}

function New-KeyBytes {
    $bytes = New-Object byte[] 32
    $rng = [Security.Cryptography.RandomNumberGenerator]::Create()
    try { $rng.GetBytes($bytes) } finally { $rng.Dispose() }
    return ,$bytes
}

function Invoke-LocalDb($sql) {
    $output = $sql | docker exec -i todayeat-mysql sh -c 'export MYSQL_PWD=$MYSQL_ROOT_PASSWORD; exec mysql -uroot -NB'
    Assert-NativeSuccess 'MySQL did not complete the local session setup.'
    return $output
}

$mysqlState = docker inspect --format '{{.State.Health.Status}}' todayeat-mysql
Assert-NativeSuccess 'Existing todayeat-mysql was not found.'
if ($mysqlState -ne 'healthy') { throw 'Existing todayeat-mysql is not healthy.' }

New-Item -ItemType Directory -Path $state -Force | Out-Null
$runtimeFile = Join-Path $state '.env.runtime'
$migrationFile = Join-Path $state '.env.migration'
$allowlist = Join-Path $state 'allowlist.txt'
if ((Test-Path -LiteralPath $runtimeFile) -ne (Test-Path -LiteralPath $migrationFile)) {
    throw 'Local session state is incomplete. Preserve the database and recover existing local configuration.'
}

if (-not (Test-Path -LiteralPath $runtimeFile)) {
    $existing = Invoke-LocalDb @"
SELECT COUNT(*) FROM information_schema.schemata WHERE schema_name='$db';
SELECT COUNT(*) FROM mysql.user WHERE User IN ('phase1_local_run','phase1_local_migrate');
"@
    if ($existing.Count -ne 2 -or $existing[0] -ne '0' -or $existing[1] -ne '0') {
        throw 'The local database or dedicated users already exist. Preserve them and recover existing local configuration.'
    }
    $lookup = [Convert]::ToBase64String((New-KeyBytes))
    $runtimePassword = [Convert]::ToBase64String((New-KeyBytes))
    $migrationPassword = [Convert]::ToBase64String((New-KeyBytes))
    $localAppSecret = [Convert]::ToBase64String((New-KeyBytes))
    $jdbc = "jdbc:mysql://todayeat-mysql:3306/${db}?allowPublicKeyRetrieval=true&sslMode=DISABLED"
    @(
        "TODAYEAT_DB_URL=$jdbc"
        'TODAYEAT_DB_USER=phase1_local_run'
        "TODAYEAT_DB_PASSWORD=$runtimePassword"
        'TODAYEAT_WX_APP_ID=todayeat-local'
        "TODAYEAT_WX_APP_SECRET=$localAppSecret"
        "TODAYEAT_OPENID_LOOKUP_KEYS=1:$lookup"
        'TODAYEAT_OPENID_LOOKUP_WRITE_VERSION=1'
    ) | Set-Content -LiteralPath $runtimeFile -Encoding ascii
    @(
        "TODAYEAT_DB_URL=$jdbc"
        'TODAYEAT_DB_USER=phase1_local_migrate'
        "TODAYEAT_DB_PASSWORD=$migrationPassword"
        'TODAYEAT_SEED_AUTHOR=Local synthetic fixture'
        'TODAYEAT_SEED_LICENSE_NOTE=Local synthetic verification'
    ) | Set-Content -LiteralPath $migrationFile -Encoding ascii
}
$runtime = ConvertFrom-StringData (Get-Content -LiteralPath $runtimeFile -Raw)
$migration = ConvertFrom-StringData (Get-Content -LiteralPath $migrationFile -Raw)
foreach ($password in $runtime.TODAYEAT_DB_PASSWORD, $migration.TODAYEAT_DB_PASSWORD) {
    if ($password -notmatch '^[A-Za-z0-9+/]{43}=$') { throw 'Unexpected local credential format.' }
}
Invoke-LocalDb @"
CREATE DATABASE IF NOT EXISTS $db CHARACTER SET utf8mb4 COLLATE utf8mb4_bin;
CREATE USER IF NOT EXISTS 'phase1_local_run'@'%' IDENTIFIED BY '$($runtime.TODAYEAT_DB_PASSWORD)';
CREATE USER IF NOT EXISTS 'phase1_local_migrate'@'%' IDENTIFIED BY '$($migration.TODAYEAT_DB_PASSWORD)';
GRANT SELECT, INSERT, UPDATE ON $db.* TO 'phase1_local_run'@'%';
GRANT SELECT, INSERT, UPDATE, CREATE, CREATE TEMPORARY TABLES ON $db.* TO 'phase1_local_migrate'@'%';
"@
if (-not (Test-Path -LiteralPath $allowlist)) {
    New-Item -ItemType File -Path $allowlist | Out-Null
}
docker run --rm --mount "type=bind,source=$root,target=/workspace" -v todayeat-dev_maven-repo:/root/.m2 -w /workspace/apps/server maven:3.9-eclipse-temurin-21 sh ./mvnw -B -ntp -Plocal-session clean package
Assert-NativeSuccess 'The local backend build failed.'
Copy-Item -LiteralPath (Join-Path $root 'apps/server/target/local-session/todayeat-server-0.1.0-SNAPSHOT.jar') -Destination (Join-Path $state 'server.jar') -Force
foreach ($action in 'migrate', 'seed') {
    docker run --rm --network todayeat-dev_todayeat --env-file $migrationFile --mount "type=bind,source=$state,target=/local,readonly" maven:3.9-eclipse-temurin-21 java -jar /local/server.jar $action
    Assert-NativeSuccess "Local database action failed: $action."
}

docker compose -f $compose up -d --force-recreate --wait --wait-timeout 90
Assert-NativeSuccess 'The local session server could not start.'
try {
    Invoke-RestMethod "$api/sessions" -Method Post -ContentType 'application/json' -Body '{"code":"local-approved"}' | Out-Null
} catch {
    if (-not $_.Exception.Response -or [int]$_.Exception.Response.StatusCode -ne 403) { throw }
}
$hmac = [Security.Cryptography.HMACSHA256]::new([Convert]::FromBase64String($runtime.TODAYEAT_OPENID_LOOKUP_KEYS.Substring(2)))
try {
    $bytes = $hmac.ComputeHash([Text.Encoding]::UTF8.GetBytes("todayeat-local`nlocal-session-approved"))
} finally {
    $hmac.Dispose()
}
$lookupHex = [BitConverter]::ToString($bytes).Replace('-', '')
$account = Invoke-LocalDb "SELECT BIN_TO_UUID(id) FROM todayeat_phase1_local.account WHERE app_id='todayeat-local' AND lookup_key_version=1 AND openid_lookup=UNHEX('$lookupHex');"
if ($account -isnot [string] -or $account -notmatch '^[a-f0-9-]{36}$') {
    throw 'The synthetic account could not be identified.'
}
$pendingFile = Join-Path $state 'allowlist.next'
Set-Content -LiteralPath $pendingFile -Value $account -Encoding ascii
[IO.File]::Replace($pendingFile, $allowlist, (Join-Path $state 'allowlist.previous'))

docker run --rm --mount "type=bind,source=$root,target=/workspace" -v todayeat-dev_npm-cache:/root/.npm -e "TODAYEAT_MINIAPP_API_BASE=$api" -e "TODAYEAT_MINIAPP_LOCAL_SESSION=$MiniappSession" -w /workspace node:22-bookworm-slim sh -ec 'npm ci --no-audit --no-fund; npm run build:miniapp'
Assert-NativeSuccess 'The local miniapp build failed.'
& (Join-Path $PSScriptRoot 'test-local-session.ps1')
