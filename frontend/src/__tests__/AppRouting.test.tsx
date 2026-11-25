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

    // Branding says SUPPORT
    expect(await screen.findByText(/^SUPPORT$/i)).toBeInTheDocument();
    // Only role name displayed, demo persona name removed
    expect(screen.queryByText(/Alice Requester/i)).not.toBeInTheDocument();
    expect(screen.getAllByText(/^requester$/i).length).toBeGreaterThan(0);
    expect(screen.getByRole('button', { name: /sign out/i })).toBeInTheDocument();

    // Verify role switcher only displays 'Requester' for a requester user
    expect(screen.getByRole('button', { name: /^requester$/i })).toBeInTheDocument();
    expect(screen.queryByRole('button', { name: /administrator/i })).not.toBeInTheDocument();
    expect(screen.queryByRole('button', { name: /support agent/i })).not.toBeInTheDocument();
    expect(screen.queryByRole('button', { name: /resolver/i })).not.toBeInTheDocument();

    // Verify footer is removed
    expect(screen.queryByText(/Core Backend Online/i)).not.toBeInTheDocument();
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

    // Only role name displayed, demo persona name removed
    expect(await screen.findByText(/^SUPPORT$/i)).toBeInTheDocument();
    expect(screen.queryByText(/Admin User/i)).not.toBeInTheDocument();
    expect(screen.getAllByText(/^administrator$/i).length).toBeGreaterThan(0);

    // Admin should see all 4 tabs with updated role labels
    expect(screen.getByRole('button', { name: /^requester$/i })).toBeInTheDocument();
    expect(screen.getByRole('button', { name: /^support agent$/i })).toBeInTheDocument();
    expect(screen.getByRole('button', { name: /^resolver$/i })).toBeInTheDocument();
    expect(screen.getByRole('button', { name: /^administrator$/i })).toBeInTheDocument();

    // Verify footer is removed
    expect(screen.queryByText(/Core Backend Online/i)).not.toBeInTheDocument();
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
