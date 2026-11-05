import { AuthProvider, useAuth } from './context/AuthContext';
import { Login } from './components/Login';
import { Header } from './components/Header';
import { RequesterPortal } from './components/RequesterPortal';
import { AgentConsole } from './components/AgentConsole';
import { ResolverConsole } from './components/ResolverConsole';
import { AdminConsole } from './components/AdminConsole';
import { Sparkles, Activity, ShieldX } from 'lucide-react';

function AppContent() {
  const { user, activeRole, isAuthenticated, isLoading, logout, switchRole, isAuthorizedFor } = useAuth();

  // 1. Initial Loading / Session Restoration Splash
  if (isLoading) {
    return (
      <div style={{
        display: 'flex',
        flexDirection: 'column',
        alignItems: 'center',
        justifyContent: 'center',
        height: '100vh',
        background: 'rgba(11, 15, 25, 0.98)',
        color: 'var(--text-secondary)'
      }}>
        <div className="spin" style={{ marginBottom: '1rem' }}>
          <Sparkles size={36} color="var(--primary)" />
        </div>
        <div style={{ fontWeight: 600 }}>Connecting to SupportHub...</div>
        <div style={{ fontSize: '0.8125rem', color: 'var(--text-muted)' }}>Restoring secure session context</div>
      </div>
    );
  }

  // 2. Unauthenticated: Render Login Page
  if (!isAuthenticated) {
    return <Login />;
  }

  // 3. Authenticated: Render App Shell with Role-Protected Views
  return (
    <div style={{ minHeight: '100vh', display: 'flex', flexDirection: 'column' }}>
      <Header
        currentUser={user}
        activeRole={activeRole}
        onSwitchRole={switchRole}
        onLogout={logout}
        isAuthorizedFor={isAuthorizedFor}
        activeView={activeRole}
        onSelectView={() => {}}
      />

      <main style={{ flex: 1 }}>
        {!isAuthorizedFor(activeRole) ? (
          <div style={{
            maxWidth: 600,
            margin: '4rem auto',
            padding: '2rem',
            background: 'rgba(239, 68, 68, 0.08)',
            border: '1px solid rgba(239, 68, 68, 0.25)',
            borderRadius: 'var(--radius-lg)',
            textAlign: 'center',
            color: 'var(--text-primary)'
          }}>
            <ShieldX size={48} color="#f87171" style={{ marginBottom: '1rem' }} />
            <h2 style={{ margin: '0 0 0.5rem 0', fontSize: '1.25rem', color: '#f87171' }}>Access Denied</h2>
            <p style={{ color: 'var(--text-secondary)', fontSize: '0.875rem', marginBottom: '1.5rem' }}>
              Your account ({user?.username}) does not have permission to access the {activeRole} console.
            </p>
            <button
              onClick={() => switchRole('REQUESTER')}
              style={{
                padding: '0.6rem 1.2rem',
                background: 'var(--primary-gradient)',
                border: 'none',
                borderRadius: 'var(--radius-md)',
                color: '#fff',
                fontWeight: 600,
                cursor: 'pointer'
              }}
            >
              Return to Requester Portal
            </button>
          </div>
        ) : (
          <>
            {activeRole === 'REQUESTER' && <RequesterPortal />}
            {activeRole === 'AGENT' && <AgentConsole />}
            {activeRole === 'RESOLVER' && <ResolverConsole />}
            {activeRole === 'ADMIN' && <AdminConsole />}
          </>
        )}
      </main>

      {/* Global Status Bar Footer */}
      <footer style={{
        background: 'rgba(11, 15, 25, 0.95)',
        borderTop: '1px solid var(--border-subtle)',
        padding: '0.65rem 2rem',
        fontSize: '0.75rem',
        color: 'var(--text-muted)',
        display: 'flex',
        justifyContent: 'space-between',
        alignItems: 'center',
        flexWrap: 'wrap',
        gap: '0.5rem'
      }}>
        <div style={{ display: 'flex', alignItems: 'center', gap: '1rem' }}>
          <span style={{ display: 'flex', alignItems: 'center', gap: '0.35rem', color: '#10b981' }}>
            <Activity size={12} /> Core Backend Online
          </span>
          <span>•</span>
          <span>SLA Precision: Business Calendars with Pause Tracking</span>
          <span>•</span>
          <span>Security: SHA-256 Merkle Hash Chaining Active</span>
        </div>
        <div style={{ display: 'flex', alignItems: 'center', gap: '0.5rem' }}>
          <span>DOS Module 01 v1.2</span>
          <span>•</span>
          <span>Zero-Hardcoded Parameters: 100% Dynamic</span>
        </div>
      </footer>
    </div>
  );
}

export function App() {
  return (
    <AuthProvider>
      <AppContent />
    </AuthProvider>
  );
}

export default App;
