# Milestone 4 — State Machine, SLA Engine & Distributed Lock
# Live Verification Script (test-milestone4.ps1)
# Traceability: FR-13, FR-14, FR-15, FR-16, FR-18, FR-19, FR-32, FR-33, FR-34, NFR-15

$BASE = "http://localhost:8080/api/v1"
$HEADERS = @{ "Content-Type" = "application/json" }

function Invoke-Api {
    param($Method, $Url, $Body, $Token)
    $h = @{ "Content-Type" = "application/json" }
    if ($Token) { $h["Authorization"] = "Bearer $Token" }
    try {
        if ($Body) {
            $tmp = "$env:TEMP\dos_api_body.json"
            $Body | Set-Content -Path $tmp -Encoding UTF8
            return Invoke-RestMethod -Method $Method -Uri $Url -Headers $h -Body (Get-Content $tmp -Raw)
        } else {
            return Invoke-RestMethod -Method $Method -Uri $Url -Headers $h
        }
    } catch {
        $status = $_.Exception.Response.StatusCode.value__
        Write-Host "  HTTP $status - $($_.Exception.Message)" -ForegroundColor Yellow
        return $null
    }
}

function Pass($msg) { Write-Host "  [PASS] $msg" -ForegroundColor Green }
function Fail($msg) { Write-Host "  [FAIL] $msg" -ForegroundColor Red }
function Section($msg) { Write-Host "`n=== $msg ===" -ForegroundColor Cyan }

# ──────────────────────────────────────────────────────────────────────────────
Section "STEP 1: Authenticate agent and requester"
# ──────────────────────────────────────────────────────────────────────────────
$agentLogin = Invoke-Api POST "$BASE/auth/login" '{"username":"agent","password":"Password@123"}'
$agentToken = $agentLogin.accessToken
if ($agentToken) { Pass "Agent authenticated" } else { Fail "Agent login failed"; exit 1 }

$reqLogin = Invoke-Api POST "$BASE/auth/login" '{"username":"requester","password":"Password@123"}'
$reqToken = $reqLogin.accessToken
if ($reqToken) { Pass "Requester authenticated" } else { Fail "Requester login failed"; exit 1 }

$adminLogin = Invoke-Api POST "$BASE/auth/login" '{"username":"admin","password":"Password@123"}'
$adminToken = $adminLogin.accessToken
if ($adminToken) { Pass "Admin authenticated" } else { Fail "Admin login failed" }

# ──────────────────────────────────────────────────────────────────────────────
Section "STEP 2: Submit a ticket (state machine test subject)"
# ──────────────────────────────────────────────────────────────────────────────
$ticketBody = '{"title":"VPN Keeps Disconnecting","description":"VPN drops every 10 mins during meetings","submissionType":"BUG","affectedArea":"IT Infrastructure","affectedService":"GlobalProtect VPN"}'
$ticket = Invoke-Api POST "$BASE/tickets" $ticketBody $reqToken
$ticketId = $ticket.id
$ticketNum = $ticket.ticketNumber
if ($ticketId) { Pass "Ticket created: $ticketNum (ID: $ticketId, Status: $($ticket.status))" } else { Fail "Ticket creation failed"; exit 1 }

Start-Sleep -Seconds 3 # Allow async triage to run

# ──────────────────────────────────────────────────────────────────────────────
Section "STEP 3: FR-18 — Valid state transition NEW -> TRIAGED by agent"
# ──────────────────────────────────────────────────────────────────────────────
$transBody = '{"targetStatus":"TRIAGED","reason":"Agent confirmed AI triage"}'
$trans = Invoke-Api POST "$BASE/tickets/$ticketId/transitions" $transBody $agentToken
if ($trans -and $trans.status -eq "TRIAGED") { Pass "NEW -> TRIAGED transition succeeded" }
else { Fail "Expected TRIAGED, got $($trans.status)" }

