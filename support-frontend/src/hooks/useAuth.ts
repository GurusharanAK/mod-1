import * as AuthContextModule from '../context/AuthContext';

export type { AuthContextType, DashboardRole } from '../context/AuthContext';

export const useAuth = (): AuthContextModule.AuthContextType => AuthContextModule.useAuth();
