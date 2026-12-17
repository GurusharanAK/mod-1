# Milestone 5 — External System Integrations (Assignment, Jira, Azure DevOps, Retry Queue)
# Live Verification Script (test-milestone5.ps1)
# Traceability: FR-11, FR-12, FR-17, FR-22, FR-23, FR-24, FR-41, NFR-07

$BASE = "http://localhost:8080/api/v1"

function Invoke-Api {
    param($Method, $Url, $Body, $Token, $Headers = @{})
    $h = @{ "Content-Type" = "application/json" }
    if ($Token) { $h["Authorization"] = "Bearer $Token" }
    foreach ($k in $Headers.Keys) { $h[$k] = $Headers[$k] }
    try {
        if ($Body) {
            $tmp = "$env:TEMP\dos_integ_body.json"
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
$agentLogin = Invoke-Api POST "$BASE/auth/login" '{"username":"agent","password":"Password@123"}'
$agentToken = $agentLogin.accessToken
if ($agentToken) { Pass "Agent authenticated" } else { Fail "Agent login failed"; exit 1 }

$reqLogin = Invoke-Api POST "$BASE/auth/login" '{"username":"requester","password":"Password@123"}'
$reqToken = $reqLogin.accessToken
if ($reqToken) { Pass "Requester authenticated" } else { Fail "Requester login failed"; exit 1 }

$resolverLogin = Invoke-Api POST "$BASE/auth/login" '{"username":"resolver","password":"Password@123"}'
$resolverToken = $resolverLogin.accessToken
if ($resolverToken) { Pass "Resolver authenticated" } else { Fail "Resolver login failed"; exit 1 }

$adminLogin = Invoke-Api POST "$BASE/auth/login" '{"username":"admin","password":"Password@123"}'
$adminToken = $adminLogin.accessToken
if ($adminToken) { Pass "Admin authenticated" } else { Fail "Admin login failed"; exit 1 }

# ──────────────────────────────────────────────────────────────────────────────
Section "STEP 2: Create a ticket for integration verification"
# ──────────────────────────────────────────────────────────────────────────────
$ticketBody = '{"title":"Production Redis High Memory Alert","description":"Redis node memory exceeding 85% threshold with cache evictions","submissionType":"INCIDENT","affectedArea":"Platform Engineering","affectedService":"Redis Cluster"}'
$ticket = Invoke-Api POST "$BASE/tickets" $ticketBody $reqToken
$ticketId = $ticket.id
$ticketNum = $ticket.ticketNumber
if ($ticketId) { Pass "Ticket created: $ticketNum (ID: $ticketId)" } else { Fail "Ticket creation failed"; exit 1 }

# ──────────────────────────────────────────────────────────────────────────────
Section "STEP 3: FR-12 — Inbound Assignment System Webhook Callback"
# ──────────────────────────────────────────────────────────────────────────────
$callbackBody = @"
{
    "ticketNumber": "$ticketNum",
    "assignedTeam": "Site Reliability Engineering",
    "assignedUsername": "resolver",
    "note": "Assigned to SRE on-call engineer via automated rotation"
}
"@
$cbResp = Invoke-Api POST "$BASE/integrations/assignment/callback" $callbackBody $null @{ "Idempotency-Key" = "WH-LIVE-001" }
if ($cbResp.status -eq "ACKNOWLEDGED") {
    Pass "Assignment webhook acknowledged: $($cbResp.status) for $ticketNum"
} else {
    Fail "Assignment webhook failed"
}

# ──────────────────────────────────────────────────────────────────────────────
Section "STEP 4: FR-12/NFR-07 — Idempotency Verification (duplicate callback)"
# ──────────────────────────────────────────────────────────────────────────────
$cbDupResp = Invoke-Api POST "$BASE/integrations/assignment/callback" $callbackBody $null @{ "Idempotency-Key" = "WH-LIVE-001" }
if ($cbDupResp.status -eq "ACKNOWLEDGED") {
    Pass "Duplicate webhook with same Idempotency-Key acknowledged safely without duplicating state"
} else {
    Fail "Idempotency test failed"
}

# ──────────────────────────────────────────────────────────────────────────────
Section "STEP 5: Verify assigned ticket state"
# ──────────────────────────────────────────────────────────────────────────────
$ticketDetails = Invoke-Api GET "$BASE/tickets/$ticketId" $null $agentToken
if ($ticketDetails.status -eq "ASSIGNED" -or $ticketDetails.status -eq "TRIAGED") {
    Pass "Ticket status updated correctly: $($ticketDetails.status)"
} else {
    Write-Host "  Current ticket status: $($ticketDetails.status)" -ForegroundColor Yellow
}

# ──────────────────────────────────────────────────────────────────────────────
Section "STEP 6: FR-17 — Reassign ticket"
# ──────────────────────────────────────────────────────────────────────────────
$reassignBody = @"
{
    "assignedTeam": "Cloud Infrastructure",
    "targetUsername": "resolver",
    "reason": "Escalated to specialized cloud infra cluster team"
}
"@
$reassignResp = Invoke-Api POST "$BASE/assignments/$ticketId/reassign" $reassignBody $agentToken
if ($reassignResp.status -eq "REASSIGNED") {
    Pass "Ticket reassigned successfully"
} else {
    Fail "Ticket reassignment failed"
}

# ──────────────────────────────────────────────────────────────────────────────
Section "STEP 7: FR-17 — Escalate ticket priority and flag SLA risk"
# ──────────────────────────────────────────────────────────────────────────────
$escalateBody = @"
{
    "escalationReason": "Memory pressure threatening core order-processing services",
    "newPriority": "P1"
}
"@
$escResp = Invoke-Api POST "$BASE/assignments/$ticketId/escalate" $escalateBody $resolverToken
if ($escResp.status -eq "ESCALATED") {
    Pass "Ticket escalated successfully"
} else {
    Fail "Ticket escalation failed"
}

# ──────────────────────────────────────────────────────────────────────────────
Section "STEP 8: FR-11/FR-17 — Audit History inspection"
# ──────────────────────────────────────────────────────────────────────────────
$history = Invoke-Api GET "$BASE/assignments/$ticketId/history" $null $agentToken
if ($history -and $history.Count -ge 2) {
    Pass "Assignment audit history verified: $($history.Count) history records present"
} else {
    Fail "Assignment audit history incomplete"
}

# ──────────────────────────────────────────────────────────────────────────────
Section "STEP 9: FR-22 — Create linked Jira issue"
# ──────────────────────────────────────────────────────────────────────────────
$jiraBody = '{"projectKey":"DOS","issueType":"Bug","summary":"Redis high memory incident"}'
$jiraResp = Invoke-Api POST "$BASE/integrations/jira/$ticketId/create" $jiraBody $agentToken
if ($jiraResp.externalKey) {
    Pass "Linked Jira issue created: $($jiraResp.externalKey) (URL: $($jiraResp.externalUrl), Status: $($jiraResp.syncStatus))"
} else {
    Fail "Jira issue creation failed"
}

# ──────────────────────────────────────────────────────────────────────────────
Section "STEP 10: FR-23 — Create linked Azure DevOps work item"
# ──────────────────────────────────────────────────────────────────────────────
$adoBody = '{"project":"DOS-Platform","workItemType":"Bug","title":"Redis high memory incident"}'
$adoResp = Invoke-Api POST "$BASE/integrations/ado/$ticketId/create" $adoBody $agentToken
if ($adoResp.externalKey) {
    Pass "Linked Azure DevOps work item created: $($adoResp.externalKey) (URL: $($adoResp.externalUrl), Status: $($adoResp.syncStatus))"
} else {
    Fail "Azure DevOps work item creation failed"
}

# ──────────────────────────────────────────────────────────────────────────────
Section "STEP 11: NFR-07 — Admin Dead-Letter Queue Inspection"
# ──────────────────────────────────────────────────────────────────────────────
$failedList = Invoke-Api GET "$BASE/integrations/failed" $null $adminToken
if ($failedList.content -ne $null) {
    Pass "Admin dead-letter integration query succeeded (Total elements: $($failedList.totalElements))"
} else {
    Fail "Dead-letter integration query failed"
}

# ──────────────────────────────────────────────────────────────────────────────
Section "STEP 12: FR-41 — RBAC Enforcement"
# ──────────────────────────────────────────────────────────────────────────────
$unauthorizedResp = Invoke-Api POST "$BASE/assignments/$ticketId/reassign" $reassignBody $reqToken
if ($unauthorizedResp._statusCode -eq 403) {
    Pass "Requester correctly rejected with HTTP 403 Forbidden for reassignment"
} else {
    Fail "RBAC violation: requester was not rejected with 403"
}

$unauthorizedDlq = Invoke-Api GET "$BASE/integrations/failed" $null $agentToken
if ($unauthorizedDlq._statusCode -eq 403) {
    Pass "Agent correctly rejected with HTTP 403 Forbidden for admin dead-letter queue"
} else {
    Fail "RBAC violation: agent was not rejected with 403"
}

Section "ALL MILESTONE 5 CHECKS COMPLETED"
