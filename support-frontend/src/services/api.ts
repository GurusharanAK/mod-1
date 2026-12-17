import type { AxiosInstance } from 'axios';
import type {
  AdminMember,
  AssigneeOption,
  AuditLog,
  AuditVerificationResult,
  BusinessCalendar,
  CalendarHoliday,
  ConnectJiraRequest,
  CreateMemberRequest,
  CreateMemberResponse,
  DeadLetterJob,
  Department,
  FailedIntegration,
  JiraConnectionStatus,
  NotificationRule,
  RoutingRule,
  SlaPolicy,
  SlaPolicyDocument,
  SlaPolicyTarget,
  SystemConfig,
  TicketComment,
  TicketDetail,
  TicketPriority,
  TicketStatus,
  TicketStatusHistory,
  TicketSummary,
  TicketType,
  TriageDetails,
  User,
} from '../types';
import {
  API_BASE,
  ApiClient,
  ApiError,
  apiClient,
  type AuthFailureListener,
  type TokenListener,
  type TokenResponse,
} from './apiClient';
import { authService, createAuthService } from './authService';
import { ticketService, createTicketService } from './ticketService';
import { triageService, createTriageService } from './triageService';
import { integrationService, createIntegrationService } from './integrationService';
import { adminService, createAdminService } from './adminService';

export {
  API_BASE,
  ApiClient,
  ApiError,
  apiClient,
  authService,
  ticketService,
  triageService,
  integrationService,
  adminService,
  type TokenResponse,
};

export class ApiService {
  private apiClient: ApiClient;
  private auth: ReturnType<typeof createAuthService>;
  private tickets: ReturnType<typeof createTicketService>;
  private triage: ReturnType<typeof createTriageService>;
  private integrations: ReturnType<typeof createIntegrationService>;
  private admin: ReturnType<typeof createAdminService>;

  constructor(clientOrAxios?: ApiClient | AxiosInstance) {
    this.apiClient =
      clientOrAxios instanceof ApiClient ? clientOrAxios : new ApiClient(clientOrAxios);
    this.auth = createAuthService(this.apiClient);
    this.tickets = createTicketService(this.apiClient);
    this.triage = createTriageService(this.apiClient);
    this.integrations = createIntegrationService(this.apiClient);
    this.admin = createAdminService(this.apiClient);
  }

  get client(): AxiosInstance {
    return this.apiClient.getAxiosClient();
  }

  getAxiosClient(): AxiosInstance {
    return this.apiClient.getAxiosClient();
  }

  setToken(token: string | null) {
    this.apiClient.setToken(token);
  }

  getToken(): string | null {
    return this.apiClient.getToken();
  }

  onTokenChange(listener: TokenListener): () => void {
    return this.apiClient.onTokenChange(listener);
  }

  onAuthFailure(listener: AuthFailureListener): () => void {
    return this.apiClient.onAuthFailure(listener);
  }

  // --- Auth APIs ---

  login(username: string, password: string): Promise<TokenResponse> {
    return this.auth.login(username, password);
  }

  refresh(): Promise<TokenResponse> {
    return this.auth.refresh();
  }

  getCurrentUser(): Promise<User> {
    return this.auth.getCurrentUser();
  }

  logout(): Promise<void> {
    return this.auth.logout();
  }

  changePassword(currentPassword: string, newPassword: string): Promise<void> {
    return this.auth.changePassword(currentPassword, newPassword);
  }

  devLogin(
    role: 'REQUESTER' | 'AGENT' | 'RESOLVER' | 'ADMIN'
  ): Promise<{ accessToken: string; user: User }> {
    return this.auth.devLogin(role);
  }

  // --- Tickets ---

  submitTicket(
    title: string,
    description: string,
    submissionType: TicketType,
    affectedArea?: string,
    affectedService?: string,
    files: File[] = []
  ): Promise<{ id: number; ticketNumber: string; status: TicketStatus }> {
    return this.tickets.submitTicket(
      title,
      description,
      submissionType,
      affectedArea,
      affectedService,
      files
    );
  }

