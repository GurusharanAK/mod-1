import { describe, it, expect, vi, beforeEach } from 'vitest';
import { render, screen, fireEvent, waitFor } from '@testing-library/react';
import { TicketHistoryView } from '../components/ticket/TicketHistoryView';
import { api } from '../services/api';
import type { TicketStatusHistory } from '../types';

vi.mock('../services/api', () => ({
  api: {
    getTicketHistory: vi.fn(),
  },
}));

describe('TicketHistoryView Component (F-12)', () => {
  const mockHistory: TicketStatusHistory[] = [
    {
      id: 1,
      fromStatus: null,
      toStatus: 'SUBMITTED',
      actorName: 'John Requester',
      actorType: 'REQUESTER',
      transitionReason: 'Ticket submitted via portal',
      createdAt: '2026-11-05T10:00:00Z',
    },
    {
      id: 2,
      fromStatus: 'SUBMITTED',
      toStatus: 'CLASSIFIED',
      actorName: 'AI Triage Engine',
      actorType: 'SYSTEM',
      transitionReason: 'Automated triage applied P2 priority',
      createdAt: '2026-11-05T10:05:00Z',
    },
    {
      id: 3,
      fromStatus: 'CLASSIFIED',
      toStatus: 'IN_PROGRESS',
      actorName: 'Alice Engineer',
      actorType: 'RESOLVER',
      transitionReason: 'Investigation started on primary cluster',
      createdAt: '2026-11-05T10:30:00Z',
    },
  ];

  beforeEach(() => {
    vi.clearAllMocks();
  });

  it('renders loading state initially', async () => {
    vi.mocked(api.getTicketHistory).mockReturnValue(new Promise(() => {}));

    render(<TicketHistoryView ticketId={101} />);

    expect(screen.getByTestId('history-loading')).toBeInTheDocument();
    expect(screen.getByText(/loading transition history/i)).toBeInTheDocument();
  });

  it('renders empty state when ticket has no transitions', async () => {
    vi.mocked(api.getTicketHistory).mockResolvedValue([]);

    render(<TicketHistoryView ticketId={101} />);

    await waitFor(() => {
      expect(screen.getByTestId('history-empty')).toBeInTheDocument();
    });
    expect(screen.getByText(/no lifecycle transitions recorded yet/i)).toBeInTheDocument();
  });

  it('renders error state when API call fails', async () => {
    vi.mocked(api.getTicketHistory).mockRejectedValue(new Error('Network error loading history'));

    render(<TicketHistoryView ticketId={101} />);

    await waitFor(() => {
      expect(screen.getByTestId('history-error')).toBeInTheDocument();
    });
    expect(screen.getByText(/network error loading history/i)).toBeInTheDocument();
  });

  it('renders full transition history with actor, statuses, and remarks', async () => {
    vi.mocked(api.getTicketHistory).mockResolvedValue(mockHistory);

    render(<TicketHistoryView ticketId={101} />);

    await waitFor(() => {
      expect(screen.getByTestId('history-list')).toBeInTheDocument();
    });

    const items = screen.getAllByTestId('history-item');
    expect(items).toHaveLength(3);

    // Verify actors
    expect(screen.getByText('John Requester')).toBeInTheDocument();
    expect(screen.getByText('AI Triage Engine')).toBeInTheDocument();
    expect(screen.getByText('Alice Engineer')).toBeInTheDocument();

    // Verify statuses
    expect(screen.getByText('INITIAL')).toBeInTheDocument();
    expect(screen.getAllByText('SUBMITTED')).toHaveLength(2);
    expect(screen.getAllByText('CLASSIFIED')).toHaveLength(2);
    expect(screen.getByText('IN PROGRESS')).toBeInTheDocument();

    // Verify reasons
    expect(screen.getByText('Ticket submitted via portal')).toBeInTheDocument();
    expect(screen.getByText('Automated triage applied P2 priority')).toBeInTheDocument();
    expect(screen.getByText('Investigation started on primary cluster')).toBeInTheDocument();
  });

  it('refreshes history when refresh button is clicked', async () => {
    vi.mocked(api.getTicketHistory).mockResolvedValue(mockHistory);

    render(<TicketHistoryView ticketId={101} />);

    await waitFor(() => {
      expect(screen.getByTestId('history-list')).toBeInTheDocument();
    });

    expect(api.getTicketHistory).toHaveBeenCalledTimes(1);

    const refreshBtn = screen.getByRole('button', { name: /refresh transition history/i });
    fireEvent.click(refreshBtn);

    await waitFor(() => {
      expect(api.getTicketHistory).toHaveBeenCalledTimes(2);
    });
  });
});
