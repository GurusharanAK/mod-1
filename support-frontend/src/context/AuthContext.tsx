import React, { createContext, useContext, useState, useEffect, type ReactNode } from 'react';
import type { User } from '../types';
import { api } from '../services/api';
import { getDefaultRole, isRoleAuthorized, type DashboardRole } from '../utils/authUtils';

export type { DashboardRole };

export interface AuthContextType {
  user: User | null;
  activeRole: DashboardRole;
  isAuthenticated: boolean;
  isLoading: boolean;
  login: (username: string, password: string) => Promise<void>;
  logout: () => Promise<void>;
  switchRole: (role: DashboardRole) => boolean;
  isAuthorizedFor: (role: DashboardRole) => boolean;
}

const AuthContext = createContext<AuthContextType | undefined>(undefined);

export const AuthProvider: React.FC<{ children: ReactNode }> = ({ children }) => {
  const [user, setUser] = useState<User | null>(null);
  const [activeRole, setActiveRole] = useState<DashboardRole>('REQUESTER');
  const [isAuthenticated, setIsAuthenticated] = useState<boolean>(false);
  const [isLoading, setIsLoading] = useState<boolean>(true);

  // Initial session restoration on mount via HttpOnly refresh cookie
  useEffect(() => {
    let isMounted = true;

    // Listen for auth failures (e.g. refresh token expiration) from Axios interceptor
    const unsubscribeFailure = api.onAuthFailure(() => {
      if (isMounted) {
        setUser(null);
        setIsAuthenticated(false);
      }
    });

    const restoreSession = async () => {
      try {
        const tokenRes = await api.refresh();
        if (isMounted && tokenRes.user) {
          setUser(tokenRes.user);
          setIsAuthenticated(true);
          setActiveRole(getDefaultRole(tokenRes.user.roles));
        }
      } catch {
        // No valid session cookie found or refresh token expired
        if (isMounted) {
          setUser(null);
          setIsAuthenticated(false);
        }
      } finally {
        if (isMounted) {
          setIsLoading(false);
        }
      }
    };

    restoreSession();

    return () => {
      isMounted = false;
      unsubscribeFailure();
    };
  }, []);

  const login = async (username: string, password: string) => {
    const res = await api.login(username, password);
    setUser(res.user);
    setIsAuthenticated(true);
    setActiveRole(getDefaultRole(res.user.roles));
  };

  const logout = async () => {
    try {
      await api.logout();
    } finally {
      setUser(null);
      setIsAuthenticated(false);
      setActiveRole('REQUESTER');
    }
  };

  const switchRole = (role: DashboardRole): boolean => {
    if (isRoleAuthorized(user, role)) {
      setActiveRole(role);
      return true;
    }
    return false;
  };

  const isAuthorizedFor = (role: DashboardRole): boolean => {
    return isRoleAuthorized(user, role);
  };

  return (
    <AuthContext.Provider
      value={{
        user,
        activeRole,
        isAuthenticated,
        isLoading,
        login,
        logout,
        switchRole,
        isAuthorizedFor,
      }}
    >
      {children}
    </AuthContext.Provider>
  );
};

export const useAuth = (): AuthContextType => {
  const context = useContext(AuthContext);
  if (!context) {
    throw new Error('useAuth must be used within an AuthProvider');
  }
  return context;
};
