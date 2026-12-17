import axios, { type AxiosError, type AxiosInstance, type InternalAxiosRequestConfig } from 'axios';
import { sanitizeDownloadFileName } from '../utils/fileUtils';
import type {
  AdminMember,
  AssigneeOption,
  AuditLog,
  AuditVerificationResult,
  BusinessCalendar,
  CalendarHoliday,
  CreateMemberRequest,
  CreateMemberResponse,
  DeadLetterJob,
  Department,
  FailedIntegration,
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

export const API_BASE = '/api/v1';

export class ApiError extends Error {
  status?: number;
  errorCode?: string;
  fieldErrors: Record<string, string>;

  constructor(
    message: string,
    status?: number,
    errorCode?: string,
    fieldErrors: Record<string, string> = {}
  ) {
    super(message);
    this.name = 'ApiError';
    this.status = status;
    this.errorCode = errorCode;
    this.fieldErrors = fieldErrors;
  }
}

function readCookie(name: string): string | null {
  if (typeof document === 'undefined' || !document.cookie) return null;
  const cookies = document.cookie.split(';');
  for (const raw of cookies) {
    const [k, ...rest] = raw.trim().split('=');
    if (k === name) {
      return decodeURIComponent(rest.join('='));
    }
  }
  return null;
}

export interface TokenResponse {
  accessToken: string;
  tokenType: string;
  expiresIn: number;
  user: User;
}

type TokenListener = (token: string | null) => void;
type AuthFailureListener = () => void;

interface QueuedRequest {
  resolve: (token: string) => void;
  reject: (err: unknown) => void;
}

export class ApiService {
  private client: AxiosInstance;
  private token: string | null = null;
  private isRefreshing = false;
  private failedQueue: QueuedRequest[] = [];
  private tokenListeners: TokenListener[] = [];
  private authFailureListeners: AuthFailureListener[] = [];

  constructor(clientInstance?: AxiosInstance) {
    this.client = clientInstance || axios.create({
      baseURL: API_BASE,
      withCredentials: true, // Always convey HttpOnly refresh token cookie
    });

    this.setupInterceptors();
  }

  getAxiosClient(): AxiosInstance {
    return this.client;
  }

  setToken(token: string | null) {
    this.token = token;
    this.tokenListeners.forEach((listener) => listener(token));
  }

  getToken(): string | null {
    return this.token;
  }

  onTokenChange(listener: TokenListener): () => void {
    this.tokenListeners.push(listener);
    return () => {
      this.tokenListeners = this.tokenListeners.filter((l) => l !== listener);
    };
  }

  onAuthFailure(listener: AuthFailureListener): () => void {
    this.authFailureListeners.push(listener);
    return () => {
      this.authFailureListeners = this.authFailureListeners.filter((l) => l !== listener);
    };
  }

  private notifyAuthFailure() {
    this.authFailureListeners.forEach((listener) => listener());
  }

  private processQueue(error: unknown, token: string | null = null) {
    this.failedQueue.forEach((promise) => {
      if (error) {
        promise.reject(error);
      } else if (token) {
        promise.resolve(token);
      }
    });
    this.failedQueue = [];
  }

  private setupInterceptors() {
    // 1. Request Interceptor: inject Bearer access token + CSRF/XHR headers
    this.client.interceptors.request.use((config: InternalAxiosRequestConfig) => {
      if (this.token && !config.headers.Authorization) {
        config.headers.Authorization = `Bearer ${this.token}`;
      }
      if (!config.headers['X-Requested-With']) {
        config.headers['X-Requested-With'] = 'XMLHttpRequest';
      }
      const method = (config.method || 'get').toLowerCase();
      if (['post', 'put', 'patch', 'delete'].includes(method)) {
        const xsrf = readCookie('XSRF-TOKEN');
        if (xsrf && !config.headers['X-XSRF-TOKEN']) {
          config.headers['X-XSRF-TOKEN'] = xsrf;
        }
      }
      return config;
    });

    // 2. Response Interceptor: handle 401 Unauthorized via HttpOnly cookie refresh
    this.client.interceptors.response.use(
      (response) => response,
      async (error: AxiosError) => {
        const originalRequest = error.config as InternalAxiosRequestConfig & { _retry?: boolean };

        if (!originalRequest) {
          return Promise.reject(this.formatError(error));
        }

        const isAuthEndpoint =
          originalRequest.url?.includes('/auth/login') ||
          originalRequest.url?.includes('/auth/dev-login') ||
          originalRequest.url?.includes('/auth/refresh') ||
          originalRequest.url?.includes('/auth/logout');

        // Do not attempt refresh on auth endpoints or if response is not 401
        if (error.response?.status !== 401 || isAuthEndpoint) {
          const formattedError = this.formatError(error);
          return Promise.reject(formattedError);
        }

        // Prevent infinite retry loops
        if (originalRequest._retry) {
          this.setToken(null);
          this.notifyAuthFailure();
          return Promise.reject(this.formatError(error));
        }

        // Handle concurrent 401 requests using single-flight queue
        if (this.isRefreshing) {
          return new Promise<string>((resolve, reject) => {
            this.failedQueue.push({ resolve, reject });
          })
            .then((newToken) => {
              originalRequest._retry = true;
              originalRequest.headers.Authorization = `Bearer ${newToken}`;
              return this.client.request(originalRequest);
            })
            .catch((err) => Promise.reject(this.formatError(err)));
        }

        originalRequest._retry = true;
        this.isRefreshing = true;

        try {
          // Attempt token refresh via backend endpoint (conveys HttpOnly cookie)
          const refreshResponse = await this.client.post<TokenResponse>('/auth/refresh');
          const newAccessToken = refreshResponse.data.accessToken;

          this.setToken(newAccessToken);
          this.processQueue(null, newAccessToken);

          originalRequest.headers.Authorization = `Bearer ${newAccessToken}`;
          return this.client.request(originalRequest);
        } catch (refreshErr) {
          this.processQueue(refreshErr, null);
          this.setToken(null);
          this.notifyAuthFailure();
          return Promise.reject(this.formatError(refreshErr));
        } finally {
          this.isRefreshing = false;
        }
      }
    );
  }

  private formatError(error: any): ApiError {
    if (error instanceof ApiError) {
      return error;
    }
    if (error?.response?.data) {
      const data = error.response.data as {
        message?: string;
        errorCode?: string;
        fieldErrors?: Record<string, string>;
        errors?: Record<string, string>;
      };
      const fieldErrors = data.fieldErrors || data.errors || {};
      const msg = data.message || data.errorCode || error.message || 'Request failed';
      return new ApiError(msg, error.response.status, data.errorCode, fieldErrors);
    }
    if (error instanceof Error) {
      return new ApiError(error.message);
    }
    return new ApiError(String(error));
  }

  // --- Auth APIs ---

  async login(username: string, password: string): Promise<TokenResponse> {
    const res = await this.client.post<TokenResponse>('/auth/login', { username, password });
    this.setToken(res.data.accessToken);
    return res.data;
  }

  async refresh(): Promise<TokenResponse> {
    const res = await this.client.post<TokenResponse>('/auth/refresh');
    this.setToken(res.data.accessToken);
    return res.data;
  }

  async getCurrentUser(): Promise<User> {
    const res = await this.client.get<User>('/auth/me');
    return res.data;
  }

  async logout(): Promise<void> {
    try {
      await this.client.post('/auth/logout');
    } catch {
      // Ignore network errors on logout to ensure local state cleanup
    } finally {
      this.setToken(null);
    }
  }

  async changePassword(currentPassword: string, newPassword: string): Promise<void> {
    await this.client.post('/auth/change-password', { currentPassword, newPassword });
    this.setToken(null);
  }

  async devLogin(role: 'REQUESTER' | 'AGENT' | 'RESOLVER' | 'ADMIN'): Promise<{ accessToken: string; user: User }> {
    const res = await this.client.post<{ accessToken: string; user: User }>('/auth/dev-login', { role });
    this.setToken(res.data.accessToken);
    return res.data;
  }

  // --- Tickets ---

  async submitTicket(
    title: string,
    description: string,
    submissionType: TicketType,
    affectedArea?: string,
    affectedService?: string,
    files: File[] = []
  ): Promise<{ id: number; ticketNumber: string; status: TicketStatus }> {
    const ticketData = {
      title,
      description,
      submissionType,
      category: affectedArea?.trim() || undefined,
      affectedService: affectedService?.trim() || undefined,
    };

    if (files.length > 0) {
      const formData = new FormData();
      formData.append(
        'ticket',
        new Blob([JSON.stringify(ticketData)], { type: 'application/json' })
      );
      files.forEach((f) => formData.append('files', f));

      const res = await this.client.post<{ id: number; ticketNumber: string; status: TicketStatus }>(
        '/tickets',
        formData
      );
      return res.data;
    }

    const res = await this.client.post<{ id: number; ticketNumber: string; status: TicketStatus }>(
      '/tickets',
      ticketData
    );
    return res.data;
  }

  private normalizeComment(raw: any): TicketComment {
    return {
      ...raw,
      authorRole: raw?.authorRole ?? raw?.authorUsername ?? 'USER',
    };
  }

  private normalizeTicket<T extends TicketSummary>(raw: any): T {
    if (!raw) return raw;
    const req = raw.requester;
    return {
      ...raw,
      requesterName: raw.requesterName ?? req?.name ?? 'Requester',
      requesterDepartment: raw.requesterDepartment ?? req?.department ?? '',
      requesterEmpId: raw.requesterEmpId ?? req?.empId ?? '',
      requesterEmail: raw.requesterEmail ?? req?.email ?? '',
      requesterLocation: raw.requesterLocation ?? req?.location ?? '',
      requesterManager: raw.requesterManager ?? req?.manager,
      requesterContactPhone: raw.requesterContactPhone ?? req?.contactPhone,
      departmentId: raw.departmentId ?? null,
      departmentCode: raw.departmentCode ?? null,
      departmentName: raw.departmentName ?? null,
      comments: Array.isArray(raw.comments)
        ? raw.comments.map((c: any) => this.normalizeComment(c))
        : raw.comments,
      integrationLinks: raw.integrationLinks ?? [],
    } as T;
  }

  async getTickets(params?: {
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
    const { fromDate, toDate, createdFrom, createdTo, ...rest } = params || {};
    const queryParams = {
      ...rest,
      createdFrom: createdFrom ?? fromDate,
      createdTo: createdTo ?? toDate,
    };
    const res = await this.client.get<{ content: TicketSummary[]; totalElements: number; totalPages: number }>(
      '/tickets',
      { params: queryParams }
    );
    return {
      ...res.data,
      content: (res.data.content || []).map((t) => this.normalizeTicket<TicketSummary>(t)),
    };
  }

  async getMyTickets(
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
    const params =
      typeof pageOrParams === 'number'
        ? { page: pageOrParams, size: sizeArg }
        : { page: 0, size: 50, ...pageOrParams };
    const res = await this.client.get<{ content: TicketSummary[]; totalElements: number; totalPages: number }>(
      '/tickets/my',
      { params }
    );
    return {
      ...res.data,
      content: (res.data.content || []).map((t) => this.normalizeTicket<TicketSummary>(t)),
    };
  }

  async getTicketDetail(id: number): Promise<TicketDetail> {
    const res = await this.client.get<TicketDetail>(`/tickets/${id}`);
    return this.normalizeTicket<TicketDetail>(res.data);
  }

  async transitionTicket(
    id: number,
    targetStatus: TicketStatus,
    reason?: string,
    resolutionSummary?: string,
    rootCauseCategory?: string,
    duplicateOfTicketNumber?: string,
    expectedVersion?: number
  ): Promise<TicketDetail> {
    const config = expectedVersion !== undefined
      ? { headers: { 'If-Match': `"${expectedVersion}"` } }
      : undefined;
    const res = await this.client.post<TicketDetail>(`/tickets/${id}/transitions`, {
      targetStatus,
      reason: reason || `Transitioned to ${targetStatus}`,
      resolutionSummary,
      rootCauseCategory,
      duplicateOfTicketNumber,
      expectedVersion,
    }, config);
    return this.normalizeTicket<TicketDetail>(res.data);
  }

  async addAttachments(ticketId: number, files: File[]): Promise<any[]> {
    const formData = new FormData();
    files.forEach((f) => formData.append('files', f));
    const res = await this.client.post<any[]>(`/tickets/${ticketId}/attachments`, formData);
    return res.data;
  }

  async getTicketHistory(id: number): Promise<TicketStatusHistory[]> {
    const res = await this.client.get<TicketStatusHistory[]>(`/tickets/${id}/history`);
    return res.data;
  }

  async getComments(ticketId: number): Promise<TicketComment[]> {
    const res = await this.client.get<TicketComment[]>(`/tickets/${ticketId}/comments`);
    return (res.data || []).map((c) => this.normalizeComment(c));
  }

  async addComment(ticketId: number, commentText: string, isInternal: boolean): Promise<TicketComment> {
    const res = await this.client.post<TicketComment>(`/tickets/${ticketId}/comments`, {
      commentText,
      isInternal,
    });
    return this.normalizeComment(res.data);
  }

  // --- Attachments & Downloads (F-5A1-02) ---

  async downloadAttachment(attachmentId: number, fileName: string): Promise<void> {
    const res = await this.client.get(`/attachments/${attachmentId}/download`, {
      responseType: 'blob',
    });

    const rawContentType = res.headers?.['content-type'];
    const contentType = typeof rawContentType === 'string' ? rawContentType : 'application/octet-stream';
    const blob = new Blob([res.data], { type: contentType });
    const url = window.URL.createObjectURL(blob);

    try {
      const safeName = sanitizeDownloadFileName(fileName);
      const a = document.createElement('a');
      a.href = url;
      a.download = safeName;
      document.body.appendChild(a);
      a.click();
      document.body.removeChild(a);
    } finally {
      window.URL.revokeObjectURL(url);
    }
  }

  async downloadAttachmentByUrl(downloadUrl: string, fileName: string): Promise<void> {
    const requestPath = downloadUrl.startsWith(API_BASE)
      ? downloadUrl.substring(API_BASE.length)
      : downloadUrl;

    const res = await this.client.get(requestPath, {
      responseType: 'blob',
    });

    const rawContentType = res.headers?.['content-type'];
    const contentType = typeof rawContentType === 'string' ? rawContentType : 'application/octet-stream';
    const blob = new Blob([res.data], { type: contentType });
    const url = window.URL.createObjectURL(blob);

    try {
      const safeName = sanitizeDownloadFileName(fileName);
      const a = document.createElement('a');
      a.href = url;
      a.download = safeName;
      document.body.appendChild(a);
      a.click();
      document.body.removeChild(a);
    } finally {
      window.URL.revokeObjectURL(url);
    }
  }

  // --- Triage & Manual Review ---

  async getManualTriageQueue(page = 0, size = 20): Promise<{ content: TicketSummary[]; totalElements: number }> {
    const res = await this.client.get<{ content: TicketSummary[]; totalElements: number }>(
      '/triage/manual-queue',
      { params: { page, size } }
    );
    return {
      ...res.data,
      content: (res.data.content || []).map((t) => this.normalizeTicket<TicketSummary>(t)),
    };
  }

  async getTriageDepartments(): Promise<Department[]> {
    const res = await this.client.get<Department[]>('/triage/departments');
    return res.data;
  }

  async getTriageDetails(ticketId: number): Promise<TriageDetails> {
    const res = await this.client.get<TriageDetails>(`/triage/${ticketId}`);
    return res.data;
  }

  async overrideTriage(
    ticketId: number,
    departmentId: number,
    priority: TicketPriority,
    category: string,
    overrideReason: string,
    affectedService?: string,
    submissionType?: TicketType
  ): Promise<void> {
    await this.client.post(`/triage/${ticketId}/override`, {
      departmentId,
      priority,
      category,
      affectedService,
      submissionType,
      overrideReason,
    });
  }

  async confirmTriage(ticketId: number): Promise<void> {
    await this.client.post(`/triage/${ticketId}/confirm`);
  }

  // --- Assignments & Escalations ---

  async acceptTicket(
    ticketId: number,
    expectedVersion?: number,
    reason?: string
  ): Promise<TicketDetail> {
    const headers: Record<string, string> = {};
    if (expectedVersion !== undefined && expectedVersion !== null) {
      headers['If-Match'] = `"${expectedVersion}"`;
    }
    const res = await this.client.post<TicketDetail>(
      `/tickets/${ticketId}/accept`,
      { expectedVersion, reason },
      { headers }
    );
    return this.normalizeTicket<TicketDetail>(res.data);
  }

  async reassignTicket(
    ticketId: number,
    targetDepartmentId: number | undefined,
    targetUsername: string | undefined,
    assignedTeam: string | undefined,
    reason: string
  ): Promise<void> {
    await this.client.post(`/assignments/${ticketId}/reassign`, {
      targetDepartmentId,
      targetUsername,
      assignedTeam,
      reason,
    });
  }

  async escalateTicket(ticketId: number, escalationReason: string, newPriority?: TicketPriority): Promise<void> {
    await this.client.post(`/assignments/${ticketId}/escalate`, { escalationReason, newPriority });
  }

  async getAssignmentHistory(ticketId: number): Promise<any[]> {
    const res = await this.client.get<any[]>(`/assignments/${ticketId}/history`);
    return res.data;
  }

  async getAssignableUsers(departmentId?: number): Promise<AssigneeOption[]> {
    const res = await this.client.get<AssigneeOption[]>('/assignments/assignees', {
      params: departmentId !== undefined ? { departmentId } : undefined,
    });
    return res.data;
  }

  // --- External Integrations ---

  async createJiraIssue(ticketId: number, projectKey: string, issueType: string, summary: string): Promise<any> {
    const res = await this.client.post(`/integrations/jira/${ticketId}/create`, { projectKey, issueType, summary });
    return res.data;
  }

  async linkJiraIssue(ticketId: number, externalKey: string, externalUrl?: string): Promise<any> {
    const res = await this.client.post(`/integrations/jira/${ticketId}/link`, { externalKey, externalUrl });
    return res.data;
  }

  async syncJiraStatus(ticketId: number): Promise<void> {
    await this.client.post(`/integrations/jira/${ticketId}/sync`);
  }

  async getMyJiraConnection(): Promise<import('../types').JiraConnectionStatus> {
    const res = await this.client.get<import('../types').JiraConnectionStatus>('/integrations/jira/connection/me');
    return res.data;
  }

  async connectMyJiraAccount(payload: import('../types').ConnectJiraRequest): Promise<import('../types').JiraConnectionStatus> {
    const res = await this.client.put<import('../types').JiraConnectionStatus>('/integrations/jira/connection/me', payload);
    return res.data;
  }

  async disconnectMyJiraAccount(): Promise<void> {
    await this.client.delete('/integrations/jira/connection/me');
  }

  async createAdoWorkItem(ticketId: number, project: string, workItemType: string, title: string): Promise<any> {
    const res = await this.client.post(`/integrations/ado/${ticketId}/create`, { project, workItemType, title });
    return res.data;
  }

  async linkAdoWorkItem(ticketId: number, externalKey: string, externalUrl?: string): Promise<any> {
    const res = await this.client.post(`/integrations/ado/${ticketId}/link`, { externalKey, externalUrl });
    return res.data;
  }

  async syncAdoStatus(ticketId: number): Promise<void> {
    await this.client.post(`/integrations/ado/${ticketId}/sync`);
  }

  async getFailedIntegrations(page = 0, size = 20, systemType?: string): Promise<{ content: FailedIntegration[]; totalElements: number }> {
    const res = await this.client.get<{ content: FailedIntegration[]; totalElements: number }>(
      '/integrations/failed',
      { params: { page, size, systemType } }
    );
    return res.data;
  }

  async retryFailedIntegration(id: number): Promise<FailedIntegration> {
    const res = await this.client.post<FailedIntegration>(`/integrations/failed/${id}/retry`);
    return res.data;
  }

  // --- Admin Configuration & Audit ---

  async getConfigs(): Promise<SystemConfig[]> {
    const res = await this.client.get<SystemConfig[]>('/admin/configs');
    return res.data;
  }

  async updateConfig(key: string, configValue: string, reason?: string): Promise<SystemConfig> {
    const res = await this.client.put<SystemConfig>(`/admin/configs/${encodeURIComponent(key)}`, {
      configValue,
      reason,
    });
    return res.data;
  }

  async getDepartments(): Promise<Department[]> {
    const res = await this.client.get<Department[]>('/admin/departments');
    return res.data;
  }

  async createDepartment(code: string, name: string, description: string): Promise<Department> {
    const res = await this.client.post<Department>('/admin/departments', { code, name, description });
    return res.data;
  }

  async updateDepartment(id: number, payload: { name?: string; description?: string; isActive?: boolean }): Promise<Department> {
    const res = await this.client.put<Department>(`/admin/departments/${id}`, payload);
    return res.data;
  }

  async getRoutingRules(): Promise<RoutingRule[]> {
    const res = await this.client.get<RoutingRule[]>('/admin/routing-rules');
    return res.data;
  }

  async createRoutingRule(payload: {
    ruleName: string;
    categoryPattern: string;
    keywordPattern?: string;
    targetDepartmentId: number;
    priorityOrder?: number;
    active?: boolean;
  }): Promise<RoutingRule> {
    const res = await this.client.post<RoutingRule>('/admin/routing-rules', payload);
    return res.data;
  }

  async updateRoutingRule(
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
    const res = await this.client.put<RoutingRule>(`/admin/routing-rules/${id}`, payload);
    return res.data;
  }

  async deleteRoutingRule(id: number): Promise<void> {
    await this.client.delete(`/admin/routing-rules/${id}`);
  }

  async getSlaPolicies(): Promise<SlaPolicy[]> {
    const res = await this.client.get<SlaPolicy[]>('/admin/sla-policies');
    return res.data;
  }

  async createSlaPolicy(payload: {
    policyName: string;
    description?: string;
    calendarId?: number;
    isDefault?: boolean;
    isActive?: boolean;
    departmentId?: number;
    submissionType?: TicketType;
    priorityOrder?: number;
  }): Promise<SlaPolicy> {
    const res = await this.client.post<SlaPolicy>('/admin/sla-policies', payload);
    return res.data;
  }

  async upsertSlaPolicyTargets(
    policyId: number,
    targets: {
      priority: TicketPriority;
      responseTargetMinutes: number;
      resolutionTargetMinutes: number;
      warningThresholdPcts?: string;
      is24x7?: boolean;
    }[]
  ): Promise<SlaPolicyTarget[]> {
    const res = await this.client.put<SlaPolicyTarget[]>(`/admin/sla-policies/${policyId}/targets`, targets);
    return res.data;
  }

  async updateSlaPolicy(
    id: number,
    policyName: string,
    description: string,
    calendarId: number,
    isDefault: boolean,
    isActive: boolean
  ): Promise<SlaPolicy> {
    const res = await this.client.put<SlaPolicy>(`/admin/sla-policies/${id}`, {
      policyName,
      description,
      calendarId,
      isDefault,
      isActive,
    });
    return res.data;
  }

  async getCalendarHolidays(calendarId: number): Promise<CalendarHoliday[]> {
    const res = await this.client.get<CalendarHoliday[]>(`/admin/calendars/${calendarId}/holidays`);
    return res.data;
  }

  async addHoliday(calendarId: number, holidayDate: string, holidayName: string): Promise<CalendarHoliday> {
    const res = await this.client.post<CalendarHoliday>('/admin/calendars/holidays', {
      calendarId,
      holidayDate,
      holidayName,
    });
    return res.data;
  }

  async deleteHoliday(id: number): Promise<void> {
    await this.client.delete(`/admin/calendars/holidays/${id}`);
  }

  async getCalendars(): Promise<BusinessCalendar[]> {
    const res = await this.client.get<BusinessCalendar[]>('/admin/calendars');
    return res.data;
  }

  async createCalendar(payload: {
    calendarName: string;
    timezone?: string;
    workStartTime: string;
    workEndTime: string;
    workDays?: string;
    isDefault?: boolean;
  }): Promise<BusinessCalendar> {
    const res = await this.client.post<BusinessCalendar>('/admin/calendars', payload);
    return res.data;
  }

  async getNotificationRules(): Promise<NotificationRule[]> {
    const res = await this.client.get<NotificationRule[]>('/admin/notification-rules');
    return res.data;
  }

  async createNotificationRule(payload: {
    ruleName: string;
    eventType: string;
    channel: string;
    recipientSpec: string;
    active?: boolean;
  }): Promise<NotificationRule> {
    const res = await this.client.post<NotificationRule>('/admin/notification-rules', payload);
    return res.data;
  }

  async deleteNotificationRule(id: number): Promise<void> {
    await this.client.delete(`/admin/notification-rules/${id}`);
  }

  async getDeadLetterJobs(page = 0, size = 20): Promise<{ content: DeadLetterJob[]; totalElements: number }> {
    const res = await this.client.get<{ content: DeadLetterJob[]; totalElements: number }>('/admin/queue/dead-letter', {
      params: { page, size },
    });
    return res.data;
  }

  async replayDeadLetterJob(jobId: string): Promise<DeadLetterJob> {
    const res = await this.client.post<DeadLetterJob>(`/admin/queue/dead-letter/${encodeURIComponent(jobId)}/replay`);
    return res.data;
  }

  async getAuditLogs(
    page = 0,
    size = 50,
    entityType?: string,
    entityId?: string
  ): Promise<{ content: AuditLog[]; totalElements: number }> {
    const res = await this.client.get<{ content: AuditLog[]; totalElements: number }>('/admin/audit-logs', {
      params: { page, size, entityType, entityId },
    });
    return res.data;
  }

  async verifyAuditChain(): Promise<AuditVerificationResult> {
    const res = await this.client.post<AuditVerificationResult>('/admin/audit-logs/verify');
    return res.data;
  }

  async getAdminMembers(keyword?: string): Promise<AdminMember[]> {
    const res = await this.client.get<AdminMember[]>('/admin/users', {
      params: keyword ? { keyword } : undefined,
    });
    return res.data;
  }

  async createAdminMember(payload: CreateMemberRequest): Promise<CreateMemberResponse> {
    const res = await this.client.post<CreateMemberResponse>('/admin/users', payload);
    return res.data;
  }

  async updateAdminMemberRoles(userId: number, roles: string[]): Promise<AdminMember> {
    const res = await this.client.put<AdminMember>(`/admin/users/${userId}/roles`, { roles });
    return res.data;
  }

  async getSlaPolicyDocuments(): Promise<SlaPolicyDocument[]> {
    const res = await this.client.get<SlaPolicyDocument[]>('/admin/sla-policy-documents');
    return res.data;
  }

  async uploadSlaPolicyDocument(file: File): Promise<SlaPolicyDocument> {
    const formData = new FormData();
    formData.append('file', file);
    const res = await this.client.post<SlaPolicyDocument>('/admin/sla-policy-documents', formData);
    return res.data;
  }

  async activateSlaPolicyDocument(id: number): Promise<SlaPolicyDocument> {
    const res = await this.client.put<SlaPolicyDocument>(`/admin/sla-policy-documents/${id}/activate`);
    return res.data;
  }

  async downloadSlaPolicyDocument(id: number, fileName = 'sla-policy-document'): Promise<void> {
    const res = await this.client.get(`/admin/sla-policy-documents/${id}/download`, {
      responseType: 'blob',
    });

    const rawContentType = res.headers?.['content-type'];
    const contentType = typeof rawContentType === 'string' ? rawContentType : 'application/octet-stream';
    const blob = new Blob([res.data], { type: contentType });
    const url = window.URL.createObjectURL(blob);

    try {
      const safeName = sanitizeDownloadFileName(fileName);
      const a = document.createElement('a');
      a.href = url;
      a.download = safeName;
      document.body.appendChild(a);
      a.click();
      document.body.removeChild(a);
    } finally {
      window.URL.revokeObjectURL(url);
    }
  }
}

export const api = new ApiService();
