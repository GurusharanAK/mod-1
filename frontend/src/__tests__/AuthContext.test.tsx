import { describe, it, expect, vi, beforeEach } from 'vitest';
import { renderHook, act, waitFor } from '@testing-library/react';
import React from 'react';
import { AuthProvider, useAuth } from '../context/AuthContext';
import { api } from '../services/api';
import type { User } from '../types';

describe('AuthContext and Session Lifecycle', () => {
  const mockUser: User = {
    id: 1,
    username: 'alice',
    employeeId: 'EMP-100',
    fullName: 'Alice Requester',
    email: 'alice@dos.local',
    department: 'Engineering',
    location: 'HQ',
    roles: ['ROLE_REQUESTER'],
  };

  const mockAdmin: User = {
    id: 99,
    username: 'admin',
    employeeId: 'EMP-999',
    fullName: 'Dave Administrator',
    email: 'admin@dos.local',
    department: 'IT',
    location: 'HQ',
    roles: ['ROLE_ADMINISTRATOR', 'ROLE_SUPPORT_AGENT'],
  };

  beforeEach(() => {
    vi.clearAllMocks();
  });

  it('restores session on mount using HttpOnly cookie refresh', async () => {
    vi.spyOn(api, 'refresh').mockResolvedValueOnce({
      accessToken: 'fresh.mock.jwt',
      tokenType: 'Bearer',
      expiresIn: 900,
      user: mockUser,
    });

    const wrapper = ({ children }: { children: React.ReactNode }) => <AuthProvider>{children}</AuthProvider>;
    const { result } = renderHook(() => useAuth(), { wrapper });

    expect(result.current.isLoading).toBe(true);

    await waitFor(() => {
      expect(result.current.isLoading).toBe(false);
    });

    expect(result.current.isAuthenticated).toBe(true);
    expect(result.current.user).toEqual(mockUser);
    expect(result.current.activeRole).toBe('REQUESTER');
  });

  it('handles failed refresh on mount by setting unauthenticated state', async () => {
    vi.spyOn(api, 'refresh').mockRejectedValueOnce(new Error('Refresh token cookie missing'));

    const wrapper = ({ children }: { children: React.ReactNode }) => <AuthProvider>{children}</AuthProvider>;
    const { result } = renderHook(() => useAuth(), { wrapper });

    await waitFor(() => {
      expect(result.current.isLoading).toBe(false);
    });

    expect(result.current.isAuthenticated).toBe(false);
    expect(result.current.user).toBeNull();
  });

  it('successful login updates user, authentication state, and assigns default role', async () => {
    vi.spyOn(api, 'refresh').mockRejectedValueOnce(new Error('No session'));
    vi.spyOn(api, 'login').mockResolvedValueOnce({
      accessToken: 'login.jwt.token',
      tokenType: 'Bearer',
      expiresIn: 900,
      user: mockAdmin,
    });

    const wrapper = ({ children }: { children: React.ReactNode }) => <AuthProvider>{children}</AuthProvider>;
    const { result } = renderHook(() => useAuth(), { wrapper });

    await waitFor(() => {
      expect(result.current.isLoading).toBe(false);
    });

    await act(async () => {
      await result.current.login('admin', 'SecurePassword123');
    });

    expect(result.current.isAuthenticated).toBe(true);
    expect(result.current.user?.username).toBe('admin');
    expect(result.current.activeRole).toBe('ADMIN');
  });

  it('logout calls backend logout endpoint and clears user state', async () => {
    vi.spyOn(api, 'refresh').mockResolvedValueOnce({
      accessToken: 'valid.token',
      tokenType: 'Bearer',
      expiresIn: 900,
      user: mockUser,
    });
    const logoutSpy = vi.spyOn(api, 'logout').mockResolvedValueOnce(undefined);

    const wrapper = ({ children }: { children: React.ReactNode }) => <AuthProvider>{children}</AuthProvider>;
    const { result } = renderHook(() => useAuth(), { wrapper });

    await waitFor(() => {
      expect(result.current.isAuthenticated).toBe(true);
    });

    await act(async () => {
      await result.current.logout();
    });

    expect(logoutSpy).toHaveBeenCalledTimes(1);
    expect(result.current.isAuthenticated).toBe(false);
    expect(result.current.user).toBeNull();
    expect(result.current.activeRole).toBe('REQUESTER');
  });

  it('enforces role-based authorization restrictions', async () => {
    vi.spyOn(api, 'refresh').mockResolvedValueOnce({
      accessToken: 'token',
      tokenType: 'Bearer',
      expiresIn: 900,
      user: mockUser, // Requester only
    });

    const wrapper = ({ children }: { children: React.ReactNode }) => <AuthProvider>{children}</AuthProvider>;
    const { result } = renderHook(() => useAuth(), { wrapper });

    await waitFor(() => {
      expect(result.current.isAuthenticated).toBe(true);
    });

    // Requester permissions
    expect(result.current.isAuthorizedFor('REQUESTER')).toBe(true);
    expect(result.current.isAuthorizedFor('AGENT')).toBe(false);
    expect(result.current.isAuthorizedFor('RESOLVER')).toBe(false);
    expect(result.current.isAuthorizedFor('ADMIN')).toBe(false);

    // Attempting to switch to unauthorized role fails
    act(() => {
      const allowed = result.current.switchRole('ADMIN');
      expect(allowed).toBe(false);
    });
    expect(result.current.activeRole).toBe('REQUESTER');
  });
});

