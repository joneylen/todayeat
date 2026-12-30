$ErrorActionPreference = 'Stop'
Add-Type -AssemblyName System.Net.Http
$hostUrl = 'http://127.0.0.1:18080'
$health = Invoke-RestMethod "$hostUrl/actuator/health"
if ($health.status -ne 'UP') { throw 'Backend health is not UP.' }
Write-Output 'GET /actuator/health -> UP'

$client = [Net.Http.HttpClient]::new()
$client.Timeout = [TimeSpan]::FromSeconds(10)
try {
    foreach ($case in @(
        @{ Case = 'local-approved'; Status = 200; Code = 'OK' }
        @{ Case = 'local-denied'; Status = 403; Code = 'INTERNAL_ACCESS_DENIED' }
        @{ Case = 'local-invalid'; Status = 401; Code = 'LOGIN_CODE_INVALID' }
    )) {
        $body = @{ code = $case.Case } | ConvertTo-Json -Compress
        $content = [Net.Http.StringContent]::new($body, [Text.Encoding]::UTF8, 'application/json')
        try {
            $response = $client.PostAsync("$hostUrl/api/v1/sessions", $content).GetAwaiter().GetResult()
            try {
                $status = [int]$response.StatusCode
                $payload = $response.Content.ReadAsStringAsync().GetAwaiter().GetResult() | ConvertFrom-Json
            } finally {
                $response.Dispose()
            }
        } finally {
            $content.Dispose()
        }
        if ($status -ne $case.Status -or $payload.code -ne $case.Code) {
            throw "Unexpected session result for $($case.Case): HTTP $status $($payload.code)."
        }
        if (($case.Status -eq 200 -and (-not $payload.data.token -or -not $payload.data.expiresAt)) -or
                ($case.Status -ne 200 -and $null -ne $payload.data)) {
            throw "Unexpected session credential response for $($case.Case)."
        }
        Write-Output "POST /api/v1/sessions ($($case.Case)) -> HTTP $status $($payload.code)"
    }
} finally {
    $client.Dispose()
}
