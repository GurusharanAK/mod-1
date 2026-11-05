import axios, { type AxiosError, type AxiosInstance, type InternalAxiosRequestConfig } from 'axios';
import type {
  AuditLog,
  AuditVerificationResult,
  CalendarHoliday,
  Department,
  FailedIntegration,
  SlaPolicy,
  SystemConfig,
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
    // 1. Request Interceptor: inject Bearer access token from in-memory state
    this.client.interceptors.request.use((config: InternalAxiosRequestConfig) => {
      if (this.token && !config.headers.Authorization) {
        config.headers.Authorization = `Bearer ${this.token}`;
      }
      return config;
    });

    // 2. Response Interceptor: handle 401 Unauthorized via HttpOnly cookie refresh
    this.client.interceptors.response.use(
      (response) => response,
      async (error: AxiosError) => {
        const originalRequest = error.config as InternalAxiosRequestConfig & { _retry?: boolean };

        if (!originalRequest) {
          return Promise.reject(error);
        }

        const isAuthEndpoint =
          originalRequest.url?.includes('/auth/login') ||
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

  private formatError(error: any): Error {
    if (error?.response?.data) {
      const data = error.response.data as { message?: string; errorCode?: string };
      const msg = data.message || data.errorCode || error.message;
      return new Error(msg);
    }
    if (error instanceof Error) {
      return error;
    }
    return new Error(String(error));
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
      category: affectedArea,
      affectedService,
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

  async getTickets(params?: {
    status?: string;
    departmentId?: string;
    priority?: string;
    keyword?: string;
    page?: number;
    size?: number;
  }): Promise<{ content: TicketSummary[]; totalElements: number; totalPages: number }> {
    const res = await this.client.get<{ content: TicketSummary[]; totalElements: number; totalPages: number }>(
      '/tickets',
      { params }
    );
    return res.data;
  }

  async getMyTickets(page = 0, size = 50): Promise<{ content: TicketSummary[]; totalElements: number; totalPages: number }> {
    const res = await this.client.get<{ content: TicketSummary[]; totalElements: number; totalPages: number }>(
      '/tickets/my',
      { params: { page, size } }
    );
    return res.data;
  }

  async getTicketDetail(id: number): Promise<TicketDetail> {
    const res = await this.client.get<TicketDetail>(`/tickets/${id}`);
    return res.data;
  }

  async transitionTicket(
    id: number,
    targetStatus: TicketStatus,
    reason?: string,
    resolutionSummary?: string,
    rootCauseCategory?: string
  ): Promise<TicketDetail> {
    const res = await this.client.post<TicketDetail>(`/tickets/${id}/transitions`, {
      targetStatus,
      reason: reason || `Transitioned to ${targetStatus}`,
      resolutionSummary,
      rootCauseCategory,
    });
    return res.data;
  }

  async getTicketHistory(id: number): Promise<TicketStatusHistory[]> {
    const res = await this.client.get<TicketStatusHistory[]>(`/tickets/${id}/history`);
    return res.data;
  }

  async addComment(ticketId: number, commentText: string, isInternal: boolean): Promise<void> {
    await this.client.post(`/tickets/${ticketId}/comments`, { commentText, isInternal });
  }

  // --- Triage & Manual Review ---

  async getManualTriageQueue(page = 0, size = 20): Promise<{ content: TicketSummary[]; totalElements: number }> {
    const res = await this.client.get<{ content: TicketSummary[]; totalElements: number }>(
      '/triage/manual-queue',
      { params: { page, size } }
    );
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
    overrideReason: string
  ): Promise<void> {
    await this.client.post(`/triage/${ticketId}/override`, {
      departmentId,
      priority,
      category,
      overrideReason,
    });
  }

  async confirmTriage(ticketId: number): Promise<void> {
    await this.client.post(`/triage/${ticketId}/confirm`);
  }

  // --- Assignments & Escalations ---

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

  // --- External Integrations ---

  async createJiraIssue(ticketId: number, projectKey: string, issueType: string, summary: string): Promise<any> {
    const res = await this.client.post(`/integrations/jira/${ticketId}/create`, { projectKey, issueType, summary });
    return res.data;
  }

  async createAdoWorkItem(ticketId: number, project: string, workItemType: string, title: string): Promise<any> {
    const res = await this.client.post(`/integrations/ado/${ticketId}/create`, { project, workItemType, title });
    return res.data;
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

  async getSlaPolicies(): Promise<SlaPolicy[]> {
    const res = await this.client.get<SlaPolicy[]>('/admin/sla-policies');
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
}

export const api = new ApiService();
