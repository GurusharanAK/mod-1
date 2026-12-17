import type { ReactNode } from 'react';
import { ShieldX } from 'lucide-react';
import { useAuth, type DashboardRole } from '../hooks/useAuth';

interface ProtectedRouteProps {
  requiredRole: DashboardRole;
  children: ReactNode;
}

export function ProtectedRoute({ requiredRole, children }: ProtectedRouteProps) {
  const { user, isAuthorizedFor, switchRole } = useAuth();

  if (!isAuthorizedFor(requiredRole)) {
    return (
      <div className="card access-denied">
        <ShieldX size={48} aria-hidden="true" className="access-denied-icon" />
        <h2 className="access-denied-title">Access Denied</h2>
        <p className="access-denied-text">
          Your account ({user?.username}) does not have permission to access the {requiredRole} console.
        </p>
        <button
          onClick={() => switchRole('REQUESTER')}
          className="btn btn-primary"
        >
          Return to Requester Portal
        </button>
      </div>
    );
  }

  return <>{children}</>;
}
