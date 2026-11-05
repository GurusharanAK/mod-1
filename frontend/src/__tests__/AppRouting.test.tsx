import { describe, it, expect, vi, beforeEach } from 'vitest';
import { render, screen, fireEvent } from '@testing-library/react';
import { App } from '../App';
import { api } from '../services/api';
import type { User } from '../types';

describe('App Routing and Role-Based Authorization Guards', () => {
  const requesterUser: User = {
    id: 1,
    username: 'requester',
    employeeId: 'EMP-100',
    fullName: 'Alice Requester',
    email: 'alice@dos.local',
    department: 'Engineering',
    location: 'HQ',
    roles: ['ROLE_REQUESTER'],
  };

  const adminUser: User = {
    id: 99,
    username: 'admin',
    employeeId: 'EMP-999',
    fullName: 'Admin User',
    email: 'admin@dos.local',
    department: 'IT',
    location: 'HQ',
    roles: ['ROLE_ADMINISTRATOR', 'ROLE_SUPPORT_AGENT', 'ROLE_RESOLVER', 'ROLE_REQUESTER'],
  };

  beforeEach(() => {
    vi.clearAllMocks();
  });

  it('renders Login page when user is not authenticated', async () => {
    vi.spyOn(api, 'refresh').mockRejectedValueOnce(new Error('Session not found'));

    render(<App />);

    expect(await screen.findByRole('button', { name: /sign in/i })).toBeInTheDocument();
    expect(screen.queryByText(/sign out/i)).not.toBeInTheDocument();
  });

  it('restores session and renders Requester Portal for authenticated requester', async () => {
    vi.spyOn(api, 'refresh').mockResolvedValueOnce({
      accessToken: 'requester.token',
      tokenType: 'Bearer',
      expiresIn: 900,
      user: requesterUser,
    });
    vi.spyOn(api, 'getMyTickets').mockResolvedValueOnce({
      content: [],
      totalElements: 0,
      totalPages: 0,
    });

    render(<App />);

    expect(await screen.findByText(/Alice Requester/i)).toBeInTheDocument();
    expect(screen.getByRole('button', { name: /sign out/i })).toBeInTheDocument();

    // Verify persona switcher only displays 'Requester' for a requester user
    expect(screen.getByRole('button', { name: /^requester$/i })).toBeInTheDocument();
    expect(screen.queryByRole('button', { name: /admin/i })).not.toBeInTheDocument();
    expect(screen.queryByRole('button', { name: /agent/i })).not.toBeInTheDocument();
    expect(screen.queryByRole('button', { name: /resolver/i })).not.toBeInTheDocument();
  });

  it('renders all authorized persona tabs for administrator', async () => {
    vi.spyOn(api, 'refresh').mockResolvedValueOnce({
      accessToken: 'admin.token',
      tokenType: 'Bearer',
      expiresIn: 900,
      user: adminUser,
    });
    vi.spyOn(api, 'getConfigs').mockResolvedValueOnce([]);

    render(<App />);

    expect(await screen.findByText(/Admin User/i)).toBeInTheDocument();

    // Admin should see all 4 tabs
    expect(screen.getByRole('button', { name: /^requester$/i })).toBeInTheDocument();
    expect(screen.getByRole('button', { name: /agent/i })).toBeInTheDocument();
    expect(screen.getByRole('button', { name: /^resolver$/i })).toBeInTheDocument();
    expect(screen.getByRole('button', { name: /^admin$/i })).toBeInTheDocument();
  });

  it('signing out returns to the login page', async () => {
    vi.spyOn(api, 'refresh').mockResolvedValueOnce({
      accessToken: 'requester.token',
      tokenType: 'Bearer',
      expiresIn: 900,
      user: requesterUser,
    });
    vi.spyOn(api, 'logout').mockResolvedValueOnce(undefined);
    vi.spyOn(api, 'getMyTickets').mockResolvedValueOnce({
      content: [],
      totalElements: 0,
      totalPages: 0,
    });

    render(<App />);

    const signOutBtn = await screen.findByRole('button', { name: /sign out/i });
    fireEvent.click(signOutBtn);

    expect(await screen.findByRole('button', { name: /sign in/i })).toBeInTheDocument();
  });
});
