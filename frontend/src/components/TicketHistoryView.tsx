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
        background: 'var(--bg-card)',
        borderRadius: 'var(--radius-md)',
        border: '1px solid var(--border-subtle)',
        padding: 'var(--space-1250)',
      }}
    >
      <div
        style={{
          display: 'flex',
          justifyContent: 'space-between',
          alignItems: 'center',
          marginBottom: 'var(--space-1000)',
        }}
      >
        <div style={{ display: 'flex', alignItems: 'center', gap: 'var(--space-500)' }}>
          <History size={16} color="var(--primary)" />
          <h4
            style={{
              margin: 0,
              fontSize: 'var(--fs-950)',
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
            gap: 'var(--space-350)',
            fontSize: 'var(--fs-750)',
            padding: 'var(--space-250) var(--space-600)',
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
            gap: 'var(--space-500)',
            padding: 'var(--space-1500)',
            color: 'var(--text-muted)',
            fontSize: 'var(--fs-850)',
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
            gap: 'var(--space-500)',
            padding: 'var(--space-750) var(--space-1000)',
            borderRadius: 'var(--radius-md)',
            background: 'var(--danger-bg)',
            border: '1px solid var(--danger-border)',
            color: 'var(--danger-text)',
            fontSize: 'var(--fs-812)',
          }}
        >
          <AlertCircle size={16} style={{ flexShrink: 0, marginTop: 'var(--space-100)' }} />
          <div>{errorMessage}</div>
        </div>
      )}

      {!isLoading && !errorMessage && history.length === 0 && (
        <div
          data-testid="history-empty"
          style={{
            textAlign: 'center',
            padding: 'var(--space-1500) var(--space-1000)',
            color: 'var(--text-muted)',
            fontSize: 'var(--fs-812)',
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
            gap: 'var(--space-750)',
          }}
        >
          {history.map((item, index) => (
            <div
              key={item.id || index}
              data-testid="history-item"
              style={{
                position: 'relative',
                padding: 'var(--space-750) var(--space-1000)',
                borderRadius: 'var(--radius-md)',
                background: 'var(--bg-primary)',
                border: '1px solid var(--border-subtle)',
                fontSize: 'var(--fs-812)',
              }}
            >
              {/* Header: Transitions and Timestamp */}
              <div
                style={{
                  display: 'flex',
                  justifyContent: 'space-between',
                  alignItems: 'center',
                  flexWrap: 'wrap',
                  gap: 'var(--space-500)',
                  marginBottom: 'var(--space-350)',
                }}
              >
                <div style={{ display: 'flex', alignItems: 'center', gap: 'var(--space-400)', flexWrap: 'wrap' }}>
                  {item.fromStatus ? (
                    <>
                      <span className={`badge ${getStatusBadgeClass(item.fromStatus)}`} style={{ fontSize: 'var(--fs-700)' }}>
                        {formatStatus(item.fromStatus)}
                      </span>
                      <ArrowRight size={12} color="var(--text-muted)" />
                    </>
                  ) : (
                    <>
                      <span className="badge badge-secondary" style={{ fontSize: 'var(--fs-700)' }}>
                        SUBMITTED
                      </span>
                      <ArrowRight size={12} color="var(--text-muted)" />
                    </>
                  )}
                  <span className={`badge ${getStatusBadgeClass(item.toStatus)}`} style={{ fontSize: 'var(--fs-700)' }}>
                    {formatStatus(item.toStatus)}
                  </span>
                </div>

                <div
                  style={{
                    display: 'flex',
                    alignItems: 'center',
                    gap: 'var(--space-300)',
                    color: 'var(--text-muted)',
                    fontSize: 'var(--fs-750)',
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
                  gap: 'var(--space-350)',
                  fontSize: 'var(--fs-750)',
                  color: 'var(--text-secondary)',
                  marginBottom: item.transitionReason ? '0.35rem' : 0,
                }}
              >
                <User size={12} color="var(--primary)" />
                <span style={{ fontWeight: 600 }}>{item.actorName || 'System'}</span>
                {item.actorType && (
                  <span style={{ color: 'var(--text-muted)', fontSize: 'var(--fs-700)' }}>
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
                    gap: 'var(--space-350)',
                    color: 'var(--text-primary)',
                    fontSize: 'var(--fs-775)',
                    background: 'var(--bg-card)',
                    border: '1px solid var(--border-subtle)',
                    padding: 'var(--space-350) var(--space-500)',
                    borderRadius: 'var(--radius-sm)',
                    marginTop: 'var(--space-250)',
                  }}
                >
                  <MessageSquare size={12} style={{ flexShrink: 0, marginTop: 'var(--space-150)' }} />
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

