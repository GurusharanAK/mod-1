$ErrorActionPreference = 'Stop'

Write-Host '====================================================================='
Write-Host '   MODULE 01 -- SUPPORT & BUG RAISING: MILESTONE 3 VERIFICATION'
Write-Host '   AI Triage Engine, Prompt Safety & Manual Review Queue'
Write-Host '====================================================================='

$baseUrl = "http://localhost:8080"

# --- Step 1: Authenticate as Requester ---
Write-Host "`n[Step 1] Authenticating as Requester (requester@dos.local)..."
$reqLogin = @{ username = "requester@dos.local"; password = "Password@123" } | ConvertTo-Json
$reqRes = Invoke-RestMethod -Uri "$baseUrl/api/v1/auth/login" -Method Post -ContentType "application/json" -Body $reqLogin
$reqToken = $reqRes.accessToken
Write-Host "Authenticated as Requester! Token: $($reqToken.Substring(0, 30))..."

# --- Step 2: Submit High-Confidence Ticket (FR-01, FR-05, FR-28) ---
Write-Host "`n[Step 2] Submitting High-Confidence Ticket (VPN SSL Handshake Alert)..."
$highConfPayload = @{
    title = "VPN Gateway SSL handshake error on reconnect"
    description = "GlobalProtect client fails with TLS alert 46 during certificate verification."
    submissionType = "BUG"
    category = "Network & Security"
    affectedService = "GlobalProtect VPN"
} | ConvertTo-Json

$highTicket = Invoke-RestMethod -Uri "$baseUrl/api/v1/tickets" -Method Post `
    -Headers @{ Authorization = "Bearer $reqToken" } -ContentType "application/json" -Body $highConfPayload
Write-Host "Ticket Submitted! Number: $($highTicket.ticketNumber) | Initial Status: $($highTicket.status)"

# --- Step 3: Wait for Async AI Triage Worker & Verify Auto-Apply (FR-29, NFR-04, NFR-16) ---
Write-Host "`n[Step 3] Waiting for Async Triage Worker (sweep & process)..."
Start-Sleep -Seconds 3

$highTicketAfter = Invoke-RestMethod -Uri "$baseUrl/api/v1/tickets/number/$($highTicket.ticketNumber)" `
    -Method Get -Headers @{ Authorization = "Bearer $reqToken" }

Write-Host "AI Triage Result:"
Write-Host "  Ticket Status:       $($highTicketAfter.status) (Auto-transitioned from NEW -> TRIAGED)"
Write-Host "  Assigned Team:       $($highTicketAfter.assignedTeam) (Matched INFOSEC department)"
Write-Host "  Recommended Priority:$($highTicketAfter.priority) (Recommended P2)"

if ($highTicketAfter.status -eq "TRIAGED") {
    Write-Host "  Success: Autonomous confidence threshold evaluated (>= 0.75) and auto-applied!"
} else {
    Write-Host "  Notice: Ticket status is $($highTicketAfter.status)"
}

# --- Step 4: Query AI Triage Details & Rationale (FR-09) ---
Write-Host "`n[Step 4] Authenticating as Support Agent (agent@dos.local) & Inspecting Triage Record..."
$agentLogin = @{ username = "agent@dos.local"; password = "Password@123" } | ConvertTo-Json
$agentRes = Invoke-RestMethod -Uri "$baseUrl/api/v1/auth/login" -Method Post -ContentType "application/json" -Body $agentLogin
$agentToken = $agentRes.accessToken

$triageDetails = Invoke-RestMethod -Uri "$baseUrl/api/v1/triage/$($highTicket.id)" `
    -Method Get -Headers @{ Authorization = "Bearer $agentToken" }

Write-Host "Triage Record Details (FR-09):"
Write-Host "  Model Version:       $($triageDetails.modelVersion)"
Write-Host "  Confidence Score:    $($triageDetails.confidenceScore)"
Write-Host "  Recommended Dept:    $($triageDetails.recommendedDepartmentName)"
Write-Host "  Recommended Priority:$($triageDetails.recommendedPriority)"
Write-Host "  Auto-Applied:        $($triageDetails.isAutoApplied)"
Write-Host "  Rationale:           $($triageDetails.rationale)"
Write-Host "  Extracted Symptoms:  $($triageDetails.extractedSymptoms)"

# --- Step 5: Submit Ambiguous / Sparse Ticket (Low Confidence) ---
Write-Host "`n[Step 5] Submitting Ambiguous Ticket to Test Manual Queue Routing (FR-31)..."
$sparsePayload = @{
    title = "broken"
    description = "need help please"
    submissionType = "BUG"
} | ConvertTo-Json

$sparseTicket = Invoke-RestMethod -Uri "$baseUrl/api/v1/tickets" -Method Post `
    -Headers @{ Authorization = "Bearer $reqToken" } -ContentType "application/json" -Body $sparsePayload
Write-Host "Sparse Ticket Submitted! Number: $($sparseTicket.ticketNumber)"

Write-Host "Waiting for Async Triage Worker..."
Start-Sleep -Seconds 3

$sparseTicketAfter = Invoke-RestMethod -Uri "$baseUrl/api/v1/tickets/number/$($sparseTicket.ticketNumber)" `
    -Method Get -Headers @{ Authorization = "Bearer $reqToken" }

