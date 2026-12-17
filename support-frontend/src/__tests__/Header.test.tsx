import { describe, it, expect, vi, beforeEach } from 'vitest';
import { render, screen, fireEvent, waitFor } from '@testing-library/react';
import { Header } from '../components/layout/Header';
import { api } from '../services/api';
import type { User } from '../types';

describe('Header Component & Change Password Modal', () => {
  const sampleUser: User = {
    id: 10,
    username: 'jdoe',
    employeeId: 'EMP-010',
    fullName: 'Jane Doe',
    email: 'jane@dos.local',
    department: 'Engineering',
    location: 'HQ',
    roles: ['ROLE_REQUESTER'],
  };

  beforeEach(() => {
    vi.restoreAllMocks();
  });

  it('opens Change Password modal, validates mismatch, and submits via api.changePassword', async () => {
    const changePasswordSpy = vi.spyOn(api, 'changePassword').mockResolvedValueOnce(undefined);

    render(
      <Header
        currentUser={sampleUser}
        activeRole="REQUESTER"
        onSwitchRole={vi.fn()}
        onLogout={vi.fn()}
      />
    );

    fireEvent.click(screen.getByRole('button', { name: /change password/i }));
    expect(await screen.findByRole('dialog')).toBeInTheDocument();

    const currentInput = screen.getByLabelText(/current password/i);
    const newInput = screen.getByLabelText(/^new password \*/i);
    const confirmInput = screen.getByLabelText(/confirm new password/i);

    fireEvent.change(currentInput, { target: { value: 'OldPass@123' } });
    fireEvent.change(newInput, { target: { value: 'NewStrongPass@123' } });
    fireEvent.change(confirmInput, { target: { value: 'Mismatch@123' } });
    fireEvent.click(screen.getByRole('button', { name: /update password/i }));

    expect(await screen.findByRole('alert')).toHaveTextContent(/do not match/i);
    expect(changePasswordSpy).not.toHaveBeenCalled();

    fireEvent.change(confirmInput, { target: { value: 'NewStrongPass@123' } });
    fireEvent.click(screen.getByRole('button', { name: /update password/i }));

    await waitFor(() => {
      expect(changePasswordSpy).toHaveBeenCalledWith('OldPass@123', 'NewStrongPass@123');
    });
    expect(await screen.findByRole('status')).toHaveTextContent(/password updated successfully/i);
  });

  it('displays API error alert when changePassword fails', async () => {
    vi.spyOn(api, 'changePassword').mockRejectedValueOnce(new Error('Current password is incorrect'));

    render(
      <Header
        currentUser={sampleUser}
        activeRole="REQUESTER"
        onSwitchRole={vi.fn()}
        onLogout={vi.fn()}
      />
    );

    fireEvent.click(screen.getByRole('button', { name: /change password/i }));
    fireEvent.change(screen.getByLabelText(/current password/i), { target: { value: 'WrongPass@1' } });
    fireEvent.change(screen.getByLabelText(/^new password \*/i), { target: { value: 'NewStrongPass@123' } });
    fireEvent.change(screen.getByLabelText(/confirm new password/i), { target: { value: 'NewStrongPass@123' } });
    fireEvent.click(screen.getByRole('button', { name: /update password/i }));

    expect(await screen.findByRole('alert')).toHaveTextContent('Current password is incorrect');
  });
});
