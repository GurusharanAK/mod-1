import type {
  AssigneeOption,
  ConnectJiraRequest,
  FailedIntegration,
  JiraConnectionStatus,
  TicketDetail,
  TicketPriority,
} from '../types';
import { apiClient, type ApiClient } from './apiClient';
import { normalizeTicket } from './ticketService';

export function createIntegrationService(client: ApiClient) {
  return {
    async acceptTicket(
      ticketId: number,
      expectedVersion?: number,
      reason?: string
    ): Promise<TicketDetail> {
      const headers: Record<string, string> = {};
      if (expectedVersion !== undefined && expectedVersion !== null) {
        headers['If-Match'] = `"${expectedVersion}"`;
      }
      const res = await client
        .getAxiosClient()
        .post<TicketDetail>(`/tickets/${ticketId}/accept`, { expectedVersion, reason }, { headers });
      return normalizeTicket<TicketDetail>(res.data);
    },

    async reassignTicket(
      ticketId: number,
      targetDepartmentId: number | undefined,
      targetUsername: string | undefined,
      assignedTeam: string | undefined,
      reason: string
    ): Promise<void> {
      await client.getAxiosClient().post(`/assignments/${ticketId}/reassign`, {
        targetDepartmentId,
        targetUsername,
        assignedTeam,
        reason,
      });
    },

    async escalateTicket(
      ticketId: number,
      escalationReason: string,
      newPriority?: TicketPriority
    ): Promise<void> {
      await client
        .getAxiosClient()
        .post(`/assignments/${ticketId}/escalate`, { escalationReason, newPriority });
    },

    async getAssignmentHistory(ticketId: number): Promise<any[]> {
      const res = await client.getAxiosClient().get<any[]>(`/assignments/${ticketId}/history`);
      return res.data;
    },

    async getAssignableUsers(departmentId?: number): Promise<AssigneeOption[]> {
      const res = await client.getAxiosClient().get<AssigneeOption[]>('/assignments/assignees', {
        params: departmentId !== undefined ? { departmentId } : undefined,
      });
      return res.data;
    },

    async createJiraIssue(
      ticketId: number,
      projectKey: string,
      issueType: string,
      summary: string
    ): Promise<any> {
      const res = await client
        .getAxiosClient()
        .post(`/integrations/jira/${ticketId}/create`, { projectKey, issueType, summary });
      return res.data;
    },

    async linkJiraIssue(
      ticketId: number,
      externalKey: string,
      externalUrl?: string
    ): Promise<any> {
      const res = await client
        .getAxiosClient()
        .post(`/integrations/jira/${ticketId}/link`, { externalKey, externalUrl });
      return res.data;
    },

    async syncJiraStatus(ticketId: number): Promise<void> {
      await client.getAxiosClient().post(`/integrations/jira/${ticketId}/sync`);
    },

    async getMyJiraConnection(): Promise<JiraConnectionStatus> {
      const res = await client
        .getAxiosClient()
        .get<JiraConnectionStatus>('/integrations/jira/connection/me');
      return res.data;
    },

    async connectMyJiraAccount(payload: ConnectJiraRequest): Promise<JiraConnectionStatus> {
      const res = await client
        .getAxiosClient()
        .put<JiraConnectionStatus>('/integrations/jira/connection/me', payload);
      return res.data;
    },

    async disconnectMyJiraAccount(): Promise<void> {
      await client.getAxiosClient().delete('/integrations/jira/connection/me');
    },

    async createAdoWorkItem(
      ticketId: number,
      project: string,
      workItemType: string,
      title: string
    ): Promise<any> {
      const res = await client
        .getAxiosClient()
        .post(`/integrations/ado/${ticketId}/create`, { project, workItemType, title });
      return res.data;
    },

    async linkAdoWorkItem(
      ticketId: number,
      externalKey: string,
      externalUrl?: string
    ): Promise<any> {
      const res = await client
        .getAxiosClient()
        .post(`/integrations/ado/${ticketId}/link`, { externalKey, externalUrl });
      return res.data;
    },

    async syncAdoStatus(ticketId: number): Promise<void> {
      await client.getAxiosClient().post(`/integrations/ado/${ticketId}/sync`);
    },

    async getFailedIntegrations(
      page = 0,
      size = 20,
      systemType?: string
    ): Promise<{ content: FailedIntegration[]; totalElements: number }> {
      const res = await client
        .getAxiosClient()
        .get<{ content: FailedIntegration[]; totalElements: number }>('/integrations/failed', {
          params: { page, size, systemType },
        });
      return res.data;
    },

    async retryFailedIntegration(id: number): Promise<FailedIntegration> {
      const res = await client
        .getAxiosClient()
        .post<FailedIntegration>(`/integrations/failed/${id}/retry`);
      return res.data;
    },
  };
}

export const integrationService = createIntegrationService(apiClient);
