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

  return (
    <header style={{
      background: 'rgba(17, 24, 39, 0.85)',
      backdropFilter: 'blur(16px)',
      borderBottom: '1px solid var(--border-subtle)',
      position: 'sticky',
      top: 0,
      zIndex: 50,
      padding: '0.75rem 2rem'
    }}>
      <div style={{
        maxWidth: 1400,
        margin: '0 auto',
        display: 'flex',
        alignItems: 'center',
        justifyContent: 'space-between',
        flexWrap: 'wrap',
        gap: '1rem'
      }}>
        {/* Brand & Module Identification */}
        <div style={{ display: 'flex', alignItems: 'center', gap: '0.875rem' }}>
          <div style={{
            background: 'var(--primary-gradient)',
            padding: '0.55rem',
            borderRadius: 'var(--radius-md)',
            display: 'flex',
            alignItems: 'center',
            justifyContent: 'center',
            boxShadow: 'var(--shadow-glow)'
          }}>
            <Shield size={22} color="#ffffff" />
          </div>
          <div>
            <div style={{ display: 'flex', alignItems: 'center', gap: '0.5rem' }}>
              <span style={{ fontFamily: 'var(--font-heading)', fontWeight: 800, fontSize: '1.125rem', letterSpacing: '-0.02em' }}>
                SupportHub
              </span>
              <span style={{
                background: 'rgba(99, 102, 241, 0.2)',
                color: '#818cf8',
                fontSize: '0.7rem',
                padding: '0.15rem 0.5rem',
                borderRadius: 'var(--radius-full)',
                fontWeight: 600
              }}>
                Delivery Operations Suite
              </span>
            </div>
            <div style={{ fontSize: '0.75rem', color: 'var(--text-secondary)' }}>
              Enterprise Issue Tracking &amp; AI Triage Engine
            </div>
          </div>
        </div>

        {/* Persona Switcher Bar - only show authorized roles */}
        <div style={{
          display: 'flex',
          alignItems: 'center',
          gap: '0.5rem',
          background: 'rgba(0,0,0,0.3)',
          padding: '0.3rem',
          borderRadius: 'var(--radius-lg)',
          border: '1px solid var(--border-subtle)'
        }}>
          {canAccess('REQUESTER') && (
            <button
              type="button"
              onClick={() => onSwitchRole('REQUESTER')}
              style={{
                display: 'flex',
                alignItems: 'center',
                gap: '0.4rem',
                padding: '0.45rem 0.85rem',
                borderRadius: 'var(--radius-md)',
                border: 'none',
                background: activeRole === 'REQUESTER' ? 'var(--primary)' : 'transparent',
                color: activeRole === 'REQUESTER' ? '#fff' : 'var(--text-secondary)',
                cursor: 'pointer',
                fontSize: '0.8125rem',
                fontWeight: 600,
                transition: 'var(--transition)'
              }}
            >
              <UserCheck size={15} />
              Requester
            </button>
          )}

          {canAccess('AGENT') && (
            <button
              type="button"
              onClick={() => onSwitchRole('AGENT')}
              style={{
                display: 'flex',
                alignItems: 'center',
                gap: '0.4rem',
                padding: '0.45rem 0.85rem',
                borderRadius: 'var(--radius-md)',
                border: 'none',
                background: activeRole === 'AGENT' ? 'var(--primary)' : 'transparent',
                color: activeRole === 'AGENT' ? '#fff' : 'var(--text-secondary)',
                cursor: 'pointer',
                fontSize: '0.8125rem',
                fontWeight: 600,
                transition: 'var(--transition)'
              }}
            >
              <Sparkles size={15} />
              Agent (Triage)
            </button>
          )}

          {canAccess('RESOLVER') && (
            <button
              type="button"
              onClick={() => onSwitchRole('RESOLVER')}
              style={{
                display: 'flex',
                alignItems: 'center',
                gap: '0.4rem',
                padding: '0.45rem 0.85rem',
                borderRadius: 'var(--radius-md)',
                border: 'none',
                background: activeRole === 'RESOLVER' ? 'var(--primary)' : 'transparent',
                color: activeRole === 'RESOLVER' ? '#fff' : 'var(--text-secondary)',
                cursor: 'pointer',
                fontSize: '0.8125rem',
                fontWeight: 600,
                transition: 'var(--transition)'
              }}
            >
              <Wrench size={15} />
              Resolver
            </button>
          )}

          {canAccess('ADMIN') && (
            <button
              type="button"
              onClick={() => onSwitchRole('ADMIN')}
              style={{
                display: 'flex',
                alignItems: 'center',
                gap: '0.4rem',
                padding: '0.45rem 0.85rem',
                borderRadius: 'var(--radius-md)',
                border: 'none',
                background: activeRole === 'ADMIN' ? 'var(--primary)' : 'transparent',
                color: activeRole === 'ADMIN' ? '#fff' : 'var(--text-secondary)',
                cursor: 'pointer',
                fontSize: '0.8125rem',
                fontWeight: 600,
                transition: 'var(--transition)'
              }}
            >
              <ShieldAlert size={15} />
              Admin
            </button>
          )}
        </div>

        {/* User Pill & Sign Out */}
        <div style={{ display: 'flex', alignItems: 'center', gap: '0.75rem' }}>
          {currentUser && (
            <div style={{
              display: 'flex',
              alignItems: 'center',
              gap: '0.75rem',
              background: 'var(--bg-glass)',
              padding: '0.4rem 0.8rem',
              borderRadius: 'var(--radius-full)',
              border: '1px solid var(--border-subtle)',
              fontSize: '0.8125rem'
            }}>
              <div style={{
                width: 8,
                height: 8,
                borderRadius: '50%',
                background: '#10b981',
                boxShadow: '0 0 8px #10b981'
              }} />
              <div>
                <span style={{ fontWeight: 600 }}>{currentUser.fullName}</span>
                <span style={{ color: 'var(--text-muted)', marginLeft: '0.35rem' }}>({currentUser.department})</span>
              </div>
            </div>
          )}

          {onLogout && (
            <button
              type="button"
              onClick={onLogout}
              aria-label="Sign out"
              title="Sign Out"
              style={{
                display: 'flex',
                alignItems: 'center',
                gap: '0.4rem',
                background: 'rgba(239, 68, 68, 0.1)',
                border: '1px solid rgba(239, 68, 68, 0.25)',
                color: '#f87171',
                padding: '0.45rem 0.75rem',
                borderRadius: 'var(--radius-md)',
                cursor: 'pointer',
                fontSize: '0.8125rem',
                fontWeight: 600,
                transition: 'var(--transition)',
              }}
            >
              <LogOut size={15} />
              <span>Sign Out</span>
            </button>
          )}
        </div>
      </div>
    </header>
  );
};