  getTickets(params?: {
    status?: string;
    departmentId?: string | number;
    priority?: string;
    slaState?: string;
    submissionType?: string;
    assignedTeam?: string;
    createdFrom?: string;
    createdTo?: string;
    fromDate?: string;
    toDate?: string;
    keyword?: string;
    page?: number;
    size?: number;
  }): Promise<{ content: TicketSummary[]; totalElements: number; totalPages: number }> {
    return this.tickets.getTickets(params);
  }

  getMyTickets(
    pageOrParams:
      | number
      | {
          status?: string;
          priority?: string;
          slaState?: string;
          submissionType?: string;
          createdFrom?: string;
          createdTo?: string;
          keyword?: string;
          page?: number;
          size?: number;
        } = 0,
    sizeArg = 50
  ): Promise<{ content: TicketSummary[]; totalElements: number; totalPages: number }> {
    return this.tickets.getMyTickets(pageOrParams, sizeArg);
  }

  getTicketDetail(id: number): Promise<TicketDetail> {
    return this.tickets.getTicketDetail(id);
  }

  transitionTicket(
    id: number,
    targetStatus: TicketStatus,
    reason?: string,
    resolutionSummary?: string,
    rootCauseCategory?: string,
    duplicateOfTicketNumber?: string,
    expectedVersion?: number
  ): Promise<TicketDetail> {
    return this.tickets.transitionTicket(
      id,
      targetStatus,
      reason,
      resolutionSummary,
      rootCauseCategory,
      duplicateOfTicketNumber,
      expectedVersion
    );
  }

  addAttachments(ticketId: number, files: File[]): Promise<any[]> {
    return this.tickets.addAttachments(ticketId, files);
  }

  getTicketHistory(id: number): Promise<TicketStatusHistory[]> {
    return this.tickets.getTicketHistory(id);
  }

  getComments(ticketId: number): Promise<TicketComment[]> {
    return this.tickets.getComments(ticketId);
  }

  addComment(ticketId: number, commentText: string, isInternal: boolean): Promise<TicketComment> {
    return this.tickets.addComment(ticketId, commentText, isInternal);
  }

  downloadAttachment(attachmentId: number, fileName: string): Promise<void> {
    return this.tickets.downloadAttachment(attachmentId, fileName);
  }

  downloadAttachmentByUrl(downloadUrl: string, fileName: string): Promise<void> {
    return this.tickets.downloadAttachmentByUrl(downloadUrl, fileName);
  }

  // --- Triage & Manual Review ---

  getManualTriageQueue(
    page = 0,
    size = 20
  ): Promise<{ content: TicketSummary[]; totalElements: number }> {
    return this.triage.getManualTriageQueue(page, size);
  }

  getTriageDepartments(): Promise<Department[]> {
    return this.triage.getTriageDepartments();
  }

  getTriageDetails(ticketId: number): Promise<TriageDetails> {
    return this.triage.getTriageDetails(ticketId);
  }

  overrideTriage(
    ticketId: number,
    departmentId: number,
    priority: TicketPriority,
    category: string,
    overrideReason: string,
    affectedService?: string,
    submissionType?: TicketType
  ): Promise<void> {
    return this.triage.overrideTriage(
      ticketId,
      departmentId,
      priority,
      category,
      overrideReason,
      affectedService,
      submissionType
    );
  }

  confirmTriage(ticketId: number): Promise<void> {
    return this.triage.confirmTriage(ticketId);
  }

  // --- Assignments, Escalations & External Integrations ---

  acceptTicket(
    ticketId: number,
    expectedVersion?: number,
    reason?: string
  ): Promise<TicketDetail> {
    return this.integrations.acceptTicket(ticketId, expectedVersion, reason);
  }

  reassignTicket(
    ticketId: number,
    targetDepartmentId: number | undefined,
    targetUsername: string | undefined,
    assignedTeam: string | undefined,
    reason: string
  ): Promise<void> {
    return this.integrations.reassignTicket(
      ticketId,
      targetDepartmentId,
      targetUsername,
      assignedTeam,
      reason
    );
  }

  escalateTicket(
    ticketId: number,
    escalationReason: string,
    newPriority?: TicketPriority
  ): Promise<void> {
    return this.integrations.escalateTicket(ticketId, escalationReason, newPriority);
  }

