export type Role = 'ROLE_REQUESTER' | 'ROLE_SUPPORT_AGENT' | 'ROLE_RESOLVER' | 'ROLE_ADMINISTRATOR';

export interface User {
  id: number;
  username: string;
  employeeId: string;
  fullName: string;
  email: string;
  department: string;
  location: string;
  roles: Role[];
}

export type TicketStatus =
  | 'SUBMITTED'
  | 'TRIAGE'
  | 'MANUAL_TRIAGE'
  | 'CLASSIFIED'
  | 'ASSIGNMENT_PENDING'
  | 'ASSIGNED'
  | 'IN_PROGRESS'
  | 'PENDING_REQUESTER'
  | 'RESOLVED'
  | 'CLOSED'
  | 'REOPENED'
  | 'CANCELLED'
  | 'DUPLICATE'
  | 'REJECTED';

export type TicketPriority = 'P1' | 'P2' | 'P3' | 'P4';
export type TicketType = 'REQUEST' | 'BUG' | 'INCIDENT' | 'OTHER';

export interface RequesterInfo {
  id?: number;
  empId: string;
  name: string;
  email: string;
  department: string;
  location: string;
  manager?: string;
  contactPhone?: string;
}

export interface IntegrationLink {
  id: number;
  systemType: string;
  externalId: string;
  externalKey: string;
  externalUrl?: string;
  syncStatus: string;
  lastSyncAt?: string;
}

export interface TicketSummary {
  id: number;
  ticketNumber: string;
  version?: number;
  title: string;
  description: string;
  submissionType: TicketType;
  status: TicketStatus;
  priority?: TicketPriority;
  category?: string;
  affectedService?: string;
  requester?: RequesterInfo;
  requesterName: string;
  requesterDepartment: string;
  departmentId?: number | null;
  departmentCode?: string | null;
  departmentName?: string | null;
  assignedTeam?: string;
  assignedUserId?: number;
  assignedUserName?: string;
  slaAtRisk: boolean;
  slaBreached: boolean;
  slaPausedTotalSeconds?: number;
  createdAt: string;
  updatedAt?: string;
  resolutionSummary?: string;
  rootCauseCategory?: string;
  duplicateOfTicketNumber?: string;
}

export interface TicketDetail extends TicketSummary {
  requesterEmpId: string;
  requesterEmail: string;
  requesterLocation: string;
  requesterManager?: string;
  requesterContactPhone?: string;
  responseDeadline?: string;
  resolutionDeadline?: string;
  firstRespondedAt?: string;
  resolvedAt?: string;
  closedAt?: string;
  slaPausedTotalSeconds: number;
  attachments?: TicketAttachment[];
  comments?: TicketComment[];
  integrationLinks?: IntegrationLink[];
}

export interface TicketAttachment {
  id: number;
  fileName: string;
  fileSizeBytes: number;
  contentType: string;
  downloadUrl?: string;
  uploadedAt?: string;
  createdAt?: string;
  storageKey?: string;
  scanStatus?: string;
  sha256Checksum?: string;
}

export interface TicketComment {
  id: number;
  ticketId?: number;
  authorId?: number;
  authorName: string;
  authorUsername?: string;
  authorRole?: string;
  commentText: string;
  isInternal: boolean;
  createdAt: string;
}

export interface TicketStatusHistory {
  id: number;
  fromStatus: TicketStatus | null;
  toStatus: TicketStatus;
  actorName: string;
  actorType: string;
  transitionReason?: string | null;
  createdAt: string;
}

export interface TriageDetails {
  ticketId: number;
  ticketNumber?: string;
  recommendedType?: TicketType;
  recommendedCategory?: string;
  recommendedAffectedService?: string;
  category?: string;
  affectedService?: string;
  recommendedDepartmentId?: number;
  recommendedDepartmentName?: string;
  recommendedDepartment?: string;
  recommendedPriority?: TicketPriority;
  confidenceScore: number;
  rationale: string;
  extractedSymptoms?: string | string[];
  urgencyIndicators?: string | string[];
  keywords?: string | string[];
  modelVersion?: string;
  promptVersion?: string;
  isAutoApplied?: boolean;
  overrides?: TriageOverride[];
  createdAt?: string;
}