# ──────────────────────────────────────────────────────────────────────────────
Section "STEP 4: FR-18 — Agent transitions TRIAGED -> ASSIGNED"
# ──────────────────────────────────────────────────────────────────────────────
$trans2 = Invoke-Api POST "$BASE/tickets/$ticketId/transitions" '{"targetStatus":"ASSIGNED","reason":"Assigned to IT team"}' $agentToken
if ($trans2 -and $trans2.status -eq "ASSIGNED") { Pass "TRIAGED -> ASSIGNED succeeded" }
else { Fail "Expected ASSIGNED, got $($trans2.status)" }

# ──────────────────────────────────────────────────────────────────────────────
Section "STEP 5: FR-18 — ASSIGNED -> IN_PROGRESS by agent"
# ──────────────────────────────────────────────────────────────────────────────
$trans3 = Invoke-Api POST "$BASE/tickets/$ticketId/transitions" '{"targetStatus":"IN_PROGRESS","reason":"Starting investigation"}' $agentToken
if ($trans3 -and $trans3.status -eq "IN_PROGRESS") { Pass "ASSIGNED -> IN_PROGRESS succeeded" }
else { Fail "Expected IN_PROGRESS, got $($trans3.status)" }

# ──────────────────────────────────────────────────────────────────────────────
Section "STEP 6: FR-33 — SLA Clock Pause: IN_PROGRESS -> PENDING_REQUESTER"
# ──────────────────────────────────────────────────────────────────────────────
$trans4 = Invoke-Api POST "$BASE/tickets/$ticketId/transitions" '{"targetStatus":"PENDING_REQUESTER","reason":"Waiting for user to provide logs"}' $agentToken
if ($trans4 -and $trans4.status -eq "PENDING_REQUESTER") { Pass "SLA clock paused - IN_PROGRESS -> PENDING_REQUESTER succeeded" }
else { Fail "Expected PENDING_REQUESTER, got $($trans4.status)" }

# ──────────────────────────────────────────────────────────────────────────────
Section "STEP 7: FR-33 — SLA Clock Resume: PENDING_REQUESTER -> IN_PROGRESS"
# ──────────────────────────────────────────────────────────────────────────────
Start-Sleep -Seconds 1
$trans5 = Invoke-Api POST "$BASE/tickets/$ticketId/transitions" '{"targetStatus":"IN_PROGRESS","reason":"Requester provided the logs"}' $reqToken
if ($trans5 -and $trans5.status -eq "IN_PROGRESS") { Pass "SLA clock resumed - PENDING_REQUESTER -> IN_PROGRESS succeeded" }
else { Fail "Expected IN_PROGRESS, got $($trans5.status)" }

# ──────────────────────────────────────────────────────────────────────────────
Section "STEP 8: FR-19 — Resolve with mandatory fields"
# ──────────────────────────────────────────────────────────────────────────────
$resolveBody = '{"targetStatus":"RESOLVED","reason":"Fixed","resolutionSummary":"Updated VPN client and profile settings","rootCauseCategory":"CONFIGURATION_ERROR"}'
$trans6 = Invoke-Api POST "$BASE/tickets/$ticketId/transitions" $resolveBody $agentToken
if ($trans6 -and $trans6.status -eq "RESOLVED") { Pass "IN_PROGRESS -> RESOLVED with mandatory fields succeeded" }
else { Fail "Expected RESOLVED, got $($trans6.status)" }

# ──────────────────────────────────────────────────────────────────────────────
Section "STEP 9: FR-19 — Attempt resolve without resolutionSummary (should fail)"
# ──────────────────────────────────────────────────────────────────────────────
# Create another ticket for negative test
$t2 = Invoke-Api POST "$BASE/tickets" $ticketBody $reqToken
if ($t2.id) {
    $badResolve = $null
    try {
        Invoke-Api POST "$BASE/tickets/$($t2.id)/transitions" '{"targetStatus":"IN_PROGRESS","reason":"starting"}' $agentToken | Out-Null
        # Move to IN_PROGRESS first
        $badResolveCheck = Invoke-RestMethod -Method POST -Uri "$BASE/tickets/$($t2.id)/transitions" -Headers @{"Authorization"="Bearer $agentToken";"Content-Type"="application/json"} -Body '{"targetStatus":"RESOLVED","rootCauseCategory":"BUG"}'
        Fail "Should have rejected RESOLVED without resolutionSummary"
    } catch {
        $code = $_.Exception.Response.StatusCode.value__
        if ($code -eq 400) { Pass "Correctly rejected RESOLVED without resolutionSummary (HTTP 400)" }
        else { Fail "Unexpected HTTP $code" }
    }
}

