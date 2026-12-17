import type { User } from '../types';
import { apiClient, type ApiClient, type TokenResponse } from './apiClient';

export function createAuthService(client: ApiClient) {
  return {
    async login(username: string, password: string): Promise<TokenResponse> {
      const res = await client.getAxiosClient().post<TokenResponse>('/auth/login', { username, password });
      client.setToken(res.data.accessToken);
      return res.data;
    },

    async refresh(): Promise<TokenResponse> {
      const res = await client.getAxiosClient().post<TokenResponse>('/auth/refresh');
      client.setToken(res.data.accessToken);
      return res.data;
    },

    async getCurrentUser(): Promise<User> {
      const res = await client.getAxiosClient().get<User>('/auth/me');
      return res.data;
    },

    async logout(): Promise<void> {
      try {
        await client.getAxiosClient().post('/auth/logout');
      } catch {
        // Ignore network errors on logout to ensure local state cleanup
      } finally {
        client.setToken(null);
      }
    },

    async changePassword(currentPassword: string, newPassword: string): Promise<void> {
      await client.getAxiosClient().post('/auth/change-password', { currentPassword, newPassword });
      client.setToken(null);
    },

    async devLogin(
      role: 'REQUESTER' | 'AGENT' | 'RESOLVER' | 'ADMIN'
    ): Promise<{ accessToken: string; user: User }> {
      const res = await client
        .getAxiosClient()
        .post<{ accessToken: string; user: User }>('/auth/dev-login', { role });
      client.setToken(res.data.accessToken);
      return res.data;
    },
  };
}

export const authService = createAuthService(apiClient);