export interface TriageOverride {
  id: number;
  overriddenByName: string;
  fieldName?: string;
  originalValue?: string;
  newValue?: string;
  newDepartmentName?: string;
  newPriority?: TicketPriority;
  overrideReason: string;
  createdAt: string;
}

export interface SystemConfig {
  configKey: string;
  configValue: string;
  valueType: string;
  description: string;
  updatedBy: string;
  updatedAt: string;
}

export interface Department {
  id: number;
  code: string;
  name: string;
  description: string;
  isActive: boolean;
  jiraProjectKey?: string | null;
}

export interface AssigneeOption {
  id: number;
  username: string;
  fullName: string;
  email: string;
  employeeId: string;
  department: string;
}

export interface SlaPolicy {
  id: number;
  policyName: string;
  description: string;
  calendarId: number;
  isDefault: boolean;
  isActive: boolean;
}

export interface CalendarHoliday {
  id: number;
  calendarId: number;
  holidayDate: string;
  holidayName: string;
}

export interface FailedIntegration {
  id: number;
  ticketId: number;
  ticketNumber: string;
  systemType: string;
  operation: string;
  errorMessage: string;
  attemptCount: number;
  maxRetries: number;
  nextRetryAt?: string;
  isResolved: boolean;
  createdAt: string;
}

export interface AuditLog {
  id: number;
  entityType: string;
  entityId: string;
  action: string;
  actorId: string;
  actorType: string;
  actorRole: string;
  details: string;
  previousHash: string;
  currentHash: string;
  createdAt: string;
}

export interface AuditVerificationResult {
  isChainValid: boolean;
  verifiedEntries: number;
  brokenAtId?: number;
  message: string;
}

export interface RoutingRule {
  id: number;
  ruleName: string;
  categoryPattern: string;
  keywordPattern?: string;
  targetDepartmentId: number;
  targetDepartmentCode: string;
  targetDepartmentName: string;
  priorityOrder: number;
  active: boolean;
}

export interface BusinessCalendar {
  id: number;
  calendarName: string;
  timezone: string;
  workStartTime: string;
  workEndTime: string;
  workDays: string;
  isDefault: boolean;
}

export interface SlaPolicyTarget {
  id: number;
  priority: TicketPriority;
  responseTargetMinutes: number;
  resolutionTargetMinutes: number;
  warningThresholdPcts: string;
  is24x7: boolean;
}

export interface NotificationRule {
  id: number;
  ruleName: string;
  eventType: string;
  channel: string;
  recipientSpec: string;
  active: boolean;
  createdAt: string;
}

export interface DeadLetterJob {
  id: number;
  jobId: string;
  queueName: string;
  status: string;
  retryCount: number;
  maxRetries: number;
  errorMessage?: string;
  createdAt: string;
  updatedAt: string;
}

export interface AdminMember {
  id: number;
  username: string;
  fullName: string;
  email: string;
  employeeId: string;
  department: string;
  roles: Role[];
  active: boolean;
  locked: boolean;
  createdAt: string;
  jiraConnected?: boolean;
  jiraEmail?: string | null;
}

export interface JiraConnectionStatus {
  connected: boolean;
  jiraSiteUrl?: string | null;
  jiraEmail?: string | null;
  jiraAccountId?: string | null;
  connectedAt?: string | null;
}

export interface ConnectJiraRequest {
  jiraSiteUrl?: string;
  jiraEmail: string;
  apiToken: string;
}

export interface CreateMemberRequest {
  name: string;
  email: string;
  roles: string[];
  department?: string;
}

export interface CreateMemberResponse {
  member: AdminMember;
  temporaryPassword: string;
}

export interface UpdateMemberRolesRequest {
  roles: string[];
}

export interface SlaPolicyDocument {
  id: number;
  versionNumber: number;
  fileName: string;
  contentType: string;
  fileSizeBytes: number;
  active: boolean;
  uploadedBy: string;
  uploadedAt: string;
  extractedCharCount: number;
  extractedTextPreview: string;
}