  getAssignmentHistory(ticketId: number): Promise<any[]> {
    return this.integrations.getAssignmentHistory(ticketId);
  }

  getAssignableUsers(departmentId?: number): Promise<AssigneeOption[]> {
    return this.integrations.getAssignableUsers(departmentId);
  }

  createJiraIssue(
    ticketId: number,
    projectKey: string,
    issueType: string,
    summary: string
  ): Promise<any> {
    return this.integrations.createJiraIssue(ticketId, projectKey, issueType, summary);
  }

  linkJiraIssue(ticketId: number, externalKey: string, externalUrl?: string): Promise<any> {
    return this.integrations.linkJiraIssue(ticketId, externalKey, externalUrl);
  }

  syncJiraStatus(ticketId: number): Promise<void> {
    return this.integrations.syncJiraStatus(ticketId);
  }

  getMyJiraConnection(): Promise<JiraConnectionStatus> {
    return this.integrations.getMyJiraConnection();
  }

  connectMyJiraAccount(payload: ConnectJiraRequest): Promise<JiraConnectionStatus> {
    return this.integrations.connectMyJiraAccount(payload);
  }

  disconnectMyJiraAccount(): Promise<void> {
    return this.integrations.disconnectMyJiraAccount();
  }

  createAdoWorkItem(
    ticketId: number,
    project: string,
    workItemType: string,
    title: string
  ): Promise<any> {
    return this.integrations.createAdoWorkItem(ticketId, project, workItemType, title);
  }

  linkAdoWorkItem(ticketId: number, externalKey: string, externalUrl?: string): Promise<any> {
    return this.integrations.linkAdoWorkItem(ticketId, externalKey, externalUrl);
  }

  syncAdoStatus(ticketId: number): Promise<void> {
    return this.integrations.syncAdoStatus(ticketId);
  }

  getFailedIntegrations(
    page = 0,
    size = 20,
    systemType?: string
  ): Promise<{ content: FailedIntegration[]; totalElements: number }> {
    return this.integrations.getFailedIntegrations(page, size, systemType);
  }

  retryFailedIntegration(id: number): Promise<FailedIntegration> {
    return this.integrations.retryFailedIntegration(id);
  }

  // --- Admin Configuration & Audit ---

  getConfigs(): Promise<SystemConfig[]> {
    return this.admin.getConfigs();
  }

  updateConfig(key: string, configValue: string, reason?: string): Promise<SystemConfig> {
    return this.admin.updateConfig(key, configValue, reason);
  }

  getDepartments(): Promise<Department[]> {
    return this.admin.getDepartments();
  }

  createDepartment(code: string, name: string, description: string): Promise<Department> {
    return this.admin.createDepartment(code, name, description);
  }

  updateDepartment(
    id: number,
    payload: { name?: string; description?: string; isActive?: boolean }
  ): Promise<Department> {
    return this.admin.updateDepartment(id, payload);
  }

  getRoutingRules(): Promise<RoutingRule[]> {
    return this.admin.getRoutingRules();
  }

  createRoutingRule(payload: {
    ruleName: string;
    categoryPattern: string;
    keywordPattern?: string;
    targetDepartmentId: number;
    priorityOrder?: number;
    active?: boolean;
  }): Promise<RoutingRule> {
    return this.admin.createRoutingRule(payload);
  }

  updateRoutingRule(
    id: number,
    payload: {
      ruleName: string;
      categoryPattern: string;
      keywordPattern?: string;
      targetDepartmentId: number;
      priorityOrder?: number;
      active?: boolean;
    }
  ): Promise<RoutingRule> {
    return this.admin.updateRoutingRule(id, payload);
  }

  deleteRoutingRule(id: number): Promise<void> {
    return this.admin.deleteRoutingRule(id);
  }

  getSlaPolicies(): Promise<SlaPolicy[]> {
    return this.admin.getSlaPolicies();
  }

