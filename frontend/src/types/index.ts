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
  | 'NEW'
  | 'TRIAGED'
  | 'MANUAL_TRIAGE'
  | 'ASSIGNED'
  | 'IN_PROGRESS'
  | 'PENDING_REQUESTER'
  | 'RESOLVED'
  | 'CONFIRMED'
  | 'CLOSED'
  | 'REOPENED'
  | 'CANCELLED'
  | 'DUPLICATE'
  | 'REJECTED';

export type TicketPriority = 'P1' | 'P2' | 'P3' | 'P4';
export type TicketType = 'REQUEST' | 'BUG' | 'INCIDENT' | 'OTHER';

export interface TicketSummary {
  id: number;
  ticketNumber: string;
  title: string;
  description: string;
  submissionType: TicketType;
  status: TicketStatus;
  priority?: TicketPriority;
  category?: string;
  affectedService?: string;
  requesterName: string;
  requesterDepartment: string;
  assignedTeam?: string;
  assignedUserName?: string;
  slaAtRisk: boolean;
  slaBreached: boolean;
  createdAt: string;
  resolutionSummary?: string;
  rootCauseCategory?: string;
}

export interface TicketDetail extends TicketSummary {
  requesterEmpId: string;
  requesterEmail: string;
  requesterLocation: string;
  requesterManager?: string;
  responseDeadline?: string;
  resolutionDeadline?: string;
  firstRespondedAt?: string;
  resolvedAt?: string;
  closedAt?: string;
  slaPausedTotalSeconds: number;
  attachments?: TicketAttachment[];
  comments?: TicketComment[];
}

export interface TicketAttachment {
  id: number;
  fileName: string;
  fileSizeBytes: number;
  contentType: string;
  downloadUrl?: string;
  uploadedAt: string;
}

export interface TicketComment {
  id: number;
  authorName: string;
  authorRole: string;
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
