import { describe, it, expect, vi, beforeEach } from 'vitest';
import { render, screen, fireEvent, waitFor } from '@testing-library/react';
import { ResolverConsole } from '../components/ResolverConsole';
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

    const ticketBtn = await screen.findByText('DOS-20261125-0201');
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

    expect(await screen.findByText('Unassigned (Dept Queue)')).toBeInTheDocument();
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

    const ticketBtn = await screen.findByText('DOS-20261125-0201');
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
});
