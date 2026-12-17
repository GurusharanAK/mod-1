import { describe, it, expect, vi, beforeEach } from 'vitest';
import { render, screen, fireEvent, waitFor } from '@testing-library/react';
import { Login } from '../pages/login/LoginPage';
import * as AuthContextModule from '../context/AuthContext';

describe('Login Component', () => {
  const mockLogin = vi.fn();

  beforeEach(() => {
    vi.clearAllMocks();
    vi.spyOn(AuthContextModule, 'useAuth').mockReturnValue({
      user: null,
      activeRole: 'REQUESTER',
      isAuthenticated: false,
      isLoading: false,
      login: mockLogin,
      logout: vi.fn(),
      switchRole: vi.fn(),
      isAuthorizedFor: vi.fn(),
    });
  });

  it('renders login form with username, password, visibility toggle and submit button', () => {
    render(<Login />);

    expect(screen.getByLabelText(/username or corporate email/i)).toBeInTheDocument();
    expect(screen.getByLabelText(/^password$/i)).toBeInTheDocument();
    expect(screen.getByRole('button', { name: /show password/i })).toBeInTheDocument();
    expect(screen.getByRole('button', { name: /sign in/i })).toBeInTheDocument();
  });

  it('validates required fields and displays validation errors without submitting', async () => {
    render(<Login />);

    fireEvent.click(screen.getByRole('button', { name: /sign in/i }));

    expect(await screen.findByText(/username or email is required/i)).toBeInTheDocument();
    expect(screen.getByText(/password is required/i)).toBeInTheDocument();
    expect(mockLogin).not.toHaveBeenCalled();
  });

  it('toggles password visibility when toggle button is clicked', () => {
    render(<Login />);

    const passwordInput = screen.getByLabelText(/^password$/i);
    const toggleButton = screen.getByRole('button', { name: /show password/i });

    expect(passwordInput).toHaveAttribute('type', 'password');

    fireEvent.click(toggleButton);
    expect(passwordInput).toHaveAttribute('type', 'text');
    expect(screen.getByRole('button', { name: /hide password/i })).toBeInTheDocument();

    fireEvent.click(screen.getByRole('button', { name: /hide password/i }));
    expect(passwordInput).toHaveAttribute('type', 'password');
  });

  it('submits valid credentials and calls login successfully', async () => {
    mockLogin.mockResolvedValueOnce(undefined);

    render(<Login />);

    fireEvent.change(screen.getByLabelText(/username or corporate email/i), {
      target: { value: 'alice.requester' },
    });
    fireEvent.change(screen.getByLabelText(/^password$/i), {
      target: { value: 'SecurePass123!' },
    });

    fireEvent.click(screen.getByRole('button', { name: /sign in/i }));

    await waitFor(() => {
      expect(mockLogin).toHaveBeenCalledWith('alice.requester', 'SecurePass123!');
    });
  });

  it('displays clear authentication error messages on invalid credentials', async () => {
    mockLogin.mockRejectedValueOnce(new Error('Bad credentials: invalid username or password'));

    render(<Login />);

    fireEvent.change(screen.getByLabelText(/username or corporate email/i), {
      target: { value: 'unknown.user' },
    });
    fireEvent.change(screen.getByLabelText(/^password$/i), {
      target: { value: 'WrongPass' },
    });

    fireEvent.click(screen.getByRole('button', { name: /sign in/i }));

    expect(await screen.findByRole('alert')).toHaveTextContent(/invalid username or password/i);
  });
});
