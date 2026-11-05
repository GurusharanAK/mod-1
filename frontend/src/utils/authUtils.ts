import type { User, Role } from '../types';

export type DashboardRole = 'REQUESTER' | 'AGENT' | 'RESOLVER' | 'ADMIN';

export function getDefaultRole(roles: Role[] = []): DashboardRole {
  if (roles.includes('ROLE_ADMINISTRATOR')) return 'ADMIN';
  if (roles.includes('ROLE_SUPPORT_AGENT')) return 'AGENT';
  if (roles.includes('ROLE_RESOLVER')) return 'RESOLVER';
  return 'REQUESTER';
}

export function isRoleAuthorized(user: User | null, targetRole: DashboardRole): boolean {
  if (!user || !user.roles) return false;
  switch (targetRole) {
    case 'ADMIN':
      return user.roles.includes('ROLE_ADMINISTRATOR');
    case 'AGENT':
      return user.roles.includes('ROLE_SUPPORT_AGENT') || user.roles.includes('ROLE_ADMINISTRATOR');
    case 'RESOLVER':
      return user.roles.includes('ROLE_RESOLVER') || user.roles.includes('ROLE_ADMINISTRATOR');
    case 'REQUESTER':
      return true; // Any authenticated employee can access the Requester portal
    default:
      return false;
  }
}