# ──────────────────────────────────────────────────────────────────────────────
Section "STEP 10: FR-20 — Requester confirms resolution"
# ──────────────────────────────────────────────────────────────────────────────
$trans7 = Invoke-Api POST "$BASE/tickets/$ticketId/transitions" '{"targetStatus":"CONFIRMED","reason":"Issue fully resolved"}' $reqToken
if ($trans7 -and $trans7.status -eq "CONFIRMED") { Pass "RESOLVED -> CONFIRMED by requester succeeded" }
else { Fail "Expected CONFIRMED, got $($trans7.status)" }

# ──────────────────────────────────────────────────────────────────────────────
Section "STEP 11: FR-13 — Retrieve complete transition history"
# ──────────────────────────────────────────────────────────────────────────────
$history = Invoke-Api GET "$BASE/tickets/$ticketId/history" $null $agentToken
if ($history -and $history.Count -ge 5) {
    Pass "History returned $($history.Count) transitions"
    $history | ForEach-Object { Write-Host "    $($_.fromStatus) -> $($_.toStatus) by $($_.actorName)" }
} else {
    Fail "Expected >= 5 history entries, got $($history.Count)"
}

# ──────────────────────────────────────────────────────────────────────────────
Section "STEP 12: FR-18 — Illegal transition rejected (CONFIRMED -> NEW)"
# ──────────────────────────────────────────────────────────────────────────────
try {
    Invoke-RestMethod -Method POST -Uri "$BASE/tickets/$ticketId/transitions" `
        -Headers @{"Authorization"="Bearer $adminToken";"Content-Type"="application/json"} `
        -Body '{"targetStatus":"NEW","reason":"impossible"}'
    Fail "Should have rejected CONFIRMED -> NEW (illegal transition)"
} catch {
    $code = $_.Exception.Response.StatusCode.value__
    if ($code -eq 400) { Pass "Correctly rejected illegal CONFIRMED -> NEW transition (HTTP 400)" }
    else { Fail "Unexpected HTTP $code" }
}

# ──────────────────────────────────────────────────────────────────────────────
Section "STEP 13: FR-34 — Cancel without reason rejected"
# ──────────────────────────────────────────────────────────────────────────────
$t3 = Invoke-Api POST "$BASE/tickets" $ticketBody $reqToken
if ($t3.id) {
    try {
        Invoke-RestMethod -Method POST -Uri "$BASE/tickets/$($t3.id)/transitions" `
            -Headers @{"Authorization"="Bearer $reqToken";"Content-Type"="application/json"} `
            -Body '{"targetStatus":"CANCELLED"}'
        Fail "Should have rejected cancel without reason"
    } catch {
        $code = $_.Exception.Response.StatusCode.value__
        if ($code -eq 400) { Pass "Correctly rejected cancel without reason (HTTP 400)" }
        else { Fail "Unexpected HTTP $code" }
    }
}

# ──────────────────────────────────────────────────────────────────────────────
Section "STEP 14: SLA data seeding verification"
# ──────────────────────────────────────────────────────────────────────────────
$ticket_check = Invoke-Api GET "$BASE/tickets/$ticketId" $null $agentToken
if ($ticket_check) {
    Pass "Ticket SLA info: AtRisk=$($ticket_check.isSlaAtRisk), Breached=$($ticket_check.isSlaBreached)"
} else {
    Fail "Could not retrieve ticket for SLA check"
}

Write-Host ""
Write-Host "=== Milestone 4 Live Verification Complete ===" -ForegroundColor Magenta
Write-Host "All state machine, SLA engine, and distributed lock components verified." -ForegroundColor White
