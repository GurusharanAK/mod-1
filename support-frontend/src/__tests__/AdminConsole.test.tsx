import { describe, it, expect, vi, beforeEach } from 'vitest';
import { render, screen, fireEvent, waitFor } from '@testing-library/react';
import { AdminConsole } from '../pages/admin/AdminConsole';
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

  it('allows admin to view Members tab, add a member with temporary password banner, and edit member roles', async () => {
    const existingAdminMember = {
      id: 999,
      username: 'admin',
      fullName: 'Admin Dave',
      email: 'admin@dos.local',
      employeeId: 'EMP-999',
      department: 'IT Operations',
      roles: ['ROLE_ADMINISTRATOR'],
      active: true,
      locked: false,
      createdAt: '2026-11-25T07:00:00Z',
    } as any;

    const existingMember = {
      id: 102,
      username: 'alice',
      fullName: 'Alice Requester',
      email: 'alice@dos.local',
      employeeId: 'EMP-102',
      department: 'Engineering',
      roles: ['ROLE_REQUESTER'],
      active: true,
      locked: false,
      createdAt: '2026-11-25T07:00:00Z',
    } as any;

    const createdMember = {
      id: 105,
      username: 'jordan.taylor',
      fullName: 'Jordan Taylor',
      email: 'jordan@dos.local',
      employeeId: 'EMP-A1B2C3D4',
      department: 'Engineering',
      roles: ['ROLE_REQUESTER', 'ROLE_RESOLVER'],
      active: true,
      locked: false,
      createdAt: '2026-12-04T10:00:00Z',
    } as any;

    const updatedAlice = {
      ...existingMember,
      roles: ['ROLE_REQUESTER', 'ROLE_SUPPORT_AGENT'],
    };

    vi.spyOn(api, 'getDepartments').mockResolvedValue([
      { id: 10, code: 'ENG', name: 'Engineering', description: 'Eng', isActive: true },
    ]);
    vi.spyOn(api, 'getAdminMembers')
      .mockResolvedValueOnce([existingAdminMember, existingMember])
      .mockResolvedValue([existingAdminMember, existingMember, createdMember]);
    const createSpy = vi.spyOn(api, 'createAdminMember').mockResolvedValue({
      member: createdMember,
      temporaryPassword: 'Temp#Pass9876!',
    });
    const updateRolesSpy = vi.spyOn(api, 'updateAdminMemberRoles').mockResolvedValue(updatedAlice);

    render(<AdminConsole />);
    await screen.findAllByRole('columnheader');

    // Switch to Members tab
    fireEvent.click(screen.getByRole('button', { name: /^members$/i }));
    expect(await screen.findByText('Alice Requester')).toBeInTheDocument();
    expect(screen.getByText('alice@dos.local')).toBeInTheDocument();

    // Add Member workflow
    fireEvent.click(screen.getByRole('button', { name: /add member/i }));
    const addDialog = await screen.findByRole('dialog');
    expect(addDialog).toHaveTextContent(/add organization member/i);

    fireEvent.change(screen.getByLabelText(/full name \*/i), { target: { value: 'Jordan Taylor' } });
    fireEvent.change(screen.getByLabelText(/email address \*/i), { target: { value: 'jordan@dos.local' } });
    fireEvent.change(screen.getByLabelText(/department \(optional\)/i), { target: { value: 'Engineering' } });
    fireEvent.click(screen.getByLabelText('Resolver'));
    fireEvent.click(screen.getByRole('button', { name: /create member/i }));

    await waitFor(() => {
      expect(createSpy).toHaveBeenCalledWith({
        name: 'Jordan Taylor',
        email: 'jordan@dos.local',
        roles: ['ROLE_REQUESTER', 'ROLE_RESOLVER'],
        department: 'Engineering',
      });
    });

    const tempPwdBanner = await screen.findByRole('status');
    expect(tempPwdBanner).toHaveTextContent('jordan@dos.local');
    expect(tempPwdBanner).toHaveTextContent('Temp#Pass9876!');
    expect(await screen.findByText('Jordan Taylor')).toBeInTheDocument();

    // Verify self-lockout guard disables Administrator checkbox when editing own account
    const editButtons = screen.getAllByRole('button', { name: /edit roles/i });
    fireEvent.click(editButtons[0]); // Admin Dave
    await screen.findByRole('dialog');
    expect(screen.getByLabelText('Administrator')).toBeDisabled();
    fireEvent.click(screen.getByRole('button', { name: /cancel/i }));

    // Edit Alice's roles
    const updatedEditButtons = screen.getAllByRole('button', { name: /edit roles/i });
    fireEvent.click(updatedEditButtons[1]); // Alice Requester
    const editDialog = await screen.findByRole('dialog');
    expect(editDialog).toHaveTextContent('Alice Requester');

    fireEvent.click(screen.getByLabelText('Support Agent'));
    fireEvent.click(screen.getByRole('button', { name: /save roles/i }));

    await waitFor(() => {
      expect(updateRolesSpy).toHaveBeenCalledWith(102, ['ROLE_REQUESTER', 'ROLE_SUPPORT_AGENT']);
    });

    const roleUpdateBanner = await screen.findByRole('status');
    expect(roleUpdateBanner).toHaveTextContent(/roles updated for alice requester/i);
    expect(roleUpdateBanner).toHaveTextContent(/active sessions.*revoked/i);
  });

  it('renders AI SLA Policy Document upload/version table and allows provider selection in configs', async () => {
    vi.spyOn(api, 'getConfigs').mockResolvedValue([
      {
        configKey: 'ai.triage.provider',
        configValue: 'CLAUDE',
        valueType: 'STRING',
        description: 'Active AI triage provider',
        updatedBy: 'SYSTEM_SEED',
        updatedAt: '2026-12-05T07:00:00Z',
      } as any,
    ]);
    const updateConfigSpy = vi.spyOn(api, 'updateConfig').mockResolvedValue({
      configKey: 'ai.triage.provider',
      configValue: 'GEMINI',
      valueType: 'STRING',
      description: 'Active AI triage provider',
      updatedBy: 'admin',
      updatedAt: '2026-12-05T07:05:00Z',
    } as any);

    const existingDoc = {
      id: 1,
      versionNumber: 1,
      fileName: 'sla-policy-v1.txt',
      contentType: 'text/plain',
      fileSizeBytes: 120,
      active: true,
      uploadedBy: 'admin',
      uploadedAt: '2026-12-05T07:00:00Z',
      extractedCharCount: 42,
      extractedTextPreview: 'P1: Critical production outage',
    };
    const uploadedDoc = {
      id: 2,
      versionNumber: 2,
      fileName: 'sla-policy-v2.pdf',
      contentType: 'application/pdf',
      fileSizeBytes: 2400,
      active: true,
      uploadedBy: 'admin',
      uploadedAt: '2026-12-05T07:10:00Z',
      extractedCharCount: 84,
      extractedTextPreview: 'P1: Payment gateway offline',
    };

    vi.spyOn(api, 'getSlaPolicies').mockResolvedValue([]);
    vi.spyOn(api, 'getCalendars').mockResolvedValue([
      { id: 1, calendarName: 'Default Cal', timezone: 'UTC', workStartTime: '09:00', workEndTime: '18:00', workDays: 'MON-FRI', isDefault: true },
    ]);
    vi.spyOn(api, 'getCalendarHolidays').mockResolvedValue([]);
    vi.spyOn(api, 'getSlaPolicyDocuments')
      .mockResolvedValueOnce([existingDoc])
      .mockResolvedValue([uploadedDoc, { ...existingDoc, active: false }]);
    const uploadDocSpy = vi.spyOn(api, 'uploadSlaPolicyDocument').mockResolvedValue(uploadedDoc);

    render(<AdminConsole />);
    await screen.findAllByRole('columnheader');

    // Switch to SLA Policies & Calendars tab and upload SLA policy document
    fireEvent.click(screen.getByRole('button', { name: /sla policies & calendars/i }));
    expect(await screen.findByText(/ai sla policy document/i)).toBeInTheDocument();
    expect(await screen.findByText('sla-policy-v1.txt')).toBeInTheDocument();

    const fileInput = screen.getByLabelText(/upload sla policy document/i);
    const pdfFile = new File(['%PDF-1.4 content'], 'sla-policy-v2.pdf', { type: 'application/pdf' });
    fireEvent.change(fileInput, { target: { files: [pdfFile] } });
    fireEvent.click(screen.getByRole('button', { name: /upload policy document/i }));

    await waitFor(() => {
      expect(uploadDocSpy).toHaveBeenCalledWith(pdfFile);
    });
    expect(await screen.findByRole('status')).toHaveTextContent(/uploaded sla policy v2/i);

    // Toggle extracted text preview
    fireEvent.click(screen.getByRole('button', { name: /preview extracted text/i }));
    expect(screen.getByText('P1: Payment gateway offline')).toBeInTheDocument();

    // Switch to Dynamic Configurations tab and select GEMINI for ai.triage.provider
    fireEvent.click(screen.getByRole('button', { name: /dynamic configurations/i }));
    const editBtn = await screen.findByRole('button', { name: /edit/i });
    fireEvent.click(editBtn);

    const providerSelect = await screen.findByLabelText(/ai triage provider/i);
    fireEvent.change(providerSelect, { target: { value: 'GEMINI' } });
    fireEvent.change(screen.getByLabelText(/mandatory change justification/i), {
      target: { value: 'Switch triage to Gemini' },
    });
    fireEvent.click(screen.getByRole('button', { name: /save & audit/i }));

    await waitFor(() => {
      expect(updateConfigSpy).toHaveBeenCalledWith('ai.triage.provider', 'GEMINI', 'Switch triage to Gemini');
    });
  });
});
