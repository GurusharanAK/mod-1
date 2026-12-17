import { describe, it, expect, vi, beforeEach } from 'vitest';
import { render, screen, fireEvent, waitFor } from '@testing-library/react';
import { TicketAttachmentsView } from '../components/ticket/TicketAttachmentsView';
import { api } from '../services/api';
import type { TicketAttachment } from '../types';
import { sanitizeDownloadFileName, formatFileSize } from '../utils/fileUtils';

vi.mock('../services/api', () => ({
  api: {
    downloadAttachment: vi.fn(),
    downloadAttachmentByUrl: vi.fn(),
  },
}));

describe('TicketAttachmentsView Component & File Utils (F-5A1-02)', () => {
  const mockAttachments: TicketAttachment[] = [
    {
      id: 101,
      fileName: 'screenshot_error.png',
      fileSizeBytes: 245760, // 240 KB
      contentType: 'image/png',
      downloadUrl: '/api/v1/attachments/download?key=tickets/DOS-1/uuid1_screenshot_error.png',
      scanStatus: 'CLEAN',
      uploadedAt: '2026-11-05T10:00:00Z',
    },
    {
      id: 102,
      fileName: 'network_log.jpeg',
      fileSizeBytes: 1048576, // 1.0 MB
      contentType: 'image/jpeg',
      downloadUrl: '/api/v1/attachments/download?key=tickets/DOS-1/uuid2_network_log.jpeg',
      scanStatus: 'CLEAN',
      uploadedAt: '2026-11-05T10:01:00Z',
    },
    {
      id: 103,
      fileName: 'architecture_diagram.webp',
      fileSizeBytes: 512, // 512 B
      contentType: 'image/webp',
      downloadUrl: '/api/v1/attachments/download?key=tickets/DOS-1/uuid3_architecture_diagram.webp',
      scanStatus: 'CLEAN',
      uploadedAt: '2026-11-05T10:02:00Z',
    },
  ];

  beforeEach(() => {
    vi.clearAllMocks();
  });

  describe('File Utility Functions', () => {
    it('sanitizes dangerous and directory traversal filenames safely', () => {
      expect(sanitizeDownloadFileName('../../etc/passwd')).toBe('etc_passwd');
      expect(sanitizeDownloadFileName('..\\..\\windows\\system32\\cmd.exe')).toBe('windows_system32_cmd.exe');
      expect(sanitizeDownloadFileName('screenshot\x00_malicious.png')).toBe('screenshot_malicious.png');
      expect(sanitizeDownloadFileName('   valid_screenshot.png   ')).toBe('valid_screenshot.png');
      expect(sanitizeDownloadFileName('')).toBe('attachment');
      expect(sanitizeDownloadFileName(undefined)).toBe('attachment');
    });

    it('formats file sizes accurately across bytes, KB, and MB', () => {
      expect(formatFileSize(0)).toBe('0 B');
      expect(formatFileSize(512)).toBe('512 B');
      expect(formatFileSize(2048)).toBe('2.0 KB');
      expect(formatFileSize(1048576)).toBe('1.0 MB');
      expect(formatFileSize(10485760)).toBe('10.0 MB');
    });
  });

  describe('Rendering Attachments', () => {
    it('renders multiple attachments correctly with metadata and badges', () => {
      render(<TicketAttachmentsView attachments={mockAttachments} ticketNumber="DOS-20261105-0001" />);

      expect(screen.getByTestId('ticket-attachments-view')).toBeInTheDocument();
      expect(screen.getByText(/Attached Visual Evidence \(3\)/i)).toBeInTheDocument();

      // Check file names
      expect(screen.getByText('screenshot_error.png')).toBeInTheDocument();
      expect(screen.getByText('network_log.jpeg')).toBeInTheDocument();
      expect(screen.getByText('architecture_diagram.webp')).toBeInTheDocument();

      // Check formatted sizes
      expect(screen.getByText('240.0 KB')).toBeInTheDocument();
      expect(screen.getByText('1.0 MB')).toBeInTheDocument();
      expect(screen.getByText('512 B')).toBeInTheDocument();

      // Check content types
      expect(screen.getByText('image/png')).toBeInTheDocument();
      expect(screen.getByText('image/jpeg')).toBeInTheDocument();
      expect(screen.getByText('image/webp')).toBeInTheDocument();

      // Check clean scan status badges
      const cleanBadges = screen.getAllByText(/Clean/i);
      expect(cleanBadges.length).toBe(3);

      // Check download buttons
      expect(screen.getByTestId('download-button-101')).toBeInTheDocument();
      expect(screen.getByTestId('download-button-102')).toBeInTheDocument();
      expect(screen.getByTestId('download-button-103')).toBeInTheDocument();
    });

    it('renders empty state when showEmptyState is true and attachments list is empty', () => {
      render(<TicketAttachmentsView attachments={[]} showEmptyState={true} />);
      expect(screen.getByTestId('attachments-empty')).toBeInTheDocument();
      expect(screen.getByText(/No attached evidence uploaded/i)).toBeInTheDocument();
    });

    it('renders nothing when showEmptyState is false and attachments list is empty', () => {
      const { container } = render(<TicketAttachmentsView attachments={[]} showEmptyState={false} />);
      expect(container.firstChild).toBeNull();
    });
  });

  describe('Download Actions & State Handling', () => {
    it('triggers api.downloadAttachment with correct parameters on click', async () => {
      vi.mocked(api.downloadAttachment).mockResolvedValue(undefined);

      render(<TicketAttachmentsView attachments={mockAttachments} />);

      const downloadBtn = screen.getByTestId('download-button-101');
      fireEvent.click(downloadBtn);

      await waitFor(() => {
        expect(api.downloadAttachment).toHaveBeenCalledWith(101, 'screenshot_error.png');
      });
    });

    it('displays loading state during download execution', async () => {
      let resolveDownload: () => void = () => {};
      const downloadPromise = new Promise<void>((resolve) => {
        resolveDownload = resolve;
      });

      vi.mocked(api.downloadAttachment).mockReturnValue(downloadPromise);

      render(<TicketAttachmentsView attachments={mockAttachments} />);

      const downloadBtn = screen.getByTestId('download-button-101');
      fireEvent.click(downloadBtn);

      // Should show loading text and be disabled
      expect(screen.getByText(/Downloading.../i)).toBeInTheDocument();
      expect(downloadBtn).toBeDisabled();

      // Resolve the download
      resolveDownload();
      await waitFor(() => {
        expect(screen.queryByText(/Downloading.../i)).not.toBeInTheDocument();
      });
      expect(downloadBtn).not.toBeDisabled();
    });

    it('displays error message when download fails', async () => {
      vi.mocked(api.downloadAttachment).mockRejectedValue(new Error('Access denied: Unauthorized download'));

      render(<TicketAttachmentsView attachments={mockAttachments} />);

      const downloadBtn = screen.getByTestId('download-button-102');
      fireEvent.click(downloadBtn);

      await waitFor(() => {
        expect(screen.getByTestId('attachment-error-102')).toBeInTheDocument();
      });
      expect(screen.getByText(/Access denied: Unauthorized download/i)).toBeInTheDocument();
    });
  });
});
