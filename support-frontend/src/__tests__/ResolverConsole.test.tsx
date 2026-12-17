import { describe, it, expect, vi, beforeEach } from 'vitest';
import { render, screen, fireEvent, waitFor } from '@testing-library/react';
import { ResolverConsole } from '../pages/resolver/ResolverConsole';
import { api, ApiError } from '../services/api';
import * as AuthContextModule from '../context/AuthContext';

describe('ResolverConsole Component', () => {
  beforeEach(() => {
    vi.restoreAllMocks();
    vi.spyOn(AuthContextModule, 'useAuth').mockReturnValue({
      user: {
        id: 300,
        username: 'resolver',
        fullName: 'Charlie',
        email: 'charlie@dos.local',
        employeeId: 'EMP-300',
        department: 'Engineering',
        roles: ['ROLE_RESOLVER'],
        active: true,
      },
      activeRole: 'RESOLVER',
      isAuthenticated: true,
      isLoading: false,
      login: vi.fn(),
      devLogin: vi.fn(),
      logout: vi.fn(),
      switchRole: vi.fn(),
      isAuthorizedFor: () => true,
    });
    vi.spyOn(api, 'getTickets').mockResolvedValue({
      content: [
        {
          id: 201,
          ticketNumber: 'DOS-20261125-0201',
          title: 'Memory leak in worker',
          description: 'Heap climbs continuously',
          submissionType: 'BUG',
          category: 'Backend',
          status: 'IN_PROGRESS',
          priority: 'P1',
          slaAtRisk: true,
          slaBreached: false,
          createdAt: '2026-11-25T08:00:00Z',
          updatedAt: '2026-11-25T08:15:00Z',
        } as any,
      ],
      totalElements: 1,
      totalPages: 1,
    });
    vi.spyOn(api, 'getTicketDetail').mockResolvedValue({
      id: 201,
      ticketNumber: 'DOS-20261125-0201',
      title: 'Memory leak in worker',
      description: 'Heap climbs continuously',
      submissionType: 'BUG',
      status: 'IN_PROGRESS',
      priority: 'P1',
      slaPausedTotalSeconds: 0,
      attachments: [],
      comments: [],
      integrationLinks: [],
    } as any);
    vi.spyOn(api, 'getTicketHistory').mockResolvedValue([]);
  });

  it('opens Resolve Ticket ModalDialog cleanly and closes on Escape', async () => {
    render(<ResolverConsole />);

    const ticketBtn = (await screen.findAllByText('DOS-20261125-0201'))[0];
    fireEvent.click(ticketBtn);

    const resolveBtn = await screen.findByRole('button', { name: /resolve ticket/i });
    fireEvent.click(resolveBtn);

    const dialog = await screen.findByRole('dialog');
    expect(dialog).toHaveAttribute('aria-modal', 'true');
    expect(screen.getByText(/resolve ticket dos-20261125-0201/i)).toBeInTheDocument();

    fireEvent.keyDown(document, { key: 'Escape' });
    await waitFor(() => {
      expect(screen.queryByRole('dialog')).not.toBeInTheDocument();
    });
  });

  it('shows role=alert notification when loading tickets fails', async () => {
    vi.spyOn(api, 'getTickets').mockRejectedValueOnce(new Error('Resolver API timeout'));

    render(<ResolverConsole />);

    const alertBanner = await screen.findByRole('alert');
    expect(alertBanner).toHaveTextContent('Resolver API timeout');
    expect(screen.getByRole('button', { name: /dismiss notification/i })).toBeInTheDocument();
  });

  it('allows resolver to accept an unassigned ticket and updates badge to Owned by You', async () => {
    const queuedTicket = {
      id: 202,
      ticketNumber: 'DOS-20261125-0202',
      version: 3,
      title: 'Redis pool exhausted',
      description: 'Connection timeout in auth cache',
      submissionType: 'BUG',
      category: 'Backend',
      status: 'ASSIGNED',
      priority: 'P1',
      assignedTeam: 'Engineering',
      slaAtRisk: false,
      slaBreached: false,
      createdAt: '2026-11-25T08:00:00Z',
      updatedAt: '2026-11-25T08:15:00Z',
    } as any;

    const acceptedTicket = {
      ...queuedTicket,
      version: 4,
      status: 'IN_PROGRESS',
      assignedUserId: 300,
      assignedUserName: 'Charlie',
      slaPausedTotalSeconds: 0,
      attachments: [],
      comments: [],
      integrationLinks: [],
    } as any;

    vi.spyOn(api, 'getTickets')
      .mockResolvedValueOnce({ content: [queuedTicket], totalElements: 1, totalPages: 1 })
      .mockResolvedValue({ content: [acceptedTicket], totalElements: 1, totalPages: 1 });
    vi.spyOn(api, 'getTicketDetail').mockResolvedValue({ ...queuedTicket, slaPausedTotalSeconds: 0, attachments: [], comments: [], integrationLinks: [] });
    const acceptSpy = vi.spyOn(api, 'acceptTicket').mockResolvedValue(acceptedTicket);

    render(<ResolverConsole />);

    expect((await screen.findAllByText('Unassigned (Dept Queue)')).length).toBeGreaterThan(0);
    const acceptBtns = await screen.findAllByRole('button', { name: /accept ticket/i });
    fireEvent.click(acceptBtns[0]);

    await waitFor(() => {
      expect(acceptSpy).toHaveBeenCalledWith(202, 3);
    });

    const statusBanner = await screen.findByRole('status');
    expect(statusBanner).toHaveTextContent(/ownership accepted for dos-20261125-0202/i);
    expect((await screen.findAllByText('Owned by You')).length).toBeGreaterThan(0);
  });

  it('displays role=alert conflict message when acceptTicket returns 409', async () => {
    const queuedTicket = {
      id: 203,
      ticketNumber: 'DOS-20261125-0203',
      version: 1,
      title: 'Queue lock contention',
      description: 'Race condition',
      submissionType: 'BUG',
      category: 'Backend',
      status: 'ASSIGNED',
      priority: 'P2',
      assignedTeam: 'Engineering',
      slaAtRisk: false,
      slaBreached: false,
      createdAt: '2026-11-25T08:00:00Z',
      updatedAt: '2026-11-25T08:15:00Z',
    } as any;

    vi.spyOn(api, 'getTickets').mockResolvedValue({ content: [queuedTicket], totalElements: 1, totalPages: 1 });
    vi.spyOn(api, 'getTicketDetail').mockResolvedValue({ ...queuedTicket, slaPausedTotalSeconds: 0, attachments: [], comments: [], integrationLinks: [] });
    vi.spyOn(api, 'acceptTicket').mockRejectedValueOnce(new ApiError('Ticket was already accepted by another user', 409, 'CONCURRENT_MODIFICATION'));

    render(<ResolverConsole />);

    const acceptBtns = await screen.findAllByRole('button', { name: /accept ticket/i });
    fireEvent.click(acceptBtns[0]);

    const alertBanner = await screen.findByRole('alert');
    expect(alertBanner).toHaveTextContent(/already accepted by another user/i);
  });

  it('opens accessible Reject ModalDialog without window.prompt and submits REJECTED reason', async () => {
    const promptSpy = vi.spyOn(window, 'prompt').mockImplementation(() => null);
    const transitionSpy = vi.spyOn(api, 'transitionTicket').mockResolvedValue({
      id: 201,
      ticketNumber: 'DOS-20261125-0201',
      status: 'REJECTED',
      priority: 'P1',
      submissionType: 'BUG',
      title: 'Memory leak in worker',
      description: 'Heap climbs continuously',
      slaPausedTotalSeconds: 0,
      attachments: [],
      comments: [],
      integrationLinks: [],
    } as any);

    render(<ResolverConsole />);

    const ticketBtn = (await screen.findAllByText('DOS-20261125-0201'))[0];
    fireEvent.click(ticketBtn);

    const rejectBtn = await screen.findByRole('button', { name: /^reject$/i });
    fireEvent.click(rejectBtn);

    expect(promptSpy).not.toHaveBeenCalled();
    const dialog = await screen.findByRole('dialog');
    expect(dialog).toHaveTextContent(/reject ticket dos-20261125-0201/i);

    const reasonInput = screen.getByLabelText(/mandatory rejection reason/i);
    fireEvent.change(reasonInput, { target: { value: 'Duplicate non-reproducible external environment report' } });
    fireEvent.click(screen.getByRole('button', { name: /confirm rejection/i }));

    await waitFor(() => {
      expect(transitionSpy).toHaveBeenCalledWith(
        201,
        'REJECTED',
        'Duplicate non-reproducible external environment report',
        undefined,
        undefined,
        undefined,
        undefined
      );
    });
  });

  it('keeps REOPENED tickets in default ACTIVE workload, lists REOPENED filter, and shows Link copy in LINK mode', async () => {
    const reopenedTicket = {
      id: 204,
      ticketNumber: 'DOS-20261216-0204',
      version: 5,
      title: 'Reopened auth regression',
      description: 'Still failing after patch',
      submissionType: 'BUG',
      category: 'Auth',
      status: 'REOPENED',
      priority: 'P1',
      assignedTeam: 'Engineering',
      slaAtRisk: false,
      slaBreached: false,
      createdAt: '2026-12-16T08:00:00Z',
      updatedAt: '2026-12-16T09:00:00Z',
    } as any;

    vi.spyOn(api, 'getTickets').mockResolvedValue({
      content: [reopenedTicket],
      totalElements: 1,
      totalPages: 1,
    });
    vi.spyOn(api, 'getTicketDetail').mockResolvedValue({
      ...reopenedTicket,
      slaPausedTotalSeconds: 0,
      attachments: [],
      comments: [],
      integrationLinks: [],
    });

    render(<ResolverConsole />);

    const ticketBtn = (await screen.findAllByText('DOS-20261216-0204'))[0];
    expect(ticketBtn).toBeInTheDocument();

    const statusSelect = screen.getByLabelText(/filter tickets by status/i);
    expect(statusSelect).toHaveTextContent('Reopened');

    fireEvent.click(ticketBtn);

    // Jira LINK mode shows Link Issue
    fireEvent.click(await screen.findByRole('button', { name: /link jira bug/i }));
    fireEvent.click(screen.getByRole('button', { name: /link existing key/i }));
    expect(screen.getByRole('heading', { name: /link existing jira issue/i })).toBeInTheDocument();
    expect(screen.getByRole('button', { name: /^link issue$/i })).toBeInTheDocument();
    fireEvent.click(screen.getByRole('button', { name: /^cancel$/i }));

    // ADO LINK mode shows Link Work Item
    fireEvent.click(await screen.findByRole('button', { name: /link azure devops/i }));
    fireEvent.click(screen.getByRole('button', { name: /link existing id/i }));
    expect(screen.getByRole('heading', { name: /link existing azure devops work item/i })).toBeInTheDocument();
    expect(screen.getByRole('button', { name: /^link work item$/i })).toBeInTheDocument();
  });

  it('shows resolver department in header, ASSIGNMENT_PENDING filter option, and departmentName in list & detail view', async () => {
    const deptTicket = {
      id: 205,
      ticketNumber: 'DOS-20261216-0205',
      version: 2,
      title: 'Policy review request',
      description: 'Needs HR policy signoff',
      submissionType: 'REQUEST',
      status: 'ASSIGNMENT_PENDING',
      priority: 'P3',
      departmentId: 5,
      departmentCode: 'HR_OPS',
      departmentName: 'HR Operations',
      assignedTeam: 'HR Operations',
      slaAtRisk: false,
      slaBreached: false,
      createdAt: '2026-12-16T08:30:00Z',
    } as any;

    vi.spyOn(api, 'getTickets').mockResolvedValue({
      content: [deptTicket],
      totalElements: 1,
      totalPages: 1,
    });
    vi.spyOn(api, 'getTicketDetail').mockResolvedValue({
      ...deptTicket,
      slaPausedTotalSeconds: 0,
      attachments: [],
      comments: [],
      integrationLinks: [],
    });

    render(<ResolverConsole />);

    expect(screen.getByText('Dept: Engineering')).toBeInTheDocument();
    const statusSelect = screen.getByLabelText(/filter tickets by status/i);
    expect(statusSelect).toHaveTextContent('Assignment Pending');

    // Department name appears in both list item pill and detail metadata
    await waitFor(() => {
      expect(screen.getAllByText('HR Operations').length).toBeGreaterThanOrEqual(2);
    });
    expect(screen.getByText('Department / Team:')).toBeInTheDocument();
  });
});
