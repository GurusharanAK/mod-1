import axios, { type AxiosError, type AxiosInstance, type InternalAxiosRequestConfig } from 'axios';
import type { User } from '../types';

export const API_BASE = import.meta.env.VITE_API_BASE_URL || '/api/v1';

export class ApiError extends Error {
  status?: number;
  errorCode?: string;
  fieldErrors: Record<string, string>;

  constructor(
    message: string,
    status?: number,
    errorCode?: string,
    fieldErrors: Record<string, string> = {}
  ) {
    super(message);
    this.name = 'ApiError';
    this.status = status;
    this.errorCode = errorCode;
    this.fieldErrors = fieldErrors;
  }
}

function readCookie(name: string): string | null {
  if (typeof document === 'undefined' || !document.cookie) return null;
  const cookies = document.cookie.split(';');
  for (const raw of cookies) {
    const [k, ...rest] = raw.trim().split('=');
    if (k === name) {
      return decodeURIComponent(rest.join('='));
    }
  }
  return null;
}

export interface TokenResponse {
  accessToken: string;
  tokenType: string;
  expiresIn: number;
  user: User;
}

export type TokenListener = (token: string | null) => void;
export type AuthFailureListener = () => void;

interface QueuedRequest {
  resolve: (token: string) => void;
  reject: (err: unknown) => void;
}

export class ApiClient {
  private client: AxiosInstance;
  private token: string | null = null;
  private isRefreshing = false;
  private failedQueue: QueuedRequest[] = [];
  private tokenListeners: TokenListener[] = [];
  private authFailureListeners: AuthFailureListener[] = [];

  constructor(clientInstance?: AxiosInstance) {
    this.client =
      clientInstance ||
      axios.create({
        baseURL: API_BASE,
        withCredentials: true, // Always convey HttpOnly refresh token cookie
      });

    this.setupInterceptors();
  }

  getAxiosClient(): AxiosInstance {
    return this.client;
  }

  setToken(token: string | null) {
    this.token = token;
    this.tokenListeners.forEach((listener) => listener(token));
  }

  getToken(): string | null {
    return this.token;
  }

  onTokenChange(listener: TokenListener): () => void {
    this.tokenListeners.push(listener);
    return () => {
      this.tokenListeners = this.tokenListeners.filter((l) => l !== listener);
    };
  }

  onAuthFailure(listener: AuthFailureListener): () => void {
    this.authFailureListeners.push(listener);
    return () => {
      this.authFailureListeners = this.authFailureListeners.filter((l) => l !== listener);
    };
  }

  private notifyAuthFailure() {
    this.authFailureListeners.forEach((listener) => listener());
  }

  private processQueue(error: unknown, token: string | null = null) {
    this.failedQueue.forEach((promise) => {
      if (error) {
        promise.reject(error);
      } else if (token) {
        promise.resolve(token);
      }
    });
    this.failedQueue = [];
  }

  private setupInterceptors() {
    // 1. Request Interceptor: inject Bearer access token + CSRF/XHR headers
    this.client.interceptors.request.use((config: InternalAxiosRequestConfig) => {
      if (this.token && !config.headers.Authorization) {
        config.headers.Authorization = `Bearer ${this.token}`;
      }
      if (!config.headers['X-Requested-With']) {
        config.headers['X-Requested-With'] = 'XMLHttpRequest';
      }
      const method = (config.method || 'get').toLowerCase();
      if (['post', 'put', 'patch', 'delete'].includes(method)) {
        const xsrf = readCookie('XSRF-TOKEN');
        if (xsrf && !config.headers['X-XSRF-TOKEN']) {
          config.headers['X-XSRF-TOKEN'] = xsrf;
        }
      }
      return config;
    });

    // 2. Response Interceptor: handle 401 Unauthorized via HttpOnly cookie refresh
    this.client.interceptors.response.use(
      (response) => response,
      async (error: AxiosError) => {
        const originalRequest = error.config as InternalAxiosRequestConfig & { _retry?: boolean };

        if (!originalRequest) {
          return Promise.reject(this.formatError(error));
        }

        const isAuthEndpoint =
          originalRequest.url?.includes('/auth/login') ||
          originalRequest.url?.includes('/auth/dev-login') ||
          originalRequest.url?.includes('/auth/refresh') ||
          originalRequest.url?.includes('/auth/logout');

        // Do not attempt refresh on auth endpoints or if response is not 401
        if (error.response?.status !== 401 || isAuthEndpoint) {
          const formattedError = this.formatError(error);
          return Promise.reject(formattedError);
        }

        // Prevent infinite retry loops
        if (originalRequest._retry) {
          this.setToken(null);
          this.notifyAuthFailure();
          return Promise.reject(this.formatError(error));
        }

        // Handle concurrent 401 requests using single-flight queue
        if (this.isRefreshing) {
          return new Promise<string>((resolve, reject) => {
            this.failedQueue.push({ resolve, reject });
          })
            .then((newToken) => {
              originalRequest._retry = true;
              originalRequest.headers.Authorization = `Bearer ${newToken}`;
              return this.client.request(originalRequest);
            })
            .catch((err) => Promise.reject(this.formatError(err)));
        }

        originalRequest._retry = true;
        this.isRefreshing = true;

        try {
          // Attempt token refresh via backend endpoint (conveys HttpOnly cookie)
          const refreshResponse = await this.client.post<TokenResponse>('/auth/refresh');
          const newAccessToken = refreshResponse.data.accessToken;

          this.setToken(newAccessToken);
          this.processQueue(null, newAccessToken);

          originalRequest.headers.Authorization = `Bearer ${newAccessToken}`;
          return this.client.request(originalRequest);
        } catch (refreshErr) {
          this.processQueue(refreshErr, null);
          this.setToken(null);
          this.notifyAuthFailure();
          return Promise.reject(this.formatError(refreshErr));
        } finally {
          this.isRefreshing = false;
        }
      }
    );
  }

  formatError(error: any): ApiError {
    if (error instanceof ApiError) {
      return error;
    }
    if (error?.response?.data) {
      const data = error.response.data as {
        message?: string;
        errorCode?: string;
        fieldErrors?: Record<string, string>;
        errors?: Record<string, string>;
      };
      const fieldErrors = data.fieldErrors || data.errors || {};
      const msg = data.message || data.errorCode || error.message || 'Request failed';
      return new ApiError(msg, error.response.status, data.errorCode, fieldErrors);
    }
    if (error instanceof Error) {
      return new ApiError(error.message);
    }
    return new ApiError(String(error));
  }
}

export const apiClient = new ApiClient();
