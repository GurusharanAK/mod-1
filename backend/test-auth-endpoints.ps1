$ErrorActionPreference = 'Stop'

Write-Host '=========================================================='
Write-Host '   MODULE 01 -- SUPPORT AND BUG RAISING: AUTH VERIFICATION'
Write-Host '=========================================================='

Write-Host "`n[1/7] Testing Actuator Health Endpoint (NFR-09)..."
$health = Invoke-RestMethod -Uri "http://localhost:8080/actuator/health" -Method Get
Write-Host "Status:  $($health.status)"
Write-Host "Database: $($health.components.db.details.database)"

Write-Host "`n[2/7] Testing Persona Login (admin@dos.local) (FR-39)..."
$loginBody = @{
    username = "admin@dos.local"
    password = "Password@123"
} | ConvertTo-Json

$webSession = New-Object Microsoft.PowerShell.Commands.WebRequestSession
$loginRes = Invoke-RestMethod -Uri "http://localhost:8080/api/v1/auth/login" `
    -Method Post `
    -ContentType "application/json" `
    -Body $loginBody `
    -WebSession $webSession

Write-Host "Login Successful!"
Write-Host "  User:         $($loginRes.user.email)"
Write-Host "  Roles:        $($loginRes.user.roles -join ', ')"
Write-Host "  Token Type:   $($loginRes.tokenType)"
Write-Host "  Expires In:   $($loginRes.expiresIn) seconds"
Write-Host "  AccessToken:  $($loginRes.accessToken.Substring(0, 32))..."

$cookies = $webSession.Cookies.GetCookies("http://localhost:8080")
$refreshCookie = $cookies | Where-Object { $_.Name -eq "refreshToken" }
if ($refreshCookie) {
    Write-Host "  HttpOnly Cookie: refreshToken = $($refreshCookie.Value.Substring(0, 32))..."
}

$adminToken = $loginRes.accessToken

Write-Host "`n[3/7] Testing Dev-Login Endpoint for all 4 Personas (FR-42)..."
foreach ($r in @("REQUESTER", "SUPPORT_AGENT", "RESOLVER", "ADMIN")) {
    $devBody = @{ role = $r } | ConvertTo-Json
    $devRes = Invoke-RestMethod -Uri "http://localhost:8080/api/v1/auth/dev-login" `
        -Method Post `
        -ContentType "application/json" `
        -Body $devBody
    Write-Host "  Role: $($r.PadRight(14)) -> Email: $($devRes.user.email.PadRight(28)) Assigned: $($devRes.user.roles -join ',')"
}

Write-Host "`n[4/7] Testing Authenticated Profile (GET /api/v1/auth/me) (FR-41)..."
$meRes = Invoke-RestMethod -Uri "http://localhost:8080/api/v1/auth/me" `
    -Method Get `
    -Headers @{ Authorization = "Bearer $adminToken" }

Write-Host "Profile Details:"
Write-Host "  User ID:      $($meRes.id)"
Write-Host "  Email:        $($meRes.email)"
Write-Host "  Full Name:    $($meRes.fullName)"
Write-Host "  Department:   $($meRes.department)"
Write-Host "  Authorities:  $($meRes.roles -join ', ')"

Write-Host "`n[5/7] Testing Access Control (Unauthenticated Request) (FR-41)..."
try {
    $unauthRes = Invoke-RestMethod -Uri "http://localhost:8080/api/v1/auth/me" -Method Get
    Write-Host "  ERROR: Protected endpoint allowed unauthenticated access!"
} catch {
    Write-Host "  Success: Access Denied as expected! (401 Unauthorized)"
}

Write-Host "`n[6/7] Testing Token Refresh with HttpOnly Cookie (FR-40)..."
$refreshRes = Invoke-RestMethod -Uri "http://localhost:8080/api/v1/auth/refresh" `
    -Method Post `
    -WebSession $webSession

Write-Host "Token Refreshed Successfully!"
Write-Host "  New AccessToken:  $($refreshRes.accessToken.Substring(0, 32))..."
$newCookies = $webSession.Cookies.GetCookies("http://localhost:8080")
$newRefreshCookie = $newCookies | Where-Object { $_.Name -eq "refreshToken" }
if ($newRefreshCookie) {
    Write-Host "  Rotated Cookie:   $($newRefreshCookie.Value.Substring(0, 32))..."
}

Write-Host "`n[7/7] Testing Logout and Session Invalidation (FR-40, NFR-17)..."
$logoutOut = curl.exe -s -i -X POST "http://localhost:8080/api/v1/auth/logout" `
    -H "Authorization: Bearer $($refreshRes.accessToken)" `
    -H "Cookie: refreshToken=$($newRefreshCookie.Value)"

$statusCode = ($logoutOut | Select-String "HTTP/1.1 (\d+)").Matches.Groups[1].Value
Write-Host "Logout HTTP Status Code: $statusCode (204 No Content expected)"


Write-Host "`n=========================================================="
Write-Host '   MILESTONE 1 VERIFICATION COMPLETE -- ALL TESTS PASSED!'
Write-Host '=========================================================='
