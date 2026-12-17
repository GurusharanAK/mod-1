import type {
  AdminMember,
  AuditLog,
  AuditVerificationResult,
  BusinessCalendar,
  CalendarHoliday,
  CreateMemberRequest,
  CreateMemberResponse,
  DeadLetterJob,
  Department,
  NotificationRule,
  RoutingRule,
  SlaPolicy,
  SlaPolicyDocument,
  SlaPolicyTarget,
  SystemConfig,
  TicketPriority,
  TicketType,
} from '../types';
import { apiClient, type ApiClient } from './apiClient';
import { triggerBlobDownload } from './ticketService';

export function createAdminService(client: ApiClient) {
  return {
    async getConfigs(): Promise<SystemConfig[]> {
      const res = await client.getAxiosClient().get<SystemConfig[]>('/admin/configs');
      return res.data;
    },

    async updateConfig(key: string, configValue: string, reason?: string): Promise<SystemConfig> {
      const res = await client
        .getAxiosClient()
        .put<SystemConfig>(`/admin/configs/${encodeURIComponent(key)}`, {
          configValue,
          reason,
        });
      return res.data;
    },

    async getDepartments(): Promise<Department[]> {
      const res = await client.getAxiosClient().get<Department[]>('/admin/departments');
      return res.data;
    },

    async createDepartment(code: string, name: string, description: string): Promise<Department> {
      const res = await client
        .getAxiosClient()
        .post<Department>('/admin/departments', { code, name, description });
      return res.data;
    },

    async updateDepartment(
      id: number,
      payload: { name?: string; description?: string; isActive?: boolean }
    ): Promise<Department> {
      const res = await client.getAxiosClient().put<Department>(`/admin/departments/${id}`, payload);
      return res.data;
    },

    async getRoutingRules(): Promise<RoutingRule[]> {
      const res = await client.getAxiosClient().get<RoutingRule[]>('/admin/routing-rules');
      return res.data;
    },

    async createRoutingRule(payload: {
      ruleName: string;
      categoryPattern: string;
      keywordPattern?: string;
      targetDepartmentId: number;
      priorityOrder?: number;
      active?: boolean;
    }): Promise<RoutingRule> {
      const res = await client.getAxiosClient().post<RoutingRule>('/admin/routing-rules', payload);
      return res.data;
    },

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
      const res = await client
        .getAxiosClient()
        .put<RoutingRule>(`/admin/routing-rules/${id}`, payload);
      return res.data;
    },

    async deleteRoutingRule(id: number): Promise<void> {
      await client.getAxiosClient().delete(`/admin/routing-rules/${id}`);
    },

    async getSlaPolicies(): Promise<SlaPolicy[]> {
      const res = await client.getAxiosClient().get<SlaPolicy[]>('/admin/sla-policies');
      return res.data;
    },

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
      const res = await client.getAxiosClient().post<SlaPolicy>('/admin/sla-policies', payload);
      return res.data;
    },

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
      const res = await client
        .getAxiosClient()
        .put<SlaPolicyTarget[]>(`/admin/sla-policies/${policyId}/targets`, targets);
      return res.data;
    },

    async updateSlaPolicy(
      id: number,
      policyName: string,
      description: string,
      calendarId: number,
      isDefault: boolean,
      isActive: boolean
    ): Promise<SlaPolicy> {
      const res = await client.getAxiosClient().put<SlaPolicy>(`/admin/sla-policies/${id}`, {
        policyName,
        description,
        calendarId,
        isDefault,
        isActive,
      });
      return res.data;
    },

    async getCalendarHolidays(calendarId: number): Promise<CalendarHoliday[]> {
      const res = await client
        .getAxiosClient()
        .get<CalendarHoliday[]>(`/admin/calendars/${calendarId}/holidays`);
      return res.data;
    },

    async addHoliday(
      calendarId: number,
      holidayDate: string,
      holidayName: string
    ): Promise<CalendarHoliday> {
      const res = await client.getAxiosClient().post<CalendarHoliday>('/admin/calendars/holidays', {
        calendarId,
        holidayDate,
        holidayName,
      });
      return res.data;
    },

    async deleteHoliday(id: number): Promise<void> {
      await client.getAxiosClient().delete(`/admin/calendars/holidays/${id}`);
    },

    async getCalendars(): Promise<BusinessCalendar[]> {
      const res = await client.getAxiosClient().get<BusinessCalendar[]>('/admin/calendars');
      return res.data;
    },

    async createCalendar(payload: {
      calendarName: string;
      timezone?: string;
      workStartTime: string;
      workEndTime: string;
      workDays?: string;
      isDefault?: boolean;
    }): Promise<BusinessCalendar> {
      const res = await client.getAxiosClient().post<BusinessCalendar>('/admin/calendars', payload);
      return res.data;
    },

    async getNotificationRules(): Promise<NotificationRule[]> {
      const res = await client
        .getAxiosClient()
        .get<NotificationRule[]>('/admin/notification-rules');
      return res.data;
    },

    async createNotificationRule(payload: {
      ruleName: string;
      eventType: string;
      channel: string;
      recipientSpec: string;
      active?: boolean;
    }): Promise<NotificationRule> {
      const res = await client
        .getAxiosClient()
        .post<NotificationRule>('/admin/notification-rules', payload);
      return res.data;
    },

    async deleteNotificationRule(id: number): Promise<void> {
      await client.getAxiosClient().delete(`/admin/notification-rules/${id}`);
    },

    async getDeadLetterJobs(
      page = 0,
      size = 20
    ): Promise<{ content: DeadLetterJob[]; totalElements: number }> {
      const res = await client
        .getAxiosClient()
        .get<{ content: DeadLetterJob[]; totalElements: number }>('/admin/queue/dead-letter', {
          params: { page, size },
        });
      return res.data;
    },

    async replayDeadLetterJob(jobId: string): Promise<DeadLetterJob> {
      const res = await client
        .getAxiosClient()
        .post<DeadLetterJob>(`/admin/queue/dead-letter/${encodeURIComponent(jobId)}/replay`);
      return res.data;
    },

    async getAuditLogs(
      page = 0,
      size = 50,
      entityType?: string,
      entityId?: string
    ): Promise<{ content: AuditLog[]; totalElements: number }> {
      const res = await client
        .getAxiosClient()
        .get<{ content: AuditLog[]; totalElements: number }>('/admin/audit-logs', {
          params: { page, size, entityType, entityId },
        });
      return res.data;
    },

    async verifyAuditChain(): Promise<AuditVerificationResult> {
      const res = await client
        .getAxiosClient()
        .post<AuditVerificationResult>('/admin/audit-logs/verify');
      return res.data;
    },

    async getAdminMembers(keyword?: string): Promise<AdminMember[]> {
      const res = await client.getAxiosClient().get<AdminMember[]>('/admin/users', {
        params: keyword ? { keyword } : undefined,
      });
      return res.data;
    },

    async createAdminMember(payload: CreateMemberRequest): Promise<CreateMemberResponse> {
      const res = await client
        .getAxiosClient()
        .post<CreateMemberResponse>('/admin/users', payload);
      return res.data;
    },

    async updateAdminMemberRoles(userId: number, roles: string[]): Promise<AdminMember> {
      const res = await client
        .getAxiosClient()
        .put<AdminMember>(`/admin/users/${userId}/roles`, { roles });
      return res.data;
    },

    async getSlaPolicyDocuments(): Promise<SlaPolicyDocument[]> {
      const res = await client
        .getAxiosClient()
        .get<SlaPolicyDocument[]>('/admin/sla-policy-documents');
      return res.data;
    },

    async uploadSlaPolicyDocument(file: File): Promise<SlaPolicyDocument> {
      const formData = new FormData();
      formData.append('file', file);
      const res = await client
        .getAxiosClient()
        .post<SlaPolicyDocument>('/admin/sla-policy-documents', formData);
      return res.data;
    },

    async activateSlaPolicyDocument(id: number): Promise<SlaPolicyDocument> {
      const res = await client
        .getAxiosClient()
        .put<SlaPolicyDocument>(`/admin/sla-policy-documents/${id}/activate`);
      return res.data;
    },

    async downloadSlaPolicyDocument(id: number, fileName = 'sla-policy-document'): Promise<void> {
      const res = await client
        .getAxiosClient()
        .get(`/admin/sla-policy-documents/${id}/download`, {
          responseType: 'blob',
        });
      triggerBlobDownload(res.data, res.headers?.['content-type'], fileName);
    },
  };
}

export const adminService = createAdminService(apiClient);
