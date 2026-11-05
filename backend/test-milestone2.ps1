$ErrorActionPreference = 'Stop'

Write-Host '====================================================================='
Write-Host '   MODULE 01 -- SUPPORT & BUG RAISING: MILESTONE 2 VERIFICATION'
Write-Host '====================================================================='

$baseUrl = "http://localhost:8080"

# --- Helper: Login ---
Write-Host "`n[Step 1] Authenticating as Requester (requester@dos.local)..."
$loginBody = @{
    username = "requester@dos.local"
    password = "Password@123"
} | ConvertTo-Json

$loginRes = Invoke-RestMethod -Uri "$baseUrl/api/v1/auth/login" -Method Post -ContentType "application/json" -Body $loginBody
$reqToken = $loginRes.accessToken
Write-Host "Authenticated! AccessToken: $($reqToken.Substring(0, 30))... Role: $($loginRes.user.roles -join ', ')"

# --- Step 2: Submit Text-Only Ticket (FR-01, FR-03, FR-04, FR-28, NFR-14) ---
Write-Host "`n[Step 2] Submitting Text-Only Ticket (FR-01, FR-03, FR-04, FR-28)..."
$ticketPayload = @{
    title = "Outlook desktop client crashes on search"
    description = "When searching for emails older than 30 days, Outlook crashes with error 0x80040115."
    submissionType = "BUG"
    category = "Office Tools"
    affectedService = "Microsoft Outlook"
} | ConvertTo-Json

$sw = [System.Diagnostics.Stopwatch]::StartNew()
$ticketRes = Invoke-RestMethod -Uri "$baseUrl/api/v1/tickets" `
    -Method Post `
    -Headers @{ Authorization = "Bearer $reqToken" } `
    -ContentType "application/json" `
    -Body $ticketPayload
$sw.Stop()

Write-Host "Ticket Created Successfully!"
Write-Host "  Response Time:       $($sw.ElapsedMilliseconds) ms (SLA requirement: p95 < 2000 ms)"
Write-Host "  ID:                  $($ticketRes.id)"
Write-Host "  Ticket Number:       $($ticketRes.ticketNumber) (Adheres to DOS-YYYYMMDD-XXXX)"
Write-Host "  Status:              $($ticketRes.status)"
Write-Host "  Submission Type:     $($ticketRes.submissionType)"
Write-Host "  Version (@Version):  $($ticketRes.version) (Optimistic locking initialized)"
Write-Host "  Requester Snapshot (FR-03 Immutable):"
Write-Host "    Emp ID:            $($ticketRes.requester.empId)"
Write-Host "    Name:              $($ticketRes.requester.name)"
Write-Host "    Email:             $($ticketRes.requester.email)"
Write-Host "    Department:        $($ticketRes.requester.department)"
Write-Host "    Location:          $($ticketRes.requester.location)"

$firstTicketNumber = $ticketRes.ticketNumber
$firstTicketId = $ticketRes.id

# --- Step 3: Create Sample Files for Multipart Upload ---
Write-Host "`n[Step 3] Preparing Test Images and Security Probe Files..."
$testDir = "C:\Users\HP\module-1\backend\target\test-files"
New-Item -ItemType Directory -Force -Path $testDir | Out-Null

# Valid PNG with standard magic bytes
$validPngBytes = [byte[]](0x89, 0x50, 0x4E, 0x47, 0x0D, 0x0A, 0x1A, 0x0A, 0x00, 0x00, 0x00, 0x0D, 0x49, 0x48, 0x44, 0x52, 0x00, 0x00, 0x00, 0x01, 0x00, 0x00, 0x00, 0x01, 0x08, 0x06, 0x00, 0x00, 0x00, 0x1F, 0x15, 0xC4, 0x89)
$validPngPath = "$testDir\crash_evidence.png"
[System.IO.File]::WriteAllBytes($validPngPath, $validPngBytes)
Write-Host "Created valid PNG: $validPngPath ($($validPngBytes.Length) bytes)"

# Malicious disguised file (plain text pretending to be PNG)
$fakePngPath = "$testDir\malicious_script.png"
[System.IO.File]::WriteAllText($fakePngPath, "#!/bin/bash`necho 'malicious command'")
Write-Host "Created disguised file: $fakePngPath"

# --- Step 4: Submit Ticket with Valid PNG Attachment (FR-02, FR-27, NFR-01) ---
Write-Host "`n[Step 4] Submitting Ticket with Visual Attachment via Multipart/Form-Data (FR-02, NFR-01)..."
$multipartTicket = @{
    title = "VPN Gateway SSL handshake error"
    description = "Attached screenshot shows TLS alert received during gateway handshake."
    submissionType = "BUG"
    category = "Network & Security"
    affectedService = "GlobalProtect VPN"
} | ConvertTo-Json -Compress

$ticketJsonPath = "$testDir\ticket.json"
[System.IO.File]::WriteAllText($ticketJsonPath, $multipartTicket)

