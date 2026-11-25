import { describe, it, expect, vi, beforeEach } from 'vitest';
import { render, screen, fireEvent, waitFor } from '@testing-library/react';
import { AdminConsole } from '../components/AdminConsole';
import { api } from '../services/api';
import * as AuthContextModule from '../context/AuthContext';

describe('AdminConsole Component', () => {
  beforeEach(() => {
    vi.restoreAllMocks();
    vi.spyOn(AuthContextModule, 'useAuth').mockReturnValue({
      user: {
        id: 999,
        username: 'admin',
        fullName: 'Admin Dave',
        email: 'admin@dos.local',
        employeeId: 'EMP-999',
        department: 'IT',
        roles: ['ROLE_ADMINISTRATOR'],
        active: true,
      },
      activeRole: 'ADMIN',
      isAuthenticated: true,
      isLoading: false,
      login: vi.fn(),
      devLogin: vi.fn(),
      logout: vi.fn(),
      switchRole: vi.fn(),
      isAuthorizedFor: () => true,
    });
    vi.spyOn(api, 'getAuditLogs').mockResolvedValue({
      content: [
        {
          id: 1,
          entityType: 'TICKET',
          entityId: 'DOS-1',
          action: 'TICKET_CREATED',
          actorId: 'requester',
          actorRole: 'ROLE_REQUESTER',
          currentHash: 'abcdef1234567890abcdef1234567890',
          previousHash: 'GENESIS_HASH_0000',
          createdAt: '2026-11-25T07:00:00Z',
        } as any,
      ],
      totalElements: 1,
      totalPages: 1,
    });
    vi.spyOn(api, 'getConfigs').mockResolvedValue([
      {
        configKey: 'triage.ai.confidence_threshold',
        configValue: '0.75',
        valueType: 'DECIMAL',
        description: 'Minimum confidence',
        updatedAt: '2026-11-25T07:00:00Z',
      } as any,
    ]);
  });

  it('renders Audit Ledger table headers with scope="col"', async () => {
    render(<AdminConsole />);

    const headers = await screen.findAllByRole('columnheader');
    expect(headers.length).toBe(7);
    headers.forEach((th) => {
      expect(th).toHaveAttribute('scope', 'col');
    });
  });

  it('opens Update Parameter ModalDialog from Configs tab and closes on Escape', async () => {
    render(<AdminConsole />);

    await screen.findAllByRole('columnheader');
    fireEvent.click(screen.getByRole('button', { name: /dynamic configurations/i }));

    const editBtn = await screen.findByRole('button', { name: /edit/i });
    fireEvent.click(editBtn);

    const dialog = await screen.findByRole('dialog');
    expect(dialog).toHaveAttribute('aria-modal', 'true');
    expect(screen.getByText(/update parameter: triage\.ai\.confidence_threshold/i)).toBeInTheDocument();

    // Let initial requestAnimationFrame(focusFirst) run, then move focus to justification and type
    await new Promise((r) => setTimeout(r, 30));
    const justification = screen.getByLabelText(/mandatory change justification/i);
    justification.focus();
    expect(document.activeElement).toBe(justification);
    fireEvent.change(justification, { target: { value: 'A' } });
    await new Promise((r) => setTimeout(r, 30));
    expect(document.activeElement).toBe(justification);

    fireEvent.keyDown(document, { key: 'Escape' });
    await waitFor(() => {
      expect(screen.queryByRole('dialog')).not.toBeInTheDocument();
    });
  });

  it('loads Ticket Queue & Ownership tab and allows admin to accept ticket and open detail modal', async () => {
    const adminQueueTicket = {
      id: 401,
      ticketNumber: 'DOS-20261125-0401',
      version: 2,
      title: 'Cross-team SSO outage',
      description: 'Users seeing 502 on login',
      submissionType: 'INCIDENT',
      category: 'Security',
      status: 'ASSIGNMENT_PENDING',
      priority: 'P1',
      assignedTeam: 'Security',
      requesterName: 'Alice',
      slaAtRisk: false,
      slaBreached: false,
      createdAt: '2026-11-25T07:00:00Z',
      updatedAt: '2026-11-25T07:05:00Z',
    } as any;

    const acceptedTicket = {
      ...adminQueueTicket,
      version: 3,
      status: 'IN_PROGRESS',
      assignedUserId: 999,
      assignedUserName: 'Admin Dave',
      slaPausedTotalSeconds: 0,
      attachments: [],
      comments: [],
      integrationLinks: [],
    } as any;

    vi.spyOn(api, 'getTickets')
      .mockResolvedValueOnce({ content: [adminQueueTicket], totalElements: 1, totalPages: 1 })
      .mockResolvedValue({ content: [acceptedTicket], totalElements: 1, totalPages: 1 });
    vi.spyOn(api, 'getTicketDetail').mockResolvedValue(acceptedTicket);
    vi.spyOn(api, 'getTicketHistory').mockResolvedValue([]);
    const acceptSpy = vi.spyOn(api, 'acceptTicket').mockResolvedValue(acceptedTicket);

    render(<AdminConsole />);
    await screen.findAllByRole('columnheader');

    fireEvent.click(screen.getByRole('button', { name: /ticket queue & ownership/i }));
    expect(await screen.findByText('DOS-20261125-0401')).toBeInTheDocument();

    const acceptBtn = await screen.findByRole('button', { name: /accept ticket/i });
    fireEvent.click(acceptBtn);

    await waitFor(() => {
      expect(acceptSpy).toHaveBeenCalledWith(401, 2);
    });
    expect(await screen.findByRole('status')).toHaveTextContent(/ownership accepted for dos-20261125-0401/i);
    expect(await screen.findByText('Owned by You')).toBeInTheDocument();

    fireEvent.click(screen.getByRole('button', { name: /view \/ manage/i }));
    const dialog = await screen.findByRole('dialog');
    expect(dialog).toHaveTextContent('DOS-20261125-0401');
  });

  it('renders accessible labels on routing & notification inputs and supports dynamic calendar selection', async () => {
    vi.spyOn(api, 'getDepartments').mockResolvedValue([
      { id: 10, code: 'ENG', name: 'Engineering', description: 'Eng', isActive: true, createdAt: '2026-11-25T00:00:00Z' },
    ]);
    vi.spyOn(api, 'getRoutingRules').mockResolvedValue([]);
    vi.spyOn(api, 'getNotificationRules').mockResolvedValue([]);
    vi.spyOn(api, 'getSlaPolicies').mockResolvedValue([]);
    vi.spyOn(api, 'getCalendars').mockResolvedValue([
      { id: 1, calendarName: 'Default Cal', timezone: 'UTC', workStartTime: '09:00', workEndTime: '18:00', workDays: 'MON-FRI', isDefault: true },
      { id: 2, calendarName: 'APAC Cal', timezone: 'Asia/Tokyo', workStartTime: '09:00', workEndTime: '18:00', workDays: 'MON-FRI', isDefault: false },
    ]);
    const holSpy = vi.spyOn(api, 'getCalendarHolidays').mockResolvedValue([]);

    render(<AdminConsole />);
    await screen.findAllByRole('columnheader');

    fireEvent.click(screen.getByRole('button', { name: /resolver departments/i }));
    expect(await screen.findByLabelText(/routing rule name/i)).toBeInTheDocument();
    expect(screen.getByLabelText(/category pattern/i)).toBeInTheDocument();
    expect(screen.getByLabelText(/target resolver department/i)).toBeInTheDocument();

    fireEvent.click(screen.getByRole('button', { name: /notification rules/i }));
    const eventInput = await screen.findByLabelText(/notification event type/i);
    expect(eventInput).toHaveAttribute('placeholder', expect.stringContaining('SLA_BREACH'));
    expect(screen.getByLabelText(/notification channel/i)).toBeInTheDocument();

    fireEvent.click(screen.getByRole('button', { name: /sla policies & calendars/i }));
    const calSelect = await screen.findByLabelText(/select business calendar/i);
    fireEvent.change(calSelect, { target: { value: '2' } });

    await waitFor(() => {
      expect(holSpy).toHaveBeenCalledWith(2);
    });
  });
});
