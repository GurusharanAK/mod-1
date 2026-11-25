import { describe, it, expect, vi, beforeEach } from 'vitest';
import { render, screen, fireEvent, waitFor } from '@testing-library/react';
import { AgentConsole } from '../components/AgentConsole';
import { api } from '../services/api';

describe('AgentConsole Component', () => {
  beforeEach(() => {
    vi.restoreAllMocks();
    vi.spyOn(api, 'getTickets').mockResolvedValue({
      content: [
        {
          id: 101,
          ticketNumber: 'DOS-20261125-0101',
          title: 'Low confidence routing ticket',
          description: 'Billing service latency spike',
          submissionType: 'INCIDENT',
          category: 'Performance',
          status: 'MANUAL_TRIAGE',
          priority: 'P2',
          slaAtRisk: false,
          slaBreached: false,
          createdAt: '2026-11-25T09:00:00Z',
          updatedAt: '2026-11-25T09:05:00Z',
        } as any,
      ],
      totalElements: 1,
      totalPages: 1,
    });
    vi.spyOn(api, 'getDepartments').mockResolvedValue([
      { id: 1, code: 'SRE', name: 'Site Reliability', description: 'Infra', active: true },
    ] as any);
    vi.spyOn(api, 'getTriageDepartments').mockResolvedValue([
      { id: 1, code: 'SRE', name: 'Site Reliability', description: 'Infra', active: true },
    ] as any);
    vi.spyOn(api, 'getTriageDetails').mockResolvedValue({
      id: 11,
      ticketId: 101,
      recommendedType: 'INCIDENT',
      recommendedCategory: 'Performance',
      recommendedDepartmentId: 1,
      recommendedDepartmentName: 'Site Reliability',
      recommendedPriority: 'P2',
      confidenceScore: 0.62,
      rationale: 'Low confidence sample',
      modelVersion: 'claude',
      promptVersion: 'v1.1.0',
      autoApplied: false,
    } as any);
    vi.spyOn(api, 'getTicketDetail').mockResolvedValue({
      id: 101,
      ticketNumber: 'DOS-20261125-0101',
      title: 'Low confidence routing ticket',
      description: 'Billing service latency spike',
      submissionType: 'INCIDENT',
      status: 'MANUAL_TRIAGE',
      priority: 'P2',
      slaPausedTotalSeconds: 0,
      attachments: [],
      comments: [],
    } as any);
    vi.spyOn(api, 'getTicketHistory').mockResolvedValue([]);
  });

  it('loads queue items and opens override ModalDialog with Escape support', async () => {
    render(<AgentConsole />);

    const items = await screen.findAllByText('DOS-20261125-0101');
    fireEvent.click(items[0]);

    const overrideBtn = await screen.findByRole('button', { name: /human override/i });
    fireEvent.click(overrideBtn);

    const dialog = await screen.findByRole('dialog');
    expect(dialog).toHaveAttribute('aria-modal', 'true');
    expect(screen.getByText(/human override for dos-20261125-0101/i)).toBeInTheDocument();

    fireEvent.keyDown(document, { key: 'Escape' });
    await waitFor(() => {
      expect(screen.queryByRole('dialog')).not.toBeInTheDocument();
    });
  });

  it('renders error alerts using role=alert and accessible dismiss button', async () => {
    vi.spyOn(api, 'getTickets').mockRejectedValueOnce(new Error('Pipeline offline'));

    render(<AgentConsole />);

    const alertBanner = await screen.findByRole('alert');
    expect(alertBanner).toHaveTextContent('Pipeline offline');
    expect(screen.getByRole('button', { name: /dismiss notification/i })).toBeInTheDocument();
  });
});
