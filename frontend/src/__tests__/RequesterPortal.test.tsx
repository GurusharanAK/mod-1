import { describe, it, expect, vi, beforeEach } from 'vitest';
import { render, screen, fireEvent, waitFor } from '@testing-library/react';
import { RequesterPortal } from '../components/RequesterPortal';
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
});
