import React, { useState } from 'react';
import type { TicketAttachment } from '../../types';
import { api } from '../../services/api';
import { formatFileSize } from '../../utils/fileUtils';
import {
  AlertCircle,
  CheckCircle2,
  Download,
  FileText,
  Image as ImageIcon,
  Paperclip,
  RefreshCw,
} from 'lucide-react';

interface TicketAttachmentsViewProps {
  attachments?: TicketAttachment[];
  ticketNumber?: string;
  showEmptyState?: boolean;
}

export const TicketAttachmentsView: React.FC<TicketAttachmentsViewProps> = ({
  attachments,
  showEmptyState = false,
}) => {
  const [downloadingId, setDownloadingId] = useState<number | null>(null);
  const [errorMap, setErrorMap] = useState<Record<number, string>>({});

  const list = attachments || [];

  if (list.length === 0) {
    if (!showEmptyState) return null;
    return (
      <div
        data-testid="attachments-empty"
        style={{
          padding: 'var(--space-1000)',
          background: 'var(--bg-primary)',
          borderRadius: 'var(--radius-md)',
          border: '1px dashed var(--border-subtle)',
          color: 'var(--text-muted)',
          fontSize: 'var(--fs-812)',
          display: 'flex',
          alignItems: 'center',
          gap: 'var(--space-500)',
          marginBottom: 'var(--space-1250)',
        }}
      >
        <Paperclip size={16} />
        <span>No attached evidence uploaded for this ticket.</span>
      </div>
    );
  }

  const handleDownload = async (attachment: TicketAttachment) => {
    setErrorMap((prev) => {
      const next = { ...prev };
      delete next[attachment.id];
      return next;
    });

    setDownloadingId(attachment.id);

    try {
      if (attachment.id) {
        await api.downloadAttachment(attachment.id, attachment.fileName);
      } else if (attachment.downloadUrl) {
        await api.downloadAttachmentByUrl(attachment.downloadUrl, attachment.fileName);
      } else {
        throw new Error('No valid download identifier or URL available');
      }
    } catch (err: any) {
      const msg = err.response?.data?.message || err.message || 'Failed to download attachment';
      setErrorMap((prev) => ({ ...prev, [attachment.id]: msg }));
    } finally {
      setDownloadingId(null);
    }
  };

  const isImage = (contentType?: string) => {
    return contentType?.startsWith('image/');
  };

  return (
    <div
      data-testid="ticket-attachments-view"
      style={{
        marginBottom: 'var(--space-1500)',
      }}
    >
      <h4
        style={{
          fontSize: 'var(--fs-950)',
          marginBottom: 'var(--space-750)',
          display: 'flex',
          alignItems: 'center',
          gap: 'var(--space-450)',
          color: 'var(--text-primary)',
          fontWeight: 600,
        }}
      >
        <Paperclip size={16} color="var(--primary)" />
        <span>Attached Visual Evidence ({list.length})</span>
      </h4>

      <div
        style={{
          display: 'grid',
          gridTemplateColumns: 'repeat(auto-fill, minmax(260px, 1fr))',
          gap: 'var(--space-750)',
        }}
      >
        {list.map((att) => {
          const isDownloading = downloadingId === att.id;
          const error = errorMap[att.id];

          return (
            <div
              key={att.id}
              data-testid={`attachment-card-${att.id}`}
              style={{
                background: 'var(--bg-primary)',
                borderRadius: 'var(--radius-md)',
                border: '1px solid var(--border-subtle)',
                padding: 'var(--space-875) var(--space-1000)',
                display: 'flex',
                flexDirection: 'column',
                justifyContent: 'space-between',
                gap: 'var(--space-600)',
                transition: 'var(--transition)',
              }}
            >
              <div style={{ display: 'flex', alignItems: 'flex-start', gap: 'var(--space-600)' }}>
                <div
                  style={{
                    padding: 'var(--space-500)',
                    background: 'var(--bg-accent)',
                    borderRadius: 'var(--radius-sm)',
                    color: 'var(--primary)',
                    display: 'flex',
                    alignItems: 'center',
                    justifyContent: 'center',
                    flexShrink: 0,
                  }}
                >
                  {isImage(att.contentType) ? <ImageIcon size={18} /> : <FileText size={18} />}
                </div>

                <div style={{ flex: 1, minWidth: 0 }}>
                  <div
                    title={att.fileName}
                    style={{
                      fontWeight: 600,
                      fontSize: 'var(--fs-850)',
                      color: 'var(--text-primary)',
                      overflow: 'hidden',
                      textOverflow: 'ellipsis',
                      whiteSpace: 'nowrap',
                    }}
                  >
                    {att.fileName}
                  </div>

                  <div
                    style={{
                      display: 'flex',
                      alignItems: 'center',
                      gap: 'var(--space-500)',
                      fontSize: 'var(--fs-750)',
                      color: 'var(--text-muted)',
                      marginTop: 'var(--space-200)',
                      flexWrap: 'wrap',
                    }}
                  >
                    <span>{formatFileSize(att.fileSizeBytes)}</span>
                    <span>&bull;</span>
                    <span style={{ fontFamily: 'monospace' }}>{att.contentType || 'unknown'}</span>
                    {att.scanStatus === 'CLEAN' && (
                      <span
                        style={{
                          display: 'inline-flex',
                          alignItems: 'center',
                          gap: 'var(--space-200)',
                          color: 'var(--primary)',
                          fontSize: 'var(--fs-700)',
                          fontWeight: 600,
                        }}
                      >
                        <CheckCircle2 size={11} /> Clean
                      </span>
                    )}
                  </div>
                </div>
              </div>

              {error && (
                <div
                  role="alert"
                  data-testid={`attachment-error-${att.id}`}
                  style={{
                    display: 'flex',
                    alignItems: 'center',
                    gap: 'var(--space-350)',
                    color: 'var(--danger-text)',
                    fontSize: 'var(--fs-750)',
                    background: 'var(--danger-bg)',
                    border: '1px solid var(--danger-border)',
                    padding: 'var(--space-350) var(--space-500)',
                    borderRadius: 'var(--radius-sm)',
                  }}
                >
                  <AlertCircle size={13} style={{ flexShrink: 0 }} />
                  <span style={{ overflow: 'hidden', textOverflow: 'ellipsis' }}>{error}</span>
                </div>
              )}

              <button
                type="button"
                data-testid={`download-button-${att.id}`}
                onClick={() => handleDownload(att)}
                disabled={isDownloading}
                className="btn btn-secondary btn-sm"
                style={{
                  width: '100%',
                  display: 'flex',
                  alignItems: 'center',
                  justifyContent: 'center',
                  gap: 'var(--space-400)',
                  fontSize: 'var(--fs-800)',
                  padding: 'var(--space-450) var(--space-750)',
                  cursor: isDownloading ? 'not-allowed' : 'pointer',
                  opacity: isDownloading ? 0.7 : 1,
                }}
              >
                {isDownloading ? (
                  <>
                    <RefreshCw size={13} className="animate-spin" />
                    <span>Downloading...</span>
                  </>
                ) : (
                  <>
                    <Download size={13} />
                    <span>Download</span>
                  </>
                )}
              </button>
            </div>
          );
        })}
      </div>
    </div>
  );
};


