import React from 'react';
import type { User } from '../types';
import { Shield, Sparkles, UserCheck, Wrench, ShieldAlert, LogOut } from 'lucide-react';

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
    </aside>
  );
};
