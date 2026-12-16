import { describe, it, expect, vi, beforeEach } from 'vitest';
import { ApiService } from '../services/api';

describe('ApiService Axios Interceptors & Automatic Token Refresh', () => {
  let mockAxiosInstance: any;
  let requestInterceptor: (config: any) => any;
  let responseErrorInterceptor: (error: any) => Promise<any>;

  beforeEach(() => {
    vi.clearAllMocks();

    mockAxiosInstance = {
      interceptors: {
        request: {
          use: vi.fn((fn) => {
            requestInterceptor = fn;
          }),
        },
        response: {
          use: vi.fn((_success, errorFn) => {
            responseErrorInterceptor = errorFn;
          }),
        },
      },
      request: vi.fn(),
      post: vi.fn(),
      get: vi.fn(),
    };
  });

  it('attaches in-memory Bearer token to request headers', () => {
    const service = new ApiService(mockAxiosInstance);
    service.setToken('memory-access-token-123');

    const config = { headers: {} };
    const interceptedConfig = requestInterceptor(config);

    expect(interceptedConfig.headers.Authorization).toBe('Bearer memory-access-token-123');
  });

  it('automatically refreshes token on 401 and retries original request', async () => {
    const service = new ApiService(mockAxiosInstance);
    service.setToken('expired-access-token');

    // Mock refresh endpoint returning new token
    mockAxiosInstance.post.mockResolvedValueOnce({
      data: {
        accessToken: 'new-valid-token-456',
        tokenType: 'Bearer',
        expiresIn: 900,
        user: { id: 1, username: 'test' },
      },
    });

    // Mock retried original request succeeding
    mockAxiosInstance.request.mockResolvedValueOnce({
      data: { id: 10, title: 'Retried Ticket' },
    });

    const failed401Error = {
      config: { url: '/tickets/10', headers: {} },
      response: { status: 401 },
    };

    const response = await responseErrorInterceptor(failed401Error);

    expect(mockAxiosInstance.post).toHaveBeenCalledWith('/auth/refresh');
    expect(service.getToken()).toBe('new-valid-token-456');
    expect(mockAxiosInstance.request).toHaveBeenCalledWith(
      expect.objectContaining({
        url: '/tickets/10',
        headers: { Authorization: 'Bearer new-valid-token-456' },
      })
    );
    expect(response.data).toEqual({ id: 10, title: 'Retried Ticket' });
  });

  it('queues multiple concurrent 401 requests into a single refresh call', async () => {
    const service = new ApiService(mockAxiosInstance);
    service.setToken('expired-token');

    let resolveRefresh: any;
    const refreshPromise = new Promise((resolve) => {
      resolveRefresh = resolve;
    });

    mockAxiosInstance.post.mockReturnValueOnce(refreshPromise);
    mockAxiosInstance.request.mockImplementation((config: any) =>
      Promise.resolve({ data: `success-${config.url}`, config })
    );

    const error1 = { config: { url: '/tickets/1', headers: {} }, response: { status: 401 } };
    const error2 = { config: { url: '/tickets/2', headers: {} }, response: { status: 401 } };
    const error3 = { config: { url: '/tickets/3', headers: {} }, response: { status: 401 } };

    // Trigger 3 concurrent 401 failures
    const p1 = responseErrorInterceptor(error1);
    const p2 = responseErrorInterceptor(error2);
    const p3 = responseErrorInterceptor(error3);

    // Verify only 1 refresh request was dispatched
    expect(mockAxiosInstance.post).toHaveBeenCalledTimes(1);

    // Complete the single refresh request
    resolveRefresh({
      data: {
        accessToken: 'shared-new-token',
        tokenType: 'Bearer',
        expiresIn: 900,
      },
    });

    const [res1, res2, res3] = await Promise.all([p1, p2, p3]);

    expect(res1.data).toBe('success-/tickets/1');
    expect(res2.data).toBe('success-/tickets/2');
    expect(res3.data).toBe('success-/tickets/3');
    expect(service.getToken()).toBe('shared-new-token');
    expect(mockAxiosInstance.post).toHaveBeenCalledTimes(1);
    expect(mockAxiosInstance.request).toHaveBeenCalledTimes(3);
  });

  it('prevents infinite retry loops when retried request returns 401 again', async () => {
    const service = new ApiService(mockAxiosInstance);
    const authFailureSpy = vi.fn();
    service.onAuthFailure(authFailureSpy);

    const alreadyRetriedError = {
      config: { url: '/tickets/10', headers: {}, _retry: true },
      response: { status: 401 },
    };

    await expect(responseErrorInterceptor(alreadyRetriedError)).rejects.toThrow();

    // Verify refresh was NOT called again
    expect(mockAxiosInstance.post).not.toHaveBeenCalled();
    expect(service.getToken()).toBeNull();
    expect(authFailureSpy).toHaveBeenCalled();
  });

  it('does not attempt token refresh when 401 occurs on login or refresh endpoints', async () => {
    new ApiService(mockAxiosInstance);

    const loginError = {
      config: { url: '/auth/login', headers: {} },
      response: { status: 401, data: { message: 'Invalid credentials' } },
    };

    await expect(responseErrorInterceptor(loginError)).rejects.toThrow(/invalid credentials/i);
    expect(mockAxiosInstance.post).not.toHaveBeenCalled();

    const refreshError = {
      config: { url: '/auth/refresh', headers: {} },
      response: { status: 401, data: { message: 'Refresh token expired' } },
    };

    await expect(responseErrorInterceptor(refreshError)).rejects.toThrow(/refresh token expired/i);
    expect(mockAxiosInstance.post).not.toHaveBeenCalled();
  });

  it('handles refresh failure by clearing state and rejecting queued requests', async () => {
    const service = new ApiService(mockAxiosInstance);
    service.setToken('old-token');

    const authFailureSpy = vi.fn();
    service.onAuthFailure(authFailureSpy);

    mockAxiosInstance.post.mockRejectedValueOnce(new Error('Refresh cookie expired'));

    const error1 = { config: { url: '/tickets/1', headers: {} }, response: { status: 401 } };
    const error2 = { config: { url: '/tickets/2', headers: {} }, response: { status: 401 } };

    const p1 = responseErrorInterceptor(error1);
    const p2 = responseErrorInterceptor(error2);

    await expect(p1).rejects.toThrow();
    await expect(p2).rejects.toThrow();

    expect(service.getToken()).toBeNull();
    expect(authFailureSpy).toHaveBeenCalled();
  });

  describe('Attachment Download Methods', () => {
    it('downloads attachment via Axios with blob responseType, creates and revokes object URL', async () => {
      const service = new ApiService(mockAxiosInstance);
      const mockBlobData = new ArrayBuffer(8);
      mockAxiosInstance.get.mockResolvedValueOnce({
        data: mockBlobData,
        headers: { 'content-type': 'image/png' },
      });

      const mockCreateObjectURL = vi.fn().mockReturnValue('blob:http://localhost/test-url');
      const mockRevokeObjectURL = vi.fn();
      window.URL.createObjectURL = mockCreateObjectURL;
      window.URL.revokeObjectURL = mockRevokeObjectURL;

      const clickSpy = vi.fn();
      const appendChildSpy = vi.spyOn(document.body, 'appendChild');
      const removeChildSpy = vi.spyOn(document.body, 'removeChild');

      const originalCreateElement = document.createElement.bind(document);
      vi.spyOn(document, 'createElement').mockImplementation((tagName: string) => {
        const el = originalCreateElement(tagName);
        if (tagName === 'a') {
          el.click = clickSpy;
        }
        return el;
      });

      await service.downloadAttachment(42, 'test_screenshot.png');

      expect(mockAxiosInstance.get).toHaveBeenCalledWith('/attachments/42/download', {
        responseType: 'blob',
      });
      expect(mockCreateObjectURL).toHaveBeenCalled();
      expect(clickSpy).toHaveBeenCalled();
      expect(appendChildSpy).toHaveBeenCalled();
      expect(removeChildSpy).toHaveBeenCalled();
      expect(mockRevokeObjectURL).toHaveBeenCalledWith('blob:http://localhost/test-url');
    });

    it('downloads attachment via relative download URL with fallback method', async () => {
      const service = new ApiService(mockAxiosInstance);
      mockAxiosInstance.get.mockResolvedValueOnce({
        data: new ArrayBuffer(4),
        headers: { 'content-type': 'image/jpeg' },
      });

      window.URL.createObjectURL = vi.fn().mockReturnValue('blob:http://localhost/url-2');
      window.URL.revokeObjectURL = vi.fn();

      await service.downloadAttachmentByUrl('/api/v1/attachments/download?key=tickets/1/img.jpg', 'img.jpg');

      expect(mockAxiosInstance.get).toHaveBeenCalledWith('/attachments/download?key=tickets/1/img.jpg', {
        responseType: 'blob',
      });
    });
  });

  it('sends If-Match header and expectedVersion body when transitionTicket receives expectedVersion', async () => {
    const service = new ApiService(mockAxiosInstance);
    mockAxiosInstance.post.mockResolvedValueOnce({
      data: { id: 12, ticketNumber: 'DOS-20261216-0012', version: 4, status: 'CLOSED' },
    });

    await service.transitionTicket(12, 'CLOSED', 'Confirmed', undefined, undefined, undefined, 3);

    expect(mockAxiosInstance.post).toHaveBeenCalledWith(
      '/tickets/12/transitions',
      expect.objectContaining({
        targetStatus: 'CLOSED',
        expectedVersion: 3,
      }),
      { headers: { 'If-Match': '"3"' } }
    );
  });

  it('normalizes departmentId, departmentCode, and departmentName on tickets', async () => {
    const service = new ApiService(mockAxiosInstance);
    mockAxiosInstance.get.mockResolvedValueOnce({
      data: {
        content: [
          {
            id: 77,
            ticketNumber: 'DOS-20261216-0077',
            title: 'HR Policy Check',
            description: 'Need policy verification',
            submissionType: 'REQUEST',
            status: 'ASSIGNED',
            departmentId: 5,
            departmentCode: 'HR_OPS',
            departmentName: 'HR Operations',
            assignedTeam: 'HR Operations',
            requester: {
              empId: 'EMP-001',
              name: 'Dana Administrator',
              email: 'dana@dos.local',
              department: 'IT Operations',
              location: 'HQ',
            },
            slaAtRisk: false,
            slaBreached: false,
            createdAt: '2026-12-16T09:00:00Z',
          },
          {
            id: 78,
            ticketNumber: 'DOS-20261216-0078',
            title: 'Untriaged ticket',
            description: 'Pending triage',
            submissionType: 'OTHER',
            status: 'SUBMITTED',
            slaAtRisk: false,
            slaBreached: false,
            createdAt: '2026-12-16T09:05:00Z',
          },
        ],
        totalElements: 2,
        totalPages: 1,
      },
    });

    const result = await service.getTickets();
    expect(result.content[0].departmentId).toBe(5);
    expect(result.content[0].departmentCode).toBe('HR_OPS');
    expect(result.content[0].departmentName).toBe('HR Operations');
    expect(result.content[0].requesterDepartment).toBe('IT Operations');
    expect(result.content[1].departmentId).toBeNull();
    expect(result.content[1].departmentCode).toBeNull();
    expect(result.content[1].departmentName).toBeNull();
  });
});