  createSlaPolicy(payload: {
    policyName: string;
    description?: string;
    calendarId?: number;
    isDefault?: boolean;
    isActive?: boolean;
    departmentId?: number;
    submissionType?: TicketType;
    priorityOrder?: number;
  }): Promise<SlaPolicy> {
    return this.admin.createSlaPolicy(payload);
  }

  upsertSlaPolicyTargets(
    policyId: number,
    targets: {
      priority: TicketPriority;
      responseTargetMinutes: number;
      resolutionTargetMinutes: number;
      warningThresholdPcts?: string;
      is24x7?: boolean;
    }[]
  ): Promise<SlaPolicyTarget[]> {
    return this.admin.upsertSlaPolicyTargets(policyId, targets);
  }

  updateSlaPolicy(
    id: number,
    policyName: string,
    description: string,
    calendarId: number,
    isDefault: boolean,
    isActive: boolean
  ): Promise<SlaPolicy> {
    return this.admin.updateSlaPolicy(id, policyName, description, calendarId, isDefault, isActive);
  }

  getCalendarHolidays(calendarId: number): Promise<CalendarHoliday[]> {
    return this.admin.getCalendarHolidays(calendarId);
  }

  addHoliday(
    calendarId: number,
    holidayDate: string,
    holidayName: string
  ): Promise<CalendarHoliday> {
    return this.admin.addHoliday(calendarId, holidayDate, holidayName);
  }

  deleteHoliday(id: number): Promise<void> {
    return this.admin.deleteHoliday(id);
  }

  getCalendars(): Promise<BusinessCalendar[]> {
    return this.admin.getCalendars();
  }

  createCalendar(payload: {
    calendarName: string;
    timezone?: string;
    workStartTime: string;
    workEndTime: string;
    workDays?: string;
    isDefault?: boolean;
  }): Promise<BusinessCalendar> {
    return this.admin.createCalendar(payload);
  }

  getNotificationRules(): Promise<NotificationRule[]> {
    return this.admin.getNotificationRules();
  }

  createNotificationRule(payload: {
    ruleName: string;
    eventType: string;
    channel: string;
    recipientSpec: string;
    active?: boolean;
  }): Promise<NotificationRule> {
    return this.admin.createNotificationRule(payload);
  }

  deleteNotificationRule(id: number): Promise<void> {
    return this.admin.deleteNotificationRule(id);
  }

  getDeadLetterJobs(
    page = 0,
    size = 20
  ): Promise<{ content: DeadLetterJob[]; totalElements: number }> {
    return this.admin.getDeadLetterJobs(page, size);
  }

  replayDeadLetterJob(jobId: string): Promise<DeadLetterJob> {
    return this.admin.replayDeadLetterJob(jobId);
  }

  getAuditLogs(
    page = 0,
    size = 50,
    entityType?: string,
    entityId?: string
  ): Promise<{ content: AuditLog[]; totalElements: number }> {
    return this.admin.getAuditLogs(page, size, entityType, entityId);
  }

  verifyAuditChain(): Promise<AuditVerificationResult> {
    return this.admin.verifyAuditChain();
  }

  getAdminMembers(keyword?: string): Promise<AdminMember[]> {
    return this.admin.getAdminMembers(keyword);
  }

  createAdminMember(payload: CreateMemberRequest): Promise<CreateMemberResponse> {
    return this.admin.createAdminMember(payload);
  }

  updateAdminMemberRoles(userId: number, roles: string[]): Promise<AdminMember> {
    return this.admin.updateAdminMemberRoles(userId, roles);
  }

  getSlaPolicyDocuments(): Promise<SlaPolicyDocument[]> {
    return this.admin.getSlaPolicyDocuments();
  }

  uploadSlaPolicyDocument(file: File): Promise<SlaPolicyDocument> {
    return this.admin.uploadSlaPolicyDocument(file);
  }

  activateSlaPolicyDocument(id: number): Promise<SlaPolicyDocument> {
    return this.admin.activateSlaPolicyDocument(id);
  }

  downloadSlaPolicyDocument(id: number, fileName = 'sla-policy-document'): Promise<void> {
    return this.admin.downloadSlaPolicyDocument(id, fileName);
  }
}

export const api = new ApiService(apiClient);
