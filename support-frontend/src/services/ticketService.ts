import { sanitizeDownloadFileName } from '../utils/fileUtils';
import type {
  TicketComment,
  TicketDetail,
  TicketStatus,
  TicketStatusHistory,
  TicketSummary,
  TicketType,
} from '../types';
import { API_BASE, apiClient, type ApiClient } from './apiClient';

export function normalizeComment(raw: any): TicketComment {
  return {
    ...raw,
    authorRole: raw?.authorRole ?? raw?.authorUsername ?? 'USER',
  };
}

export function normalizeTicket<T extends TicketSummary>(raw: any): T {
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
      ? raw.comments.map((c: any) => normalizeComment(c))
      : raw.comments,
    integrationLinks: raw.integrationLinks ?? [],
  } as T;
}

export function triggerBlobDownload(
  data: BlobPart,
  rawContentType: unknown,
  fileName: string
): void {
  const contentType =
    typeof rawContentType === 'string' ? rawContentType : 'application/octet-stream';
  const blob = new Blob([data], { type: contentType });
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

export function createTicketService(client: ApiClient) {
  return {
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

        const res = await client
          .getAxiosClient()
          .post<{ id: number; ticketNumber: string; status: TicketStatus }>('/tickets', formData);
        return res.data;
      }

      const res = await client
        .getAxiosClient()
        .post<{ id: number; ticketNumber: string; status: TicketStatus }>('/tickets', ticketData);
      return res.data;
    },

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
      const res = await client
        .getAxiosClient()
        .get<{ content: TicketSummary[]; totalElements: number; totalPages: number }>('/tickets', {
          params: queryParams,
        });
      return {
        ...res.data,
        content: (res.data.content || []).map((t) => normalizeTicket<TicketSummary>(t)),
      };
    },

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
      const res = await client
        .getAxiosClient()
        .get<{ content: TicketSummary[]; totalElements: number; totalPages: number }>(
          '/tickets/my',
          { params }
        );
      return {
        ...res.data,
        content: (res.data.content || []).map((t) => normalizeTicket<TicketSummary>(t)),
      };
    },

    async getTicketDetail(id: number): Promise<TicketDetail> {
      const res = await client.getAxiosClient().get<TicketDetail>(`/tickets/${id}`);
      return normalizeTicket<TicketDetail>(res.data);
    },

    async transitionTicket(
      id: number,
      targetStatus: TicketStatus,
      reason?: string,
      resolutionSummary?: string,
      rootCauseCategory?: string,
      duplicateOfTicketNumber?: string,
      expectedVersion?: number
    ): Promise<TicketDetail> {
      const config =
        expectedVersion !== undefined
          ? { headers: { 'If-Match': `"${expectedVersion}"` } }
          : undefined;
      const res = await client.getAxiosClient().post<TicketDetail>(
        `/tickets/${id}/transitions`,
        {
          targetStatus,
          reason: reason || `Transitioned to ${targetStatus}`,
          resolutionSummary,
          rootCauseCategory,
          duplicateOfTicketNumber,
          expectedVersion,
        },
        config
      );
      return normalizeTicket<TicketDetail>(res.data);
    },

    async addAttachments(ticketId: number, files: File[]): Promise<any[]> {
      const formData = new FormData();
      files.forEach((f) => formData.append('files', f));
      const res = await client
        .getAxiosClient()
        .post<any[]>(`/tickets/${ticketId}/attachments`, formData);
      return res.data;
    },

    async getTicketHistory(id: number): Promise<TicketStatusHistory[]> {
      const res = await client.getAxiosClient().get<TicketStatusHistory[]>(`/tickets/${id}/history`);
      return res.data;
    },

    async getComments(ticketId: number): Promise<TicketComment[]> {
      const res = await client.getAxiosClient().get<TicketComment[]>(`/tickets/${ticketId}/comments`);
      return (res.data || []).map((c) => normalizeComment(c));
    },

    async addComment(
      ticketId: number,
      commentText: string,
      isInternal: boolean
    ): Promise<TicketComment> {
      const res = await client.getAxiosClient().post<TicketComment>(`/tickets/${ticketId}/comments`, {
        commentText,
        isInternal,
      });
      return normalizeComment(res.data);
    },

    async downloadAttachment(attachmentId: number, fileName: string): Promise<void> {
      const res = await client.getAxiosClient().get(`/attachments/${attachmentId}/download`, {
        responseType: 'blob',
      });
      triggerBlobDownload(res.data, res.headers?.['content-type'], fileName);
    },

    async downloadAttachmentByUrl(downloadUrl: string, fileName: string): Promise<void> {
      const requestPath = downloadUrl.startsWith(API_BASE)
        ? downloadUrl.substring(API_BASE.length)
        : downloadUrl;

      const res = await client.getAxiosClient().get(requestPath, {
        responseType: 'blob',
      });
      triggerBlobDownload(res.data, res.headers?.['content-type'], fileName);
    },
  };
}

export const ticketService = createTicketService(apiClient);