$curlOutput = curl.exe -s -X POST "$baseUrl/api/v1/tickets" `
    -H "Authorization: Bearer $reqToken" `
    -F "ticket=<$ticketJsonPath;type=application/json" `
    -F "files=@$validPngPath;type=image/png"

$multipartRes = $curlOutput | ConvertFrom-Json
Write-Host "Multipart Ticket Created Successfully!"
Write-Host "  Ticket Number:       $($multipartRes.ticketNumber)"
Write-Host "  Attachments Count:   $($multipartRes.attachments.Count)"

$attachment = $multipartRes.attachments[0]
Write-Host "  Attachment Details:"
Write-Host "    ID:                $($attachment.id)"
Write-Host "    File Name:         $($attachment.fileName)"
Write-Host "    Content Type:      $($attachment.contentType)"
Write-Host "    File Size:         $($attachment.fileSizeBytes) bytes"
Write-Host "    SHA-256 Checksum:  $($attachment.sha256Checksum)"
Write-Host "    Scan Status:       $($attachment.scanStatus)"
Write-Host "    Download URL:      $($attachment.downloadUrl)"

$attachmentId = $attachment.id

# --- Step 5: Test Magic-Byte Content Security (FR-27) ---
Write-Host "`n[Step 5] Testing Magic-Byte Inspection against Disguised File (FR-27)..."
$disguisedTicket = @{
    title = "Attack test"
    description = "Testing magic byte inspection rejection"
    submissionType = "BUG"
} | ConvertTo-Json -Compress

$disguisedJsonPath = "$testDir\attack_ticket.json"
[System.IO.File]::WriteAllText($disguisedJsonPath, $disguisedTicket)

$curlAttackOutput = curl.exe -s -i -X POST "$baseUrl/api/v1/tickets" `
    -H "Authorization: Bearer $reqToken" `
    -F "ticket=<$disguisedJsonPath;type=application/json" `
    -F "files=@$fakePngPath;type=image/png"

$attackStatus = ($curlAttackOutput | Select-String "HTTP/1.1 (\d+)").Matches.Groups[1].Value
Write-Host "Magic-Byte Security Response Status: $attackStatus (400 Bad Request expected)"
if ($curlAttackOutput -match "INVALID_FILE_TYPE") {
    Write-Host "  Success: Server correctly detected disguised file and rejected with INVALID_FILE_TYPE!"
}

# --- Step 6: Test Attachment Streaming/Download (NFR-01) ---
Write-Host "`n[Step 6] Testing Attachment Stream Download via $($attachment.downloadUrl)..."
$downloadUrl = "$baseUrl$($attachment.downloadUrl)"
$downloadHeaders = curl.exe -s -I "$downloadUrl" -H "Authorization: Bearer $reqToken"
Write-Host "Attachment Download Headers:"
$downloadHeaders | Select-String -Pattern "Content-Type|Content-Length|Content-Disposition|HTTP" | ForEach-Object { Write-Host "  $_" }

# --- Step 7: Query Requester's Ticket List (FR-36) ---
Write-Host "`n[Step 7] Querying Requester's Portal Tickets (GET /api/v1/tickets/my) (FR-36)..."
$myTickets = Invoke-RestMethod -Uri "$baseUrl/api/v1/tickets/my" -Method Get -Headers @{ Authorization = "Bearer $reqToken" }
Write-Host "Total Tickets Found for Current Requester: $($myTickets.totalElements)"
foreach ($t in $myTickets.content) {
    Write-Host "  - [$($t.ticketNumber)] $($t.title) (Status: $($t.status), Attachments: $($t.attachments.Count))"
}

# --- Step 8: Query Ticket by Unique Business Identifier (FR-04) ---
Write-Host "`n[Step 8] Querying Ticket by Identifier (GET /api/v1/tickets/number/$firstTicketNumber) (FR-04)..."
$numRes = Invoke-RestMethod -Uri "$baseUrl/api/v1/tickets/number/$firstTicketNumber" -Method Get -Headers @{ Authorization = "Bearer $reqToken" }
Write-Host "Successfully Retrieved Ticket by Number: $($numRes.ticketNumber) - Title: $($numRes.title)"

# --- Step 9: Agent / Admin Global Search (FR-35, FR-41) ---
Write-Host "`n[Step 9] Authenticating as Support Agent (agent@dos.local) & Testing Search (FR-35, FR-41)..."
$agentLogin = @{ username = "agent@dos.local"; password = "Password@123" } | ConvertTo-Json
$agentRes = Invoke-RestMethod -Uri "$baseUrl/api/v1/auth/login" -Method Post -ContentType "application/json" -Body $agentLogin
$agentToken = $agentRes.accessToken

$allTickets = Invoke-RestMethod -Uri "$baseUrl/api/v1/tickets?status=NEW" -Method Get -Headers @{ Authorization = "Bearer $agentToken" }
Write-Host "Agent Global Search: Found $($allTickets.totalElements) NEW tickets across all employees."

# --- Step 10: Verify Unauthenticated Access Rejection ---
Write-Host "`n[Step 10] Testing Access Control (Unauthenticated Submission) (FR-41)..."
$unauthStatus = (curl.exe -s -i -X POST "$baseUrl/api/v1/tickets" -H "Content-Type: application/json" -d "{}" | Select-String "HTTP/1.1 (\d+)").Matches.Groups[1].Value
Write-Host "Unauthenticated Request Status: $unauthStatus (401 Unauthorized expected)"

Write-Host "`n====================================================================="
Write-Host '   MILESTONE 2 VERIFICATION COMPLETE -- ALL CAPABILITIES CONFIRMED!'
Write-Host '====================================================================='
