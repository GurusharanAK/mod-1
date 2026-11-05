# Milestone 6 — Tamper-Evident Audit Trail & Dynamic Admin Configuration
# Live Verification Script (test-milestone6.ps1)
# Traceability: FR-14, FR-26, FR-38, FR-41, NFR-06, NFR-11

$BASE = "http://localhost:8080/api/v1"

function Invoke-Api {
    param($Method, $Url, $Body, $Token)
    $h = @{ "Content-Type" = "application/json" }
    if ($Token) { $h["Authorization"] = "Bearer $Token" }
    try {
        if ($Body) {
            $tmp = "$env:TEMP\dos_admin_body.json"
            $Body | Set-Content -Path $tmp -Encoding UTF8
            return Invoke-RestMethod -Method $Method -Uri $Url -Headers $h -Body (Get-Content $tmp -Raw)
        } else {
            return Invoke-RestMethod -Method $Method -Uri $Url -Headers $h
        }
    } catch {
        $status = $_.Exception.Response.StatusCode.value__
        Write-Host "  HTTP $status - $($_.Exception.Message)" -ForegroundColor Yellow
        return @{ _statusCode = $status; _error = $_.Exception.Message }
    }
}

function Pass($msg) { Write-Host "  [PASS] $msg" -ForegroundColor Green }
function Fail($msg) { Write-Host "  [FAIL] $msg" -ForegroundColor Red }
function Section($msg) { Write-Host "`n=== $msg ===" -ForegroundColor Cyan }

# ──────────────────────────────────────────────────────────────────────────────
Section "STEP 1: Authenticate personas"
# ──────────────────────────────────────────────────────────────────────────────
$adminLogin = Invoke-Api POST "$BASE/auth/login" '{"username":"admin","password":"Password@123"}'
$adminToken = $adminLogin.accessToken
if ($adminToken) { Pass "Admin authenticated" } else { Fail "Admin login failed"; exit 1 }

$agentLogin = Invoke-Api POST "$BASE/auth/login" '{"username":"agent","password":"Password@123"}'
$agentToken = $agentLogin.accessToken
if ($agentToken) { Pass "Agent authenticated" } else { Fail "Agent login failed"; exit 1 }

$reqLogin = Invoke-Api POST "$BASE/auth/login" '{"username":"requester","password":"Password@123"}'
$reqToken = $reqLogin.accessToken
if ($reqToken) { Pass "Requester authenticated" } else { Fail "Requester login failed"; exit 1 }

# ──────────────────────────────────────────────────────────────────────────────
Section "STEP 2: FR-38 — Retrieve system configurations"
# ──────────────────────────────────────────────────────────────────────────────
$configs = Invoke-Api GET "$BASE/admin/configs" $null $adminToken
if ($configs -and $configs.Count -gt 0) {
    Pass "Retrieved $($configs.Count) system configurations"
} else {
    Fail "Could not retrieve system configurations"
}

# ──────────────────────────────────────────────────────────────────────────────
Section "STEP 3: FR-38 — Dynamically update runtime configuration"
# ──────────────────────────────────────────────────────────────────────────────
$updateBody = '{"configValue":"10","reason":"Temporary increase for quarterly compliance drive"}'
$updatedConfig = Invoke-Api PUT "$BASE/admin/configs/attachment.max-count" $updateBody $adminToken
if ($updatedConfig.configValue -eq "10") {
    Pass "Configuration attachment.max-count updated to 10 by $($updatedConfig.updatedBy)"
} else {
    Fail "Failed to update configuration"
}

# ──────────────────────────────────────────────────────────────────────────────
Section "STEP 4: FR-38 — Dynamically register new resolver department"
# ──────────────────────────────────────────────────────────────────────────────
$deptCode = "SECURITY_OPS_" + (Get-Random -Minimum 100 -Maximum 999)
$deptBody = @"
{
    "code": "$deptCode",
    "name": "Security Operations Center",
    "description": "SOC alert triaging and active intrusion defense"
}
"@
$newDept = Invoke-Api POST "$BASE/admin/departments" $deptBody $adminToken
if ($newDept.code -eq $deptCode) {
    Pass "Department created: $($newDept.name) (Code: $($newDept.code), Active: $($newDept.isActive))"
} else {
    Fail "Failed to create department"
}

# ──────────────────────────────────────────────────────────────────────────────
Section "STEP 5: FR-14/FR-38 — Add calendar holiday"
# ──────────────────────────────────────────────────────────────────────────────
$holidayBody = @"
{
    "calendarId": 1,
    "holidayDate": "2026-11-26",
    "holidayName": "Thanksgiving Holiday"
}
"@
$newHoliday = Invoke-Api POST "$BASE/admin/calendars/holidays" $holidayBody $adminToken
if ($newHoliday.holidayName -eq "Thanksgiving Holiday") {
    Pass "Holiday added: $($newHoliday.holidayName) on $($newHoliday.holidayDate)"
} else {
    Fail "Failed to add calendar holiday"
}

# ──────────────────────────────────────────────────────────────────────────────
Section "STEP 6: FR-26 — Query cryptographic audit trail"
# ──────────────────────────────────────────────────────────────────────────────
$auditLogs = Invoke-Api GET "$BASE/admin/audit-logs" $null $adminToken
if ($auditLogs.content -and $auditLogs.content.Count -gt 0) {
    Pass "Audit logs queried: $($auditLogs.totalElements) total entries found in audit trail"
    $latest = $auditLogs.content[0]
    Write-Host "  Latest entry: [ID: $($latest.id)] $($latest.action) on $($latest.entityType) ($($latest.entityId))" -ForegroundColor Gray
} else {
    Fail "No audit log entries returned"
}

# ──────────────────────────────────────────────────────────────────────────────
Section "STEP 7: NFR-06 — Verify cryptographic SHA-256 hash chain integrity"
# ──────────────────────────────────────────────────────────────────────────────
$verification = Invoke-Api POST "$BASE/admin/audit-logs/verify" $null $adminToken
if ($verification.isChainValid -eq $true) {
    Pass "Cryptographic hash chain is VALID across $($verification.verifiedEntries) entries: $($verification.message)"
} else {
    Fail "Cryptographic hash chain is BROKEN at ID $($verification.brokenAtId): $($verification.message)"
}

# ──────────────────────────────────────────────────────────────────────────────
Section "STEP 8: FR-41 — Enforce RBAC security on admin endpoints"
# ──────────────────────────────────────────────────────────────────────────────
$agentReject = Invoke-Api PUT "$BASE/admin/configs/attachment.max-count" $updateBody $agentToken
if ($agentReject._statusCode -eq 403) {
    Pass "Support agent correctly forbidden (HTTP 403) from updating system configurations"
} else {
    Fail "RBAC violation: support agent was not rejected with 403"
}

$reqReject = Invoke-Api POST "$BASE/admin/audit-logs/verify" $null $reqToken
if ($reqReject._statusCode -eq 403) {
    Pass "Requester correctly forbidden (HTTP 403) from triggering audit chain verification"
} else {
    Fail "RBAC violation: requester was not rejected with 403"
}

Section "ALL MILESTONE 6 CHECKS COMPLETED"