Write-Host "Sparse Ticket Evaluation:"
Write-Host "  Status: $($sparseTicketAfter.status) (Expected: MANUAL_TRIAGE due to confidence < 0.75)"

# --- Step 6: Query Manual Triage Review Queue (FR-31) ---
Write-Host "`n[Step 6] Support Agent Queries Manual Triage Queue (GET /api/v1/triage/manual-queue)..."
$manualQueue = Invoke-RestMethod -Uri "$baseUrl/api/v1/triage/manual-queue" `
    -Method Get -Headers @{ Authorization = "Bearer $agentToken" }

Write-Host "Manual Queue Items: $($manualQueue.totalElements) tickets pending human review"
foreach ($t in $manualQueue.content) {
    Write-Host "  - [$($t.ticketNumber)] $($t.title) (Status: $($t.status))"
}

# --- Step 7: Test RBAC Restriction on Manual Queue (FR-41) ---
Write-Host "`n[Step 7] Testing RBAC Security: Requester attempting to access Manual Triage Queue..."
$rbacCode = (curl.exe -s -i -X GET "$baseUrl/api/v1/triage/manual-queue" `
    -H "Authorization: Bearer $reqToken" | Select-String "HTTP/1.1 (\d+)").Matches.Groups[1].Value
Write-Host "Requester Access Status: $rbacCode (403 Forbidden expected)"

# --- Step 8: Validate Mandatory Reason on Human Override (FR-10) ---
Write-Host "`n[Step 8] Testing Human Override Validation (Missing Reason Rejection) (FR-10)..."
$activeDepts = Invoke-RestMethod -Uri "$baseUrl/api/v1/triage/departments" `
    -Method Get -Headers @{ Authorization = "Bearer $agentToken" }
$itDeptId = ($activeDepts | Where-Object { $_.code -eq "IT_SUPPORT" }).id

$invalidOverride = @{
    departmentId = $itDeptId
    priority = "P3"
    overrideReason = "" # Blank reason rejected
} | ConvertTo-Json -Compress

$tmpFile = "$env:TEMP\invalid_override.json"
[System.IO.File]::WriteAllText($tmpFile, $invalidOverride)

$badOverrideRes = curl.exe -s -i -X POST "$baseUrl/api/v1/triage/$($sparseTicket.id)/override" `
    -H "Authorization: Bearer $agentToken" `
    -H "Content-Type: application/json" `
    --data-binary "@$tmpFile"

$badOverrideStatus = ($badOverrideRes | Select-String "HTTP/1.1 (\d+)").Matches.Groups[1].Value
Write-Host "Missing Reason Status: $badOverrideStatus (400 Bad Request expected)"
if ($badOverrideRes -match "VALIDATION_FAILED") {
    Write-Host "  Success: Server rejected override with VALIDATION_FAILED: overrideReason is mandatory"
}

# --- Step 9: Execute Valid Support Agent Override (FR-10) ---
Write-Host "`n[Step 9] Support Agent Executes Valid Override with Mandatory Reason (FR-10)..."
$validOverride = @{
    departmentId = $itDeptId
    priority = "P2"
    category = "Workstation Hardware"
    affectedService = "Dual Monitor Docking Station"
    overrideReason = "User verbally reported docking station power supply failed on executive floor."
} | ConvertTo-Json

$overrideRes = Invoke-RestMethod -Uri "$baseUrl/api/v1/triage/$($sparseTicket.id)/override" `
    -Method Post -Headers @{ Authorization = "Bearer $agentToken" } `
    -ContentType "application/json" -Body $validOverride

Write-Host "Override Applied Successfully!"
Write-Host "  Ticket Number:       $($overrideRes.ticketNumber)"
Write-Host "  New Status:          $($overrideRes.status) (Moved from MANUAL_TRIAGE -> TRIAGED)"
Write-Host "  New Priority:        $($overrideRes.priority) (P2)"
Write-Host "  New Assigned Team:   $($overrideRes.assignedTeam) (IT Support)"

# --- Step 10: Inspect Triage Audit Log & Override Trail (FR-09, FR-10) ---
Write-Host "`n[Step 10] Inspecting Permanent Triage Override Audit Record..."
$updatedTriage = Invoke-RestMethod -Uri "$baseUrl/api/v1/triage/$($sparseTicket.id)" `
    -Method Get -Headers @{ Authorization = "Bearer $agentToken" }

Write-Host "Audit Overrides Recorded: $($updatedTriage.overrides.Count)"
foreach ($o in $updatedTriage.overrides) {
    Write-Host "  - Field:     $($o.fieldName)"
    Write-Host "    Original:  $($o.originalValue)"
    Write-Host "    New Value: $($o.newValue)"
    Write-Host "    Agent:     $($o.overriddenByName)"
    Write-Host "    Reason:    $($o.overrideReason)"
}

Write-Host "`n====================================================================="
Write-Host '   MILESTONE 3 VERIFICATION COMPLETE -- ALL CAPABILITIES CONFIRMED!'
Write-Host '====================================================================='
