import { AuthProvider, useAuth } from './context/AuthContext';
import { Login } from './components/Login';
import { Header } from './components/Header';
import { RequesterPortal } from './components/RequesterPortal';
import { AgentConsole } from './components/AgentConsole';
import { ResolverConsole } from './components/ResolverConsole';
import { AdminConsole } from './components/AdminConsole';
import { Sparkles, ShieldX } from 'lucide-react';

function AppContent() {
  const { user, activeRole, isAuthenticated, isLoading, logout, switchRole, isAuthorizedFor } = useAuth();

  // 1. Initial Loading / Session Restoration Splash
  if (isLoading) {
    return (
      <div className="splash" role="status">
        <div className="spin">
          <Sparkles size={36} aria-hidden="true" />
        </div>
        <div className="splash-title">Connecting to SUPPORT...</div>
        <div className="splash-sub">Restoring secure session context</div>
      </div>
    );
  }

  // 2. Unauthenticated: Render Login Page
  if (!isAuthenticated) {
    return <Login />;
  }

  // 3. Authenticated: Render App Shell with Role-Protected Views
  return (
    <div className="app-shell">
      <Header
        currentUser={user}
        activeRole={activeRole}
        onSwitchRole={switchRole}
        onLogout={logout}
        isAuthorizedFor={isAuthorizedFor}
        activeView={activeRole}
        onSelectView={() => {}}
      />

      <main className="main-workspace">
        {!isAuthorizedFor(activeRole) ? (
          <div className="card access-denied">
            <ShieldX size={48} aria-hidden="true" className="access-denied-icon" />
            <h2 className="access-denied-title">Access Denied</h2>
            <p className="access-denied-text">
              Your account ({user?.username}) does not have permission to access the {activeRole} console.
            </p>
            <button
              onClick={() => switchRole('REQUESTER')}
              className="btn btn-primary"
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

