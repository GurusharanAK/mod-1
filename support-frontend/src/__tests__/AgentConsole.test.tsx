import { describe, it, expect, vi, beforeEach } from 'vitest';
import { render, screen, fireEvent, waitFor } from '@testing-library/react';
import { AgentConsole } from '../pages/agent/AgentConsole';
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

  it('displays Requester Dept, Assigned Dept, Assigned Resolver, and queue department pill, and resets modal state', async () => {
    const ticketOne = {
      id: 101,
      ticketNumber: 'DOS-20261216-0101',
      title: 'Policy verification issue',
      description: 'Company policy verification issue',
      submissionType: 'REQUEST',
      status: 'ASSIGNED',
      priority: 'P3',
      requesterName: 'Dana Administrator',
      requesterDepartment: 'IT Operations',
      departmentId: 5,
      departmentCode: 'HR_OPS',
      departmentName: 'HR Operations',
      assignedTeam: 'HR Operations',
      assignedUserName: 'Hannah HR',
      slaAtRisk: false,
      slaBreached: false,
      createdAt: '2026-12-16T09:00:00Z',
    } as any;

    const ticketTwo = {
      id: 102,
      ticketNumber: 'DOS-20261216-0102',
      title: 'HR issue',
      description: 'Short ticket without AI dept',
      submissionType: 'OTHER',
      status: 'MANUAL_TRIAGE',
      requesterName: 'Dana Administrator',
      requesterDepartment: 'IT Operations',
      slaAtRisk: false,
      slaBreached: false,
      createdAt: '2026-12-16T09:05:00Z',
    } as any;

    vi.spyOn(api, 'getTickets').mockResolvedValue({
      content: [ticketOne, ticketTwo],
      totalElements: 2,
      totalPages: 1,
    });
    vi.spyOn(api, 'getTriageDepartments').mockResolvedValue([
      { id: 1, code: 'IT_SUPPORT', name: 'IT Support', description: 'IT', isActive: true },
      { id: 5, code: 'HR_OPS', name: 'HR Operations', description: 'HR', isActive: true },
    ]);
    vi.spyOn(api, 'getTriageDetails').mockImplementation(async (id: number) => {
      if (id === 101) {
        return {
          ticketId: 101,
          recommendedDepartmentId: 5,
          recommendedDepartmentName: 'HR Operations',
          recommendedPriority: 'P3',
          confidenceScore: 0.88,
          rationale: 'Policy verification belongs to HR',
        } as any;
      }
      throw new Error('Not triaged');
    });
    vi.spyOn(api, 'getTicketDetail').mockImplementation(async (id: number) => ({
      ...(id === 101 ? ticketOne : ticketTwo),
      slaPausedTotalSeconds: 0,
      attachments: [],
      comments: [],
    }));
    const reassignSpy = vi.spyOn(api, 'reassignTicket').mockResolvedValue();

    render(<AgentConsole />);

    // Verify Requester Dept vs Assigned Dept & Assigned Resolver in overview and queue pill
    expect(await screen.findByText('Requester Dept:')).toBeInTheDocument();
    expect(screen.getByText('IT Operations')).toBeInTheDocument();
    expect(screen.getByText('Assigned Dept:')).toBeInTheDocument();
    expect(screen.getAllByText('HR Operations').length).toBeGreaterThanOrEqual(2);
    expect(screen.getByText('Assigned Resolver:')).toBeInTheDocument();
    expect(screen.getByText('Hannah HR')).toBeInTheDocument();

    // Reassign ticket and confirm form fields reset on next open
    fireEvent.click(screen.getByRole('button', { name: /^reassign$/i }));
    const deptSelect = await screen.findByLabelText(/^department$/i) as HTMLSelectElement;
    const teamInput = screen.getByLabelText(/assign to team/i) as HTMLInputElement;
    const userInput = screen.getByLabelText(/assign to username/i) as HTMLInputElement;
    const reasonInput = screen.getByLabelText(/reassignment reason/i) as HTMLTextAreaElement;

    fireEvent.change(deptSelect, { target: { value: '1' } });
    fireEvent.change(teamInput, { target: { value: 'IT Support' } });
    fireEvent.change(userInput, { target: { value: 'it_support001' } });
    fireEvent.change(reasonInput, { target: { value: 'Needs workstation check' } });
    fireEvent.click(screen.getAllByRole('button', { name: /^reassign$/i })[1]);

    await waitFor(() => {
      expect(reassignSpy).toHaveBeenCalledWith(101, 1, 'it_support001', 'IT Support', 'Needs workstation check');
    });

    fireEvent.click(screen.getByRole('button', { name: /^reassign$/i }));
    expect((await screen.findByLabelText(/^department$/i) as HTMLSelectElement).value).toBe('');
    expect((screen.getByLabelText(/assign to team/i) as HTMLInputElement).value).toBe('');
    expect((screen.getByLabelText(/assign to username/i) as HTMLInputElement).value).toBe('');
    fireEvent.keyDown(document, { key: 'Escape' });

    // Switching to ticket without triage details resets overrideDeptId to ''
    fireEvent.click((await screen.findAllByText('DOS-20261216-0102'))[0]);
    await waitFor(() => {
      expect(screen.getByText(/no automated ai triage profile/i)).toBeInTheDocument();
    });
    fireEvent.click(screen.getByRole('button', { name: /human override/i }));
    const overrideDeptSelect = (await screen.findByLabelText(/target resolver department/i)) as HTMLSelectElement;
    expect(overrideDeptSelect.value).toBe('');
  });
});
