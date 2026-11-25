import { describe, it, expect, vi, beforeEach } from 'vitest';
import { api } from '../services/api';

describe('P1 API Client & Normalization Verification', () => {
  beforeEach(() => {
    vi.restoreAllMocks();
  });

  it('normalizes nested TicketResponse requester info into summary/detail fields', async () => {
    const client = (api as any).client;
    vi.spyOn(client, 'get').mockResolvedValueOnce({
      data: {
        content: [
          {
            id: 42,
            ticketNumber: 'DOS-20261125-0042',
            version: 1,
            title: 'VPN Gateway Down',
            description: 'Cannot connect',
            submissionType: 'INCIDENT',
            status: 'ASSIGNED',
            priority: 'P1',
            requester: {
              id: 7,
              empId: 'EMP-700',
              name: 'Requester',
              email: 'req@dos.local',
              department: 'Engineering',
              location: 'HQ',
              manager: 'Lead',
              contactPhone: '+1-555-0199',
            },
            slaAtRisk: true,
            slaBreached: false,
            slaPausedTotalSeconds: 0,
            comments: [
              {
                id: 1,
                authorName: 'Resolver',
                authorUsername: 'resolver',
                commentText: 'Checking logs',
                isInternal: false,
                createdAt: '2026-11-25T10:00:00Z',
              },
            ],
            integrationLinks: [
              {
                id: 3,
                systemType: 'JIRA',
                externalId: '100',
                externalKey: 'DOS-100',
                syncStatus: 'SYNCHRONIZED',
              },
            ],
            createdAt: '2026-11-25T09:00:00Z',
          },
        ],
        totalElements: 1,
        totalPages: 1,
      },
    });

    const res = await api.getTickets({ priority: 'P1', slaState: 'AT_RISK', keyword: 'VPN' });

    expect(client.get).toHaveBeenCalledWith('/tickets', {
      params: { priority: 'P1', slaState: 'AT_RISK', keyword: 'VPN' },
    });
    expect(res.content).toHaveLength(1);
    expect(res.content[0].requesterName).toBe('Requester');
    expect(res.content[0].requesterDepartment).toBe('Engineering');
    expect((res.content[0] as any).requesterContactPhone).toBe('+1-555-0199');
    expect((res.content[0] as any).comments[0].authorRole).toBe('resolver');
  });

  it('calls new P1 endpoints for attachments, link existing Jira, and DLQ replay', async () => {
    const client = (api as any).client;
    const postSpy = vi.spyOn(client, 'post').mockResolvedValue({ data: { status: 'PENDING' } });

    await api.addAttachments(10, [new File(['png'], 'shot.png', { type: 'image/png' })]);
    expect(postSpy).toHaveBeenCalledWith('/tickets/10/attachments', expect.any(FormData));

    await api.linkJiraIssue(10, 'PROJ-42');
    expect(postSpy).toHaveBeenCalledWith('/integrations/jira/10/link', {
      externalKey: 'PROJ-42',
      externalUrl: undefined,
    });

    const replayed = await api.replayDeadLetterJob('job-dlq-1');
    expect(postSpy).toHaveBeenCalledWith('/admin/queue/dead-letter/job-dlq-1/replay');
    expect(replayed.status).toBe('PENDING');
  });
});
