import { describe, it, expect, vi, beforeEach } from 'vitest';
import { render, screen, fireEvent, waitFor } from '@testing-library/react';
import { RequesterPortal } from '../pages/requester/RequesterPortal';
import { ApiError, api } from '../services/api';

describe('RequesterPortal Component', () => {
  beforeEach(() => {
    vi.restoreAllMocks();
  });

  it('renders accessible submission form with h1 heading and fieldset radio group', () => {
    render(<RequesterPortal />);

    expect(screen.getByRole('heading', { level: 1, name: /my support portal/i })).toBeInTheDocument();
    expect(screen.getByRole('group', { name: /submission type/i })).toBeInTheDocument();
    expect(screen.getByLabelText(/title \/ summary/i)).toBeInTheDocument();
    expect(screen.getByLabelText(/detailed description/i)).toBeInTheDocument();
  });

  it('displays inline ApiError fieldErrors without clearing user input values', async () => {
    vi.spyOn(api, 'submitTicket').mockRejectedValueOnce(
      new ApiError('Validation failed', 400, 'VALIDATION_ERROR', {
        title: 'Title must be descriptive',
        description: 'Description is too short',
      })
    );

    render(<RequesterPortal />);

    const titleInput = screen.getByLabelText(/title \/ summary/i) as HTMLInputElement;
    const descInput = screen.getByLabelText(/detailed description/i) as HTMLTextAreaElement;

    fireEvent.change(titleInput, { target: { value: 'API 502 error' } });
    fireEvent.change(descInput, { target: { value: 'Too brief' } });
    fireEvent.click(screen.getByRole('button', { name: /submit ticket/i }));

    expect(await screen.findByRole('alert')).toHaveTextContent('Validation failed');
    expect(screen.getByText('Title must be descriptive')).toBeInTheDocument();
    expect(screen.getByText('Description is too short')).toBeInTheDocument();
    expect(titleInput).toHaveAttribute('aria-invalid', 'true');
    expect(titleInput.value).toBe('API 502 error');
    expect(descInput.value).toBe('Too brief');
  });

  it('shows inline alert instead of window.alert when more than 5 files are selected', async () => {
    const alertSpy = vi.spyOn(window, 'alert').mockImplementation(() => {});
    render(<RequesterPortal />);

    const fileInput = screen.getByLabelText(/attach screenshots/i);
    const sixFiles = Array.from({ length: 6 }, (_, i) =>
      new File(['img'], `shot-${i}.png`, { type: 'image/png' })
    );

    fireEvent.change(fileInput, { target: { files: sixFiles } });

    expect(await screen.findByRole('alert')).toHaveTextContent(/maximum 5 image attachments/i);
    expect(alertSpy).not.toHaveBeenCalled();
  });

  it('opens ticket detail in accessible ModalDialog and closes on Escape key', async () => {
    vi.spyOn(api, 'getMyTickets').mockResolvedValueOnce({
      content: [
        {
          id: 42,
          ticketNumber: 'DOS-20261125-0042',
          title: 'VPN Gateway Drop',
          description: 'Drops every 10 minutes',
          submissionType: 'BUG',
          category: 'Network',
          status: 'IN_PROGRESS',
          priority: 'P2',
          slaAtRisk: false,
          slaBreached: false,
          createdAt: '2026-11-25T10:00:00Z',
          updatedAt: '2026-11-25T10:05:00Z',
        } as any,
      ],
      totalElements: 1,
      totalPages: 1,
    });
    vi.spyOn(api, 'getTicketDetail').mockResolvedValueOnce({
      id: 42,
      ticketNumber: 'DOS-20261125-0042',
      title: 'VPN Gateway Drop',
      description: 'Drops every 10 minutes',
      submissionType: 'BUG',
      status: 'IN_PROGRESS',
      priority: 'P2',
      slaPausedTotalSeconds: 0,
      attachments: [],
      comments: [],
    } as any);
    vi.spyOn(api, 'getTicketHistory').mockResolvedValueOnce([]);

    render(<RequesterPortal />);

    fireEvent.click(screen.getByRole('button', { name: /my submissions/i }));

    const ticketRow = await screen.findByText('DOS-20261125-0042');
    fireEvent.click(ticketRow);

    const dialog = await screen.findByRole('dialog');
    expect(dialog).toHaveAttribute('aria-modal', 'true');

    fireEvent.keyDown(document, { key: 'Escape' });
    await waitFor(() => {
      expect(screen.queryByRole('dialog')).not.toBeInTheDocument();
    });
  });

  it('renders clean bullet separator, confirms RESOLVED ticket closure with version, and supports keyboard Add Screenshots button', async () => {
    vi.spyOn(api, 'getMyTickets').mockResolvedValue({
      content: [
        {
          id: 55,
          ticketNumber: 'DOS-20261216-0055',
          version: 7,
          title: 'Resolved VPN Issue',
          description: 'Certificate renewed',
          submissionType: 'BUG',
          category: 'Network',
          status: 'RESOLVED',
          priority: 'P2',
          assignedTeam: 'IT Support',
          assignedUserName: 'Diana Resolver',
          slaAtRisk: false,
          slaBreached: false,
          createdAt: '2026-12-16T08:00:00Z',
          updatedAt: '2026-12-16T09:00:00Z',
        } as any,
      ],
      totalElements: 1,
      totalPages: 1,
    });
    vi.spyOn(api, 'getTicketDetail').mockResolvedValue({
      id: 55,
      ticketNumber: 'DOS-20261216-0055',
      version: 7,
      title: 'Resolved VPN Issue',
      description: 'Certificate renewed',
      submissionType: 'BUG',
      status: 'RESOLVED',
      priority: 'P2',
      resolutionSummary: 'Updated gateway cert',
      rootCauseCategory: 'CONFIG_ERROR',
      slaPausedTotalSeconds: 0,
      attachments: [],
      comments: [],
    } as any);
    vi.spyOn(api, 'getTicketHistory').mockResolvedValue([]);
    const addAttachmentsSpy = vi.spyOn(api, 'addAttachments').mockResolvedValueOnce([]);
    const transitionSpy = vi.spyOn(api, 'transitionTicket').mockResolvedValueOnce({
      id: 55,
      ticketNumber: 'DOS-20261216-0055',
      version: 8,
      title: 'Resolved VPN Issue',
      description: 'Certificate renewed',
      submissionType: 'BUG',
      status: 'CLOSED',
      priority: 'P2',
      slaPausedTotalSeconds: 0,
      attachments: [],
      comments: [],
    } as any);

    render(<RequesterPortal />);
    fireEvent.click(screen.getByRole('button', { name: /my submissions/i }));

    const row = await screen.findByText('DOS-20261216-0055');
    expect(screen.queryByText(/&bull;/)).not.toBeInTheDocument();
    expect(screen.getByText(/IT Support • Diana Resolver/)).toBeInTheDocument();

    fireEvent.click(row);
    await screen.findByRole('dialog');

    // Keyboard-accessible Add Screenshots button triggers file input and resets value
    const addShotsBtn = screen.getByRole('button', { name: /add screenshots/i });
    expect(addShotsBtn).toBeInTheDocument();
    const hiddenFileInput = screen.getByLabelText(/add screenshots to ticket/i) as HTMLInputElement;
    const png = new File(['png'], 'proof.png', { type: 'image/png' });
    fireEvent.change(hiddenFileInput, { target: { files: [png] } });
    await waitFor(() => {
      expect(addAttachmentsSpy).toHaveBeenCalledWith(55, [png]);
    });

    // Confirm & Close Ticket transitions to CLOSED passing version
    const closeBtn = screen.getByRole('button', { name: /confirm & close ticket/i });
    fireEvent.click(closeBtn);
    await waitFor(() => {
      expect(transitionSpy).toHaveBeenCalledWith(
        55,
        'CLOSED',
        'Requester confirmed resolution and closed ticket',
        undefined,
        undefined,
        undefined,
        7
      );
    });
  });

  it('starts affectedArea and affectedService empty, resets them on submit, and shows assigned dept/resolver in detail modal', async () => {
    const submitSpy = vi.spyOn(api, 'submitTicket').mockResolvedValueOnce({
      id: 90,
      ticketNumber: 'DOS-20261216-0090',
      status: 'SUBMITTED',
    });

    render(<RequesterPortal />);

    const areaInput = screen.getByLabelText(/affected area/i) as HTMLInputElement;
    const serviceInput = screen.getByLabelText(/affected service/i) as HTMLInputElement;
    expect(areaInput.value).toBe('');
    expect(serviceInput.value).toBe('');

    fireEvent.change(screen.getByLabelText(/title \/ summary/i), { target: { value: 'HR policy question' } });
    fireEvent.change(areaInput, { target: { value: 'HR' } });
    fireEvent.change(serviceInput, { target: { value: 'Policy Portal' } });
    fireEvent.change(screen.getByLabelText(/detailed description/i), { target: { value: 'Need verification of travel policy.' } });
    fireEvent.click(screen.getByRole('button', { name: /submit ticket/i }));

    await waitFor(() => {
      expect(submitSpy).toHaveBeenCalledWith('HR policy question', 'Need verification of travel policy.', 'BUG', 'HR', 'Policy Portal', []);
    });
    expect(areaInput.value).toBe('');
    expect(serviceInput.value).toBe('');

    // Verify departmentName and assignedUserName render in both list card and detail modal
    vi.spyOn(api, 'getMyTickets').mockResolvedValueOnce({
      content: [
        {
          id: 90,
          ticketNumber: 'DOS-20261216-0090',
          title: 'HR policy question',
          description: 'Need verification of travel policy.',
          submissionType: 'REQUEST',
          status: 'ASSIGNED',
          priority: 'P3',
          departmentId: 5,
          departmentCode: 'HR_OPS',
          departmentName: 'HR Operations',
          assignedUserName: 'Hannah HR',
          slaAtRisk: false,
          slaBreached: false,
          createdAt: '2026-12-16T09:00:00Z',
        } as any,
      ],
      totalElements: 1,
      totalPages: 1,
    });
    vi.spyOn(api, 'getTicketDetail').mockResolvedValueOnce({
      id: 90,
      ticketNumber: 'DOS-20261216-0090',
      title: 'HR policy question',
      description: 'Need verification of travel policy.',
      submissionType: 'REQUEST',
      status: 'ASSIGNED',
      priority: 'P3',
      departmentId: 5,
      departmentCode: 'HR_OPS',
      departmentName: 'HR Operations',
      assignedUserName: 'Hannah HR',
      slaPausedTotalSeconds: 0,
      attachments: [],
      comments: [],
    } as any);
    vi.spyOn(api, 'getTicketHistory').mockResolvedValueOnce([]);

    fireEvent.click(screen.getByRole('button', { name: /my submissions/i }));
    const row = await screen.findByText('DOS-20261216-0090');
    expect(screen.getByText(/HR Operations • Hannah HR/)).toBeInTheDocument();

    fireEvent.click(row);
    const dialog = await screen.findByRole('dialog');
    expect(dialog).toHaveTextContent(/Assigned Department:\s*HR Operations/);
    expect(dialog).toHaveTextContent(/Assigned Resolver:\s*Hannah HR/);
  });
});
