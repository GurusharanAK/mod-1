import React, { useEffect, useState } from 'react';
import { api } from '../services/api';
import type { TicketStatusHistory } from '../types';
import {
  History,
  ArrowRight,
  User,
  Clock,
  RefreshCw,
  AlertCircle,
  MessageSquare,
} from 'lucide-react';

interface TicketHistoryViewProps {
  ticketId: number;
  className?: string;
  refreshTrigger?: number;
}

export const TicketHistoryView: React.FC<TicketHistoryViewProps> = ({
  ticketId,
  className = '',
  refreshTrigger = 0,
}) => {
  const [history, setHistory] = useState<TicketStatusHistory[]>([]);
  const [isLoading, setIsLoading] = useState<boolean>(true);
  const [errorMessage, setErrorMessage] = useState<string | null>(null);

  const handleRefresh = () => {
    setIsLoading(true);
    setErrorMessage(null);
    api.getTicketHistory(ticketId).then(
      (data) => {
        setHistory(Array.isArray(data) ? data : []);
        setErrorMessage(null);
        setIsLoading(false);
      },
      (err: unknown) => {
        const error = err as { message?: string };
        setErrorMessage(error?.message || 'Failed to load status transition history.');
        setIsLoading(false);
      }
    );
  };

  useEffect(() => {
    let active = true;
    api.getTicketHistory(ticketId).then(
      (data) => {
        if (!active) return;
        setHistory(Array.isArray(data) ? data : []);
        setErrorMessage(null);
        setIsLoading(false);
      },
      (err: unknown) => {
        if (!active) return;
        const error = err as { message?: string };
        setErrorMessage(error?.message || 'Failed to load status transition history.');
        setIsLoading(false);
      }
    );
    return () => {
      active = false;
    };
  }, [ticketId, refreshTrigger]);

  const formatStatus = (status: string | null | undefined): string => {
    if (!status) return 'INITIAL';
    return status.replace(/_/g, ' ');
  };

  const getStatusBadgeClass = (status: string | null | undefined): string => {
    if (!status) return 'badge-secondary';
    switch (status) {
      case 'NEW':
      case 'SUBMITTED':
        return 'badge-info';
      case 'TRIAGED':
      case 'ASSIGNED':
      case 'IN_PROGRESS':
        return 'badge-primary';
      case 'PENDING_REQUESTER':
      case 'MANUAL_TRIAGE':
        return 'badge-warning';
      case 'RESOLVED':
      case 'CONFIRMED':
      case 'CLOSED':
        return 'badge-success';
      case 'CANCELLED':
      case 'REJECTED':
      case 'DUPLICATE':
        return 'badge-danger';
      case 'REOPENED':
        return 'badge-warning';
      default:
        return 'badge-secondary';
    }
  };

  return (
    <div
      className={`ticket-history-view ${className}`}
      style={{
        background: 'rgba(0, 0, 0, 0.2)',
        borderRadius: 'var(--radius-md)',
        border: '1px solid var(--border-subtle)',
        padding: '1.25rem',
      }}
    >
      <div
        style={{
          display: 'flex',
          justifyContent: 'space-between',
          alignItems: 'center',
          marginBottom: '1rem',
        }}
      >
        <div style={{ display: 'flex', alignItems: 'center', gap: '0.5rem' }}>
          <History size={16} color="var(--primary)" />
          <h4
            style={{
              margin: 0,
              fontSize: '0.95rem',
              fontWeight: 600,
              color: 'var(--text-primary)',
            }}
          >
            Lifecycle Transition History
          </h4>
        </div>
        <button
          onClick={handleRefresh}
          disabled={isLoading}
          className="btn btn-secondary btn-sm"
          style={{
            display: 'flex',
            alignItems: 'center',
            gap: '0.35rem',
            fontSize: '0.75rem',
            padding: '0.25rem 0.6rem',
          }}
          title="Refresh transition history"
          aria-label="Refresh transition history"
        >
          <RefreshCw
            size={12}
            className={isLoading ? 'spin-animation' : ''}
            style={{ animation: isLoading ? 'spin 1s linear infinite' : 'none' }}
          />
          Refresh
        </button>
      </div>

      {isLoading && (
        <div
          data-testid="history-loading"
          style={{
            display: 'flex',
            alignItems: 'center',
            justifyContent: 'center',
            gap: '0.5rem',
            padding: '1.5rem',
            color: 'var(--text-muted)',
            fontSize: '0.85rem',
          }}
        >
          <RefreshCw
            size={16}
            style={{ animation: 'spin 1s linear infinite' }}
          />
          <span>Loading transition history...</span>
        </div>
      )}

      {!isLoading && errorMessage && (
        <div
          data-testid="history-error"
          style={{
            display: 'flex',
            alignItems: 'flex-start',
            gap: '0.5rem',
            padding: '0.75rem 1rem',
            borderRadius: 'var(--radius-md)',
            background: 'rgba(239, 68, 68, 0.1)',
            border: '1px solid rgba(239, 68, 68, 0.3)',
            color: '#fca5a5',
            fontSize: '0.8125rem',
          }}
        >
          <AlertCircle size={16} style={{ flexShrink: 0, marginTop: '0.1rem' }} />
          <div>{errorMessage}</div>
        </div>
      )}

      {!isLoading && !errorMessage && history.length === 0 && (
        <div
          data-testid="history-empty"
          style={{
            textAlign: 'center',
            padding: '1.5rem 1rem',
            color: 'var(--text-muted)',
            fontSize: '0.8125rem',
          }}
        >
          No lifecycle transitions recorded yet.
        </div>
      )}

      {!isLoading && !errorMessage && history.length > 0 && (
        <div
          data-testid="history-list"
          style={{
            display: 'flex',
            flexDirection: 'column',
            gap: '0.75rem',
          }}
        >
          {history.map((item, index) => (
            <div
              key={item.id || index}
              data-testid="history-item"
              style={{
                position: 'relative',
                padding: '0.75rem 1rem',
                borderRadius: 'var(--radius-md)',
                background: 'rgba(255, 255, 255, 0.03)',
                border: '1px solid var(--border-subtle)',
                fontSize: '0.8125rem',
              }}
            >
              {/* Header: Transitions and Timestamp */}
              <div
                style={{
                  display: 'flex',
                  justifyContent: 'space-between',
                  alignItems: 'center',
                  flexWrap: 'wrap',
                  gap: '0.5rem',
                  marginBottom: '0.35rem',
                }}
              >
                <div style={{ display: 'flex', alignItems: 'center', gap: '0.4rem', flexWrap: 'wrap' }}>
                  {item.fromStatus ? (
                    <>
                      <span className={`badge ${getStatusBadgeClass(item.fromStatus)}`} style={{ fontSize: '0.7rem' }}>
                        {formatStatus(item.fromStatus)}
                      </span>
                      <ArrowRight size={12} color="var(--text-muted)" />
                    </>
                  ) : (
                    <>
                      <span className="badge badge-secondary" style={{ fontSize: '0.7rem' }}>
                        SUBMITTED
                      </span>
                      <ArrowRight size={12} color="var(--text-muted)" />
                    </>
                  )}
                  <span className={`badge ${getStatusBadgeClass(item.toStatus)}`} style={{ fontSize: '0.7rem' }}>
                    {formatStatus(item.toStatus)}
                  </span>
                </div>

                <div
                  style={{
                    display: 'flex',
                    alignItems: 'center',
                    gap: '0.3rem',
                    color: 'var(--text-muted)',
                    fontSize: '0.75rem',
                  }}
                >
                  <Clock size={12} />
                  <span>
                    {item.createdAt ? new Date(item.createdAt).toLocaleString() : 'N/A'}
                  </span>
                </div>
              </div>

              {/* Actor Information */}
              <div
                style={{
                  display: 'flex',
                  alignItems: 'center',
                  gap: '0.35rem',
                  fontSize: '0.75rem',
                  color: 'var(--text-secondary)',
                  marginBottom: item.transitionReason ? '0.35rem' : 0,
                }}
              >
                <User size={12} color="var(--primary)" />
                <span style={{ fontWeight: 600 }}>{item.actorName || 'System'}</span>
                {item.actorType && (
                  <span style={{ color: 'var(--text-muted)', fontSize: '0.7rem' }}>
                    ({item.actorType})
                  </span>
                )}
              </div>

              {/* Transition Remarks/Reason */}
              {item.transitionReason && (
                <div
                  style={{
                    display: 'flex',
                    alignItems: 'flex-start',
                    gap: '0.35rem',
                    color: 'var(--text-secondary)',
                    fontSize: '0.775rem',
                    background: 'rgba(0, 0, 0, 0.25)',
                    padding: '0.35rem 0.5rem',
                    borderRadius: 'var(--radius-sm)',
                    marginTop: '0.25rem',
                  }}
                >
                  <MessageSquare size={12} style={{ flexShrink: 0, marginTop: '0.15rem' }} />
                  <span>{item.transitionReason}</span>
                </div>
              )}
            </div>
          ))}
        </div>
      )}
    </div>
  );
};
