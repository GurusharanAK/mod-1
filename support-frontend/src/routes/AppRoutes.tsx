import { Sparkles } from 'lucide-react';
import { useAuth } from '../hooks/useAuth';
import { LoginPage } from '../pages/login/LoginPage';
import { Header } from '../components/layout/Header';
import { RequesterPortal } from '../pages/requester/RequesterPortal';
import { AgentConsole } from '../pages/agent/AgentConsole';
import { ResolverConsole } from '../pages/resolver/ResolverConsole';
import { AdminConsole } from '../pages/admin/AdminConsole';
import { ProtectedRoute } from './ProtectedRoute';

export function AppRoutes() {
  const { user, activeRole, isAuthenticated, isLoading, logout, switchRole, isAuthorizedFor } =
    useAuth();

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
    return <LoginPage />;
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
        <ProtectedRoute requiredRole={activeRole}>
          {activeRole === 'REQUESTER' && <RequesterPortal />}
          {activeRole === 'AGENT' && <AgentConsole />}
          {activeRole === 'RESOLVER' && <ResolverConsole />}
          {activeRole === 'ADMIN' && <AdminConsole />}
        </ProtectedRoute>
      </main>
    </div>
  );
}
