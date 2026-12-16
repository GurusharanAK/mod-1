import React, { useState } from 'react';
import type { User } from '../types';
import { api } from '../services/api';
import { ModalDialog } from './ModalDialog';
import { Shield, Sparkles, UserCheck, Wrench, ShieldAlert, LogOut, KeyRound, AlertCircle, CheckCircle2 } from 'lucide-react';

interface HeaderProps {
  currentUser: User | null;
  activeRole: 'REQUESTER' | 'AGENT' | 'RESOLVER' | 'ADMIN';
  onSwitchRole: (role: 'REQUESTER' | 'AGENT' | 'RESOLVER' | 'ADMIN') => void;
  onLogout?: () => void;
  isAuthorizedFor?: (role: 'REQUESTER' | 'AGENT' | 'RESOLVER' | 'ADMIN') => boolean;
  activeView?: string;
  onSelectView?: (view: string) => void;
}

const ROLE_LABELS: Record<'REQUESTER' | 'AGENT' | 'RESOLVER' | 'ADMIN', string> = {
  REQUESTER: 'Requester',
  AGENT: 'Support Agent',
  RESOLVER: 'Resolver',
  ADMIN: 'Administrator',
};

export const Header: React.FC<HeaderProps> = ({
  currentUser,
  activeRole,
  onSwitchRole,
  onLogout,
  isAuthorizedFor,
}) => {
  const [isChangePasswordOpen, setIsChangePasswordOpen] = useState(false);
  const [currentPassword, setCurrentPassword] = useState('');
  const [newPassword, setNewPassword] = useState('');
  const [confirmPassword, setConfirmPassword] = useState('');
  const [passwordLoading, setPasswordLoading] = useState(false);
  const [passwordError, setPasswordError] = useState<string | null>(null);
  const [passwordSuccess, setPasswordSuccess] = useState<string | null>(null);

  const openPasswordModal = () => {
    setCurrentPassword('');
    setNewPassword('');
    setConfirmPassword('');
    setPasswordError(null);
    setPasswordSuccess(null);
    setIsChangePasswordOpen(true);
  };

  const closePasswordModal = () => {
    setIsChangePasswordOpen(false);
    setPasswordError(null);
    setPasswordSuccess(null);
  };

  const handleChangePassword = async (e: React.FormEvent) => {
    e.preventDefault();
    setPasswordError(null);
    setPasswordSuccess(null);

    if (!currentPassword || !newPassword) {
      setPasswordError('Current and new passwords are required.');
      return;
    }
    if (newPassword.length < 8) {
      setPasswordError('New password must be at least 8 characters long.');
      return;
    }
    if (newPassword !== confirmPassword) {
      setPasswordError('New password and confirmation do not match.');
      return;
    }

    setPasswordLoading(true);
    try {
      await api.changePassword(currentPassword, newPassword);
      setCurrentPassword('');
      setNewPassword('');
      setConfirmPassword('');
      setPasswordSuccess('Password updated successfully. Please sign in again with your new password.');
    } catch (err: unknown) {
      const msg = err instanceof Error ? err.message : 'Failed to update password';
      setPasswordError(msg);
    } finally {
      setPasswordLoading(false);
    }
  };

  const canAccess = (role: 'REQUESTER' | 'AGENT' | 'RESOLVER' | 'ADMIN') => {
    if (isAuthorizedFor) return isAuthorizedFor(role);
    if (!currentUser || !currentUser.roles) return role === 'REQUESTER';
    if (currentUser.roles.includes('ROLE_ADMINISTRATOR')) return true;
    if (role === 'AGENT') return currentUser.roles.includes('ROLE_SUPPORT_AGENT');
    if (role === 'RESOLVER') return currentUser.roles.includes('ROLE_RESOLVER');
    return role === 'REQUESTER';
  };

  const navItems: { role: 'REQUESTER' | 'AGENT' | 'RESOLVER' | 'ADMIN'; icon: React.ReactNode }[] = [
    { role: 'REQUESTER', icon: <UserCheck size={16} aria-hidden="true" /> },
    { role: 'AGENT', icon: <Sparkles size={16} aria-hidden="true" /> },
    { role: 'RESOLVER', icon: <Wrench size={16} aria-hidden="true" /> },
    { role: 'ADMIN', icon: <ShieldAlert size={16} aria-hidden="true" /> },
  ];

  return (
    <aside className="app-sidebar">
      <div>
        <div className="sidebar-brand">
          <div className="brand-mark">
            <Shield size={20} aria-hidden="true" />
          </div>
          <span className="brand-name">SUPPORT</span>
        </div>

        <nav className="sidebar-nav" aria-label="Role views">
          {navItems.filter(({ role }) => canAccess(role)).map(({ role, icon }) => (
            <button
              key={role}
              type="button"
              onClick={() => onSwitchRole(role)}
              aria-current={activeRole === role ? 'page' : undefined}
              className={`nav-item${activeRole === role ? ' is-active' : ''}`}
            >
              {icon}
              <span>{ROLE_LABELS[role]}</span>
            </button>
          ))}
        </nav>
      </div>

      <div className="sidebar-footer">
        {currentUser && (
          <div className="sidebar-role">
            <span>{ROLE_LABELS[activeRole]}</span>
          </div>
        )}

        {currentUser && (
          <button
            type="button"
            onClick={openPasswordModal}
            aria-label="Change password"
            title="Change Password"
            className="sidebar-signout"
          >
            <KeyRound size={15} aria-hidden="true" />
            <span>Change Password</span>
          </button>
        )}

        {onLogout && (
          <button
            type="button"
            onClick={onLogout}
            aria-label="Sign out"
            title="Sign Out"
            className="sidebar-signout"
          >
            <LogOut size={15} aria-hidden="true" />
            <span>Sign Out</span>
          </button>
        )}
      </div>

      <ModalDialog
        isOpen={isChangePasswordOpen}
        onClose={closePasswordModal}
        title="Change Password"
        maxWidth="440px"
      >
        <form onSubmit={handleChangePassword} style={{ display: 'flex', flexDirection: 'column', gap: 'var(--space-1000)' }}>
          {passwordError && (
            <div className="notice notice-error" role="alert">
              <AlertCircle size={16} aria-hidden="true" />
              <span>{passwordError}</span>
            </div>
          )}
          {passwordSuccess && (
            <div className="notice notice-success" role="status">
              <CheckCircle2 size={16} aria-hidden="true" />
              <span>{passwordSuccess}</span>
            </div>
          )}

          <div>
            <label htmlFor="header-current-password" className="form-label">Current Password *</label>
            <input
              id="header-current-password"
              type="password"
              className="input"
              value={currentPassword}
              onChange={(e) => setCurrentPassword(e.target.value)}
              autoComplete="current-password"
              required
            />
          </div>

          <div>
            <label htmlFor="header-new-password" className="form-label">New Password *</label>
            <input
              id="header-new-password"
              type="password"
              className="input"
              value={newPassword}
              onChange={(e) => setNewPassword(e.target.value)}
              autoComplete="new-password"
              minLength={8}
              required
            />
          </div>

          <div>
            <label htmlFor="header-confirm-password" className="form-label">Confirm New Password *</label>
            <input
              id="header-confirm-password"
              type="password"
              className="input"
              value={confirmPassword}
              onChange={(e) => setConfirmPassword(e.target.value)}
              autoComplete="new-password"
              minLength={8}
              required
            />
          </div>

          <div style={{ display: 'flex', justifyContent: 'flex-end', gap: 'var(--space-500)', flexWrap: 'wrap' }}>
            <button type="button" onClick={closePasswordModal} className="btn btn-secondary">
              {passwordSuccess ? 'Close' : 'Cancel'}
            </button>
            {passwordSuccess && onLogout ? (
              <button type="button" onClick={onLogout} className="btn btn-primary">
                Sign In Again
              </button>
            ) : (
              <button type="submit" disabled={passwordLoading} className="btn btn-primary">
                {passwordLoading ? 'Updating...' : 'Update Password'}
              </button>
            )}
          </div>
        </form>
      </ModalDialog>
    </aside>
  );
};
