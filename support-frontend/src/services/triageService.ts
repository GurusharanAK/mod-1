import type {
  Department,
  TicketPriority,
  TicketSummary,
  TicketType,
  TriageDetails,
} from '../types';
import { apiClient, type ApiClient } from './apiClient';
import { normalizeTicket } from './ticketService';

export function createTriageService(client: ApiClient) {
  return {
    async getManualTriageQueue(
      page = 0,
      size = 20
    ): Promise<{ content: TicketSummary[]; totalElements: number }> {
      const res = await client
        .getAxiosClient()
        .get<{ content: TicketSummary[]; totalElements: number }>('/triage/manual-queue', {
          params: { page, size },
        });
      return {
        ...res.data,
        content: (res.data.content || []).map((t) => normalizeTicket<TicketSummary>(t)),
      };
    },

    async getTriageDepartments(): Promise<Department[]> {
      const res = await client.getAxiosClient().get<Department[]>('/triage/departments');
      return res.data;
    },

    async getTriageDetails(ticketId: number): Promise<TriageDetails> {
      const res = await client.getAxiosClient().get<TriageDetails>(`/triage/${ticketId}`);
      return res.data;
    },

    async overrideTriage(
      ticketId: number,
      departmentId: number,
      priority: TicketPriority,
      category: string,
      overrideReason: string,
      affectedService?: string,
      submissionType?: TicketType
    ): Promise<void> {
      await client.getAxiosClient().post(`/triage/${ticketId}/override`, {
        departmentId,
        priority,
        category,
        affectedService,
        submissionType,
        overrideReason,
      });
    },

    async confirmTriage(ticketId: number): Promise<void> {
      await client.getAxiosClient().post(`/triage/${ticketId}/confirm`);
    },
  };
}

export const triageService = createTriageService(apiClient);
