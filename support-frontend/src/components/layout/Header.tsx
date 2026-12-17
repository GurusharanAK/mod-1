import React, { useEffect, useState } from 'react';
import type { JiraConnectionStatus, User } from '../../types';
import { api } from '../../services/api';
import { ModalDialog } from '../common/ModalDialog';
import { Shield, Sparkles, UserCheck, Wrench, ShieldAlert, LogOut, KeyRound, AlertCircle, CheckCircle2, Link2 } from 'lucide-react';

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

  const [jiraStatus, setJiraStatus] = useState<JiraConnectionStatus | null>(null);
  const [isJiraModalOpen, setIsJiraModalOpen] = useState(false);
  const [isUpdatingJiraToken, setIsUpdatingJiraToken] = useState(false);
  const [jiraSiteUrl, setJiraSiteUrl] = useState('');
  const [jiraEmail, setJiraEmail] = useState('');
  const [jiraApiToken, setJiraApiToken] = useState('');
  const [jiraLoading, setJiraLoading] = useState(false);
  const [jiraError, setJiraError] = useState<string | null>(null);
  const [jiraSuccess, setJiraSuccess] = useState<string | null>(null);

  const activeJiraStatus = currentUser ? jiraStatus : null;

  useEffect(() => {
    if (!currentUser || typeof api.getMyJiraConnection !== 'function') {
      return;
    }
    let active = true;
    api.getMyJiraConnection()
      .then((status) => {
        if (active) setJiraStatus(status);
      })
      .catch(() => {
        // Ignore background status fetch failure
      });
    return () => {
      active = false;
    };
  }, [currentUser]);

  const openJiraModal = () => {
    setJiraError(null);
    setJiraSuccess(null);
    setJiraSiteUrl(activeJiraStatus?.jiraSiteUrl || '');
    setJiraEmail(activeJiraStatus?.jiraEmail || currentUser?.email || '');
    setJiraApiToken('');
    setIsUpdatingJiraToken(false);
    setIsJiraModalOpen(true);
  };

  const closeJiraModal = () => {
    setIsJiraModalOpen(false);
    setJiraError(null);
    setJiraSuccess(null);
    setJiraApiToken('');
    setIsUpdatingJiraToken(false);
  };

  const handleConnectJira = async (e: React.FormEvent) => {
    e.preventDefault();
    setJiraError(null);
    setJiraSuccess(null);
    if (!jiraEmail.trim() || !jiraApiToken.trim()) {
      setJiraError('Jira email and API token are required.');
      return;
    }
    setJiraLoading(true);
    try {
      const updated = await api.connectMyJiraAccount({
        jiraSiteUrl: jiraSiteUrl.trim() || undefined,
        jiraEmail: jiraEmail.trim(),
        apiToken: jiraApiToken.trim(),
      });
      setJiraStatus(updated);
      setJiraApiToken('');
      setIsUpdatingJiraToken(false);
      setJiraSuccess(`Jira account linked (${updated.jiraEmail}).`);
    } catch (err: unknown) {
      setJiraError(err instanceof Error ? err.message : 'Failed to verify Jira credentials');
    } finally {
      setJiraLoading(false);
    }
  };

  const handleDisconnectJira = async () => {
    setJiraError(null);
    setJiraSuccess(null);
    setJiraLoading(true);
    try {
      await api.disconnectMyJiraAccount();
      setJiraStatus({ connected: false });
      setJiraApiToken('');
      setIsUpdatingJiraToken(false);
      setJiraSuccess('Jira account disconnected.');
    } catch (err: unknown) {
      setJiraError(err instanceof Error ? err.message : 'Failed to disconnect Jira account');
    } finally {
      setJiraLoading(false);
    }
  };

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
            onClick={openJiraModal}
            aria-label="Jira Account"
            title="Jira Account"
            className="sidebar-signout"
          >
            <Link2 size={15} aria-hidden="true" />
            <span>Jira Account</span>
            {activeJiraStatus?.connected && (
              <span
                aria-label="Jira Connected"
                style={{
                  marginLeft: 'auto',
                  width: '8px',
                  height: '8px',
                  borderRadius: '9999px',
                  backgroundColor: 'var(--status-success, #16a34a)',
                  display: 'inline-block',
                }}
              />
            )}
          </button>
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

      <ModalDialog
        isOpen={isJiraModalOpen}
        onClose={closeJiraModal}
        title="Jira Cloud Account"
        maxWidth="460px"
      >
        <div style={{ display: 'flex', flexDirection: 'column', gap: 'var(--space-1000)' }}>
          {jiraError && (
            <div className="notice notice-error" role="alert">
              <AlertCircle size={16} aria-hidden="true" />
              <span>{jiraError}</span>
            </div>
          )}
          {jiraSuccess && (
            <div className="notice notice-success" role="status">
              <CheckCircle2 size={16} aria-hidden="true" />
              <span>{jiraSuccess}</span>
            </div>
          )}

          {activeJiraStatus?.connected && !isUpdatingJiraToken ? (
            <div style={{ display: 'flex', flexDirection: 'column', gap: 'var(--space-750)' }}>
              <div className="card" style={{ padding: 'var(--space-750)', display: 'flex', flexDirection: 'column', gap: 'var(--space-300)', fontSize: 'var(--fs-850)' }}>
                <div><strong>Status:</strong> <span className="badge badge-success">Connected</span></div>
                <div><strong>Jira Email:</strong> {activeJiraStatus.jiraEmail}</div>
                {activeJiraStatus.jiraSiteUrl && <div><strong>Site URL:</strong> {activeJiraStatus.jiraSiteUrl}</div>}
                {activeJiraStatus.jiraAccountId && <div><strong>Account ID:</strong> <code>{activeJiraStatus.jiraAccountId}</code></div>}
              </div>
              <div style={{ display: 'flex', justifyContent: 'flex-end', gap: 'var(--space-500)', flexWrap: 'wrap' }}>
                <button type="button" onClick={closeJiraModal} className="btn btn-secondary">Close</button>
                <button type="button" onClick={() => setIsUpdatingJiraToken(true)} className="btn btn-secondary">
                  Update Token
                </button>
                <button type="button" onClick={handleDisconnectJira} disabled={jiraLoading} className="btn btn-danger">
                  {jiraLoading ? 'Disconnecting...' : 'Disconnect'}
                </button>
              </div>
            </div>
          ) : (
            <form onSubmit={handleConnectJira} style={{ display: 'flex', flexDirection: 'column', gap: 'var(--space-800)' }}>
              <div>
                <label htmlFor="header-jira-site-url" className="form-label">Jira Site URL (optional)</label>
                <input
                  id="header-jira-site-url"
                  type="url"
                  className="input"
                  placeholder="https://your-domain.atlassian.net"
                  value={jiraSiteUrl}
                  onChange={(e) => setJiraSiteUrl(e.target.value)}
                />
              </div>
              <div>
                <label htmlFor="header-jira-email" className="form-label">Jira Email *</label>
                <input
                  id="header-jira-email"
                  type="email"
                  className="input"
                  value={jiraEmail}
                  onChange={(e) => setJiraEmail(e.target.value)}
                  required
                />
              </div>
              <div>
                <label htmlFor="header-jira-token" className="form-label">Jira API Token *</label>
                <input
                  id="header-jira-token"
                  type="password"
                  className="input"
                  value={jiraApiToken}
                  onChange={(e) => setJiraApiToken(e.target.value)}
                  required
                />
                <div style={{ fontSize: 'var(--fs-750)', color: 'var(--text-muted)', marginTop: '4px' }}>
                  Generate a token at <code>id.atlassian.com/manage-profile/security/api-tokens</code>.
                </div>
              </div>
              <div style={{ display: 'flex', justifyContent: 'flex-end', gap: 'var(--space-500)', flexWrap: 'wrap' }}>
                <button type="button" onClick={closeJiraModal} className="btn btn-secondary">Cancel</button>
                <button type="submit" disabled={jiraLoading} className="btn btn-primary">
                  {jiraLoading ? 'Verifying...' : 'Verify & Connect'}
                </button>
              </div>
            </form>
          )}
        </div>
      </ModalDialog>
    </aside>
  );
};
