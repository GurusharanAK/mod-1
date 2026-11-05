import React, { useState, useEffect, useCallback } from 'react';
import type { TicketSummary, TicketDetail, TicketStatus } from '../types';
import { api } from '../services/api';
import { TicketHistoryView } from './TicketHistoryView';
import {
  Wrench,
  AlertOctagon,
  AlertTriangle,
  Play,
  Pause,
  CheckCircle2,
  ExternalLink,
  MessageSquare,
  Lock,
  Send,
  RefreshCw,
  GitBranch,
  FileText,
  X
} from 'lucide-react';

export const ResolverConsole: React.FC = () => {
  const [tickets, setTickets] = useState<TicketSummary[]>([]);
  const [selectedTicket, setSelectedTicket] = useState<TicketSummary | null>(null);
  const [ticketDetail, setTicketDetail] = useState<TicketDetail | null>(null);
  const [statusFilter, setStatusFilter] = useState<string>('ACTIVE');
  const [loading, setLoading] = useState(false);
  const [actionLoading, setActionLoading] = useState(false);
  const [notification, setNotification] = useState<{ type: 'success' | 'error'; message: string } | null>(null);

  // Resolution Modal State
  const [isResolveModalOpen, setIsResolveModalOpen] = useState(false);
  const [resolutionSummary, setResolutionSummary] = useState('');
  const [rootCauseCategory, setRootCauseCategory] = useState('CODE_DEFECT');

  // Jira Modal State
  const [isJiraModalOpen, setIsJiraModalOpen] = useState(false);
  const [jiraProjectKey, setJiraProjectKey] = useState('PROJ');
  const [jiraIssueType, setJiraIssueType] = useState('Bug');
  const [jiraSummary, setJiraSummary] = useState('');

  // Azure DevOps Modal State
  const [isAdoModalOpen, setIsAdoModalOpen] = useState(false);
  const [adoProject, setAdoProject] = useState('Operations');
  const [adoWorkItemType, setAdoWorkItemType] = useState('Bug');
  const [adoTitle, setAdoTitle] = useState('');

  // Comment State
  const [commentText, setCommentText] = useState('');
  const [isInternalComment, setIsInternalComment] = useState(false);

  const selectTicket = useCallback(async (ticket: TicketSummary) => {
    setSelectedTicket(ticket);
    try {
      const detail = await api.getTicketDetail(ticket.id);
      setTicketDetail(detail);
      setJiraSummary(`[${ticket.ticketNumber}] ${ticket.title}`);
      setAdoTitle(`[${ticket.ticketNumber}] ${ticket.title}`);
    } catch (err: any) {
      console.error('Failed to load ticket detail', err);
    }
  }, []);

  const loadTickets = useCallback(async () => {
    setLoading(true);
    try {
      const res = await api.getTickets({ size: 100 });
      let all = res.content || [];
      if (statusFilter === 'ACTIVE') {
        all = all.filter(t => ['TRIAGED', 'ASSIGNED', 'IN_PROGRESS', 'PENDING_REQUESTER'].includes(t.status));
      } else if (statusFilter !== 'ALL') {
        all = all.filter(t => t.status === statusFilter);
      }
      setTickets(all);
      if (all.length > 0 && !selectedTicket) {
        void selectTicket(all[0]);
      }
    } catch (err: any) {
      setNotification({ type: 'error', message: err.message || 'Failed to load assigned tickets' });
    } finally {
      setLoading(false);
    }
  }, [statusFilter, selectedTicket, selectTicket]);

  useEffect(() => {
    let active = true;
    api.getTickets({ size: 100 }).then(res => {
      if (!active) return;
      let all = res.content || [];
      if (statusFilter === 'ACTIVE') {
        all = all.filter(t => ['TRIAGED', 'ASSIGNED', 'IN_PROGRESS', 'PENDING_REQUESTER'].includes(t.status));
      } else if (statusFilter !== 'ALL') {
        all = all.filter(t => t.status === statusFilter);
      }
      setTickets(all);
      if (all.length > 0) {
        setSelectedTicket(prev => {
          if (!prev || !all.find(t => t.id === prev.id)) {
            void selectTicket(all[0]);
            return all[0];
          }
          return prev;
        });
      }
      setLoading(false);
    }).catch((err: any) => {
      if (!active) return;
      setNotification({ type: 'error', message: err.message || 'Failed to load assigned tickets' });
      setLoading(false);
    });

    return () => {
      active = false;
    };
  }, [statusFilter, selectTicket]);

  const handleTransition = async (targetStatus: TicketStatus, reason?: string, resSummary?: string, rcCategory?: string) => {
    if (!selectedTicket) return;
    setActionLoading(true);
    try {
      const updated = await api.transitionTicket(
        selectedTicket.id,
        targetStatus,
        reason,
        resSummary,
        rcCategory
      );
      setTicketDetail(updated);
      setSelectedTicket(updated);
      setNotification({ type: 'success', message: `Ticket moved to ${targetStatus} successfully!` });
      setIsResolveModalOpen(false);
      setResolutionSummary('');
      await loadTickets();
    } catch (err: any) {
      setNotification({ type: 'error', message: err.message || 'Transition failed' });
    } finally {
      setActionLoading(false);
    }
  };

  const handleResolveSubmit = (e: React.FormEvent) => {
    e.preventDefault();
    if (!resolutionSummary.trim()) {
      setNotification({ type: 'error', message: 'Resolution summary is required' });
      return;
    }
    handleTransition('RESOLVED', 'Ticket successfully resolved', resolutionSummary, rootCauseCategory);
  };

  const handleCreateJira = async (e: React.FormEvent) => {
    e.preventDefault();
    if (!selectedTicket || !jiraProjectKey.trim() || !jiraSummary.trim()) return;
    setActionLoading(true);
    try {
      const res = await api.createJiraIssue(selectedTicket.id, jiraProjectKey.trim(), jiraIssueType, jiraSummary.trim());
      setNotification({ type: 'success', message: `Jira Issue Created: ${res.externalKey || 'Success'}` });
      setIsJiraModalOpen(false);
      if (selectedTicket) selectTicket(selectedTicket);
    } catch (err: any) {
      setNotification({ type: 'error', message: err.message || 'Failed to create Jira issue' });
    } finally {
      setActionLoading(false);
    }
  };

  const handleCreateAdo = async (e: React.FormEvent) => {
    e.preventDefault();
    if (!selectedTicket || !adoProject.trim() || !adoTitle.trim()) return;
    setActionLoading(true);
    try {
      const res = await api.createAdoWorkItem(selectedTicket.id, adoProject.trim(), adoWorkItemType, adoTitle.trim());
      setNotification({ type: 'success', message: `Azure DevOps Work Item Created: ${res.externalKey || 'Success'}` });
      setIsAdoModalOpen(false);
      if (selectedTicket) selectTicket(selectedTicket);
    } catch (err: any) {
      setNotification({ type: 'error', message: err.message || 'Failed to create ADO item' });
    } finally {
      setActionLoading(false);
    }
  };

  const handleAddComment = async (e: React.FormEvent) => {
    e.preventDefault();
    if (!selectedTicket || !commentText.trim()) return;
    setActionLoading(true);
    try {
      await api.addComment(selectedTicket.id, commentText.trim(), isInternalComment);
      setCommentText('');
      const updated = await api.getTicketDetail(selectedTicket.id);
      setTicketDetail(updated);
      setNotification({ type: 'success', message: 'Comment added' });
    } catch (err: any) {
      setNotification({ type: 'error', message: err.message || 'Failed to post comment' });
    } finally {
      setActionLoading(false);
    }
  };

  return (
    <div style={{ maxWidth: 1400, margin: '2rem auto', padding: '0 1.5rem' }}>
      {/* Notifications */}
      {notification && (
        <div style={{
          padding: '1rem 1.5rem',
          borderRadius: 'var(--radius-md)',
          marginBottom: '1.5rem',
          background: notification.type === 'success' ? 'rgba(16, 185, 129, 0.15)' : 'rgba(244, 63, 94, 0.15)',
          border: `1px solid ${notification.type === 'success' ? 'rgba(16, 185, 129, 0.4)' : 'rgba(244, 63, 94, 0.4)'}`,
          color: notification.type === 'success' ? '#34d399' : '#fb7185',
          display: 'flex',
          alignItems: 'center',
          justifyContent: 'space-between'
        }}>
          <span>{notification.message}</span>
          <button onClick={() => setNotification(null)} style={{ background: 'none', border: 'none', color: 'inherit', cursor: 'pointer' }}>
            <X size={18} />
          </button>
        </div>
      )}

      {/* Header bar */}
      <div style={{ display: 'flex', justifyContent: 'space-between', alignItems: 'center', marginBottom: '1.5rem' }}>
        <div>
          <h1 style={{ fontSize: '1.75rem', fontWeight: 700, margin: 0, display: 'flex', alignItems: 'center', gap: '0.75rem' }}>
            <Wrench color="var(--primary)" size={26} />
            Resolver Workstation • Engineering Execution
          </h1>
          <p style={{ color: 'var(--text-secondary)', margin: '0.25rem 0 0 0', fontSize: '0.875rem' }}>
            Manage assigned incidents, track SLA countdowns, pause/resume timelines, and link bugs to Jira &amp; Azure DevOps.
          </p>
        </div>
        <div style={{ display: 'flex', gap: '0.75rem' }}>
          <select
            className="input"
            style={{ width: 'auto' }}
            value={statusFilter}
            onChange={(e) => setStatusFilter(e.target.value)}
          >
            <option value="ACTIVE">Active Workload</option>
            <option value="ALL">All Statuses</option>
            <option value="ASSIGNED">Assigned</option>
            <option value="IN_PROGRESS">In Progress</option>
            <option value="PENDING_REQUESTER">Pending Requester</option>
            <option value="RESOLVED">Resolved</option>
          </select>
          <button
            onClick={loadTickets}
            disabled={loading}
            className="btn btn-secondary"
            style={{ display: 'flex', alignItems: 'center', gap: '0.5rem' }}
          >
            <RefreshCw size={16} className={loading ? 'spin' : ''} />
            Refresh
          </button>
        </div>
      </div>

      {/* Main split grid */}
      <div style={{ display: 'grid', gridTemplateColumns: '380px 1fr', gap: '1.5rem' }}>
        {/* Left Column: Assigned Tickets List */}
        <div className="card" style={{ padding: '1.25rem', height: 'calc(100vh - 220px)', overflowY: 'auto' }}>
          <div style={{ display: 'flex', justifyContent: 'space-between', alignItems: 'center', marginBottom: '1rem', paddingBottom: '0.75rem', borderBottom: '1px solid var(--border-subtle)' }}>
            <span style={{ fontWeight: 600, fontSize: '0.875rem', textTransform: 'uppercase', letterSpacing: '0.05em', color: 'var(--text-secondary)' }}>
              Assigned Tickets
            </span>
            <span className="badge badge-info">{tickets.length}</span>
          </div>

          {loading && tickets.length === 0 ? (
            <div style={{ textAlign: 'center', padding: '3rem 1rem', color: 'var(--text-muted)' }}>
              <RefreshCw size={24} className="spin" style={{ marginBottom: '0.75rem' }} />
              <div>Loading tickets...</div>
            </div>
          ) : tickets.length === 0 ? (
            <div style={{ textAlign: 'center', padding: '3rem 1rem', color: 'var(--text-muted)' }}>
              <CheckCircle2 size={36} color="var(--success)" style={{ marginBottom: '0.75rem', opacity: 0.8 }} />
              <div style={{ fontWeight: 600, color: 'var(--text-primary)' }}>No Tickets Assigned</div>
              <p style={{ fontSize: '0.8125rem' }}>There are currently no tickets matching this filter.</p>
            </div>
          ) : (
            <div style={{ display: 'flex', flexDirection: 'column', gap: '0.75rem' }}>
              {tickets.map(ticket => {
                const isSelected = selectedTicket?.id === ticket.id;
                return (
                  <div
                    key={ticket.id}
                    onClick={() => selectTicket(ticket)}
                    style={{
                      padding: '1rem',
                      borderRadius: 'var(--radius-md)',
                      background: isSelected ? 'rgba(99, 102, 241, 0.12)' : 'var(--bg-glass)',
                      border: `1px solid ${isSelected ? 'var(--primary)' : 'var(--border-subtle)'}`,
                      cursor: 'pointer',
                      transition: 'all 0.15s ease'
                    }}
                  >
                    <div style={{ display: 'flex', justifyContent: 'space-between', alignItems: 'flex-start', marginBottom: '0.35rem' }}>
                      <span style={{ fontWeight: 700, fontSize: '0.85rem', color: 'var(--primary)' }}>
                        {ticket.ticketNumber}
                      </span>
                      <div style={{ display: 'flex', gap: '0.35rem' }}>
                        {ticket.slaBreached && (
                          <span className="badge badge-danger" style={{ display: 'flex', alignItems: 'center', gap: '0.2rem' }}>
                            <AlertOctagon size={11} /> BREACHED
                          </span>
                        )}
                        {!ticket.slaBreached && ticket.slaAtRisk && (
                          <span className="badge badge-warning" style={{ display: 'flex', alignItems: 'center', gap: '0.2rem' }}>
                            <AlertTriangle size={11} /> AT RISK
                          </span>
                        )}
                        <span className={`badge badge-${ticket.priority?.toLowerCase() || 'p3'}`}>
                          {ticket.priority || 'P3'}
                        </span>
                      </div>
                    </div>
                    <div style={{ fontWeight: 600, fontSize: '0.9rem', marginBottom: '0.4rem', color: 'var(--text-primary)', whiteSpace: 'nowrap', overflow: 'hidden', textOverflow: 'ellipsis' }}>
                      {ticket.title}
                    </div>
                    <div style={{ display: 'flex', justifyContent: 'space-between', alignItems: 'center', fontSize: '0.75rem', color: 'var(--text-muted)' }}>
                      <span className="badge badge-secondary">{ticket.status}</span>
                      <span>{ticket.requesterName}</span>
                    </div>
                  </div>
                );
              })}
            </div>
          )}
        </div>

        {/* Right Column: Ticket Workspace */}
        {selectedTicket && ticketDetail ? (
          <div style={{ display: 'flex', flexDirection: 'column', gap: '1.25rem', height: 'calc(100vh - 220px)', overflowY: 'auto' }}>
            {/* Top Workspace Bar & Workflow Actions */}
            <div className="card" style={{ padding: '1.5rem' }}>
              <div style={{ display: 'flex', justifyContent: 'space-between', alignItems: 'flex-start', marginBottom: '1.25rem' }}>
                <div>
                  <div style={{ display: 'flex', alignItems: 'center', gap: '0.75rem', marginBottom: '0.35rem' }}>
                    <span style={{ fontSize: '1.35rem', fontWeight: 800, color: 'var(--primary)' }}>
                      {ticketDetail.ticketNumber}
                    </span>
                    <span className="badge badge-info">{ticketDetail.submissionType}</span>
                    <span className={`badge badge-${ticketDetail.priority?.toLowerCase() || 'p3'}`}>{ticketDetail.priority}</span>
                    <span className="badge badge-secondary">{ticketDetail.status}</span>
                  </div>
                  <h2 style={{ fontSize: '1.3rem', fontWeight: 700, margin: '0 0 0.5rem 0' }}>
                    {ticketDetail.title}
                  </h2>
                </div>

                {/* State Transition Action Bar */}
                <div style={{ display: 'flex', gap: '0.5rem', flexWrap: 'wrap' }}>
                  {(ticketDetail.status === 'ASSIGNED' || ticketDetail.status === 'TRIAGED') && (
                    <button
                      onClick={() => handleTransition('IN_PROGRESS', 'Resolver accepted and initiated investigation')}
                      disabled={actionLoading}
                      className="btn btn-primary"
                      style={{ display: 'flex', alignItems: 'center', gap: '0.4rem' }}
                    >
                      <Play size={15} /> Start Investigation
                    </button>
                  )}

                  {ticketDetail.status === 'IN_PROGRESS' && (
                    <>
                      <button
                        onClick={() => handleTransition('PENDING_REQUESTER', 'Awaiting requester logs and verification')}
                        disabled={actionLoading}
                        className="btn btn-secondary"
                        style={{ display: 'flex', alignItems: 'center', gap: '0.4rem' }}
                      >
                        <Pause size={15} color="#f59e0b" /> Wait for Requester (Pause SLA)
                      </button>
                      <button
                        onClick={() => setIsResolveModalOpen(true)}
                        disabled={actionLoading}
                        className="btn btn-primary"
                        style={{ display: 'flex', alignItems: 'center', gap: '0.4rem' }}
                      >
                        <CheckCircle2 size={15} /> Resolve Ticket
                      </button>
                    </>
                  )}

                  {ticketDetail.status === 'PENDING_REQUESTER' && (
                    <button
                      onClick={() => handleTransition('IN_PROGRESS', 'Requester replied; resuming investigation')}
                      disabled={actionLoading}
                      className="btn btn-primary"
                      style={{ display: 'flex', alignItems: 'center', gap: '0.4rem' }}
                    >
                      <Play size={15} /> Resume Work (Unpause SLA)
                    </button>
                  )}
                </div>
              </div>

              {/* SLA & Deadlines Banner */}
              <div style={{
                background: ticketDetail.slaBreached 
                  ? 'rgba(244, 63, 94, 0.15)' 
                  : ticketDetail.slaAtRisk 
                    ? 'rgba(245, 158, 11, 0.15)' 
                    : 'rgba(0, 0, 0, 0.25)',
                border: `1px solid ${
                  ticketDetail.slaBreached 
                    ? 'rgba(244, 63, 94, 0.4)' 
                    : ticketDetail.slaAtRisk 
                      ? 'rgba(245, 158, 11, 0.4)' 
                      : 'var(--border-subtle)'
                }`,
                padding: '1rem',
                borderRadius: 'var(--radius-md)',
                display: 'grid',
                gridTemplateColumns: 'repeat(auto-fit, minmax(180px, 1fr))',
                gap: '1rem',
                fontSize: '0.8125rem',
                marginBottom: '1rem'
              }}>
                <div>
                  <div style={{ color: 'var(--text-muted)' }}>Response Deadline</div>
                  <div style={{ fontWeight: 600, color: 'var(--text-primary)' }}>
                    {ticketDetail.responseDeadline ? new Date(ticketDetail.responseDeadline).toLocaleString() : 'N/A'}
                  </div>
                </div>
                <div>
                  <div style={{ color: 'var(--text-muted)' }}>Resolution Deadline</div>
                  <div style={{ fontWeight: 600, color: 'var(--text-primary)' }}>
                    {ticketDetail.resolutionDeadline ? new Date(ticketDetail.resolutionDeadline).toLocaleString() : 'N/A'}
                  </div>
                </div>
                <div>
                  <div style={{ color: 'var(--text-muted)' }}>SLA Paused Total</div>
                  <div style={{ fontWeight: 600, color: 'var(--text-primary)' }}>
                    {Math.round((ticketDetail.slaPausedTotalSeconds || 0) / 60)} minutes
                  </div>
                </div>
                <div>
                  <div style={{ color: 'var(--text-muted)' }}>SLA Health</div>
                  <div style={{ fontWeight: 700, color: ticketDetail.slaBreached ? '#fb7185' : ticketDetail.slaAtRisk ? '#fcd34d' : '#34d399' }}>
                    {ticketDetail.slaBreached ? 'BREACHED' : ticketDetail.slaAtRisk ? 'AT RISK' : 'ON TRACK'}
                  </div>
                </div>
              </div>

              {/* Description */}
              <div style={{ background: 'rgba(0,0,0,0.2)', padding: '1rem', borderRadius: 'var(--radius-md)', marginBottom: '1rem' }}>
                <div style={{ fontSize: '0.75rem', color: 'var(--text-muted)', textTransform: 'uppercase', marginBottom: '0.35rem' }}>Description</div>
                <div style={{ color: 'var(--text-secondary)', fontSize: '0.9rem', lineHeight: 1.6 }}>{ticketDetail.description}</div>
              </div>

              {/* Requester & Metadata */}
              <div style={{ display: 'grid', gridTemplateColumns: 'repeat(auto-fit, minmax(200px, 1fr))', gap: '0.75rem', fontSize: '0.8125rem' }}>
                <div><span style={{ color: 'var(--text-muted)' }}>Requester: </span><b>{ticketDetail.requesterName}</b> ({ticketDetail.requesterEmpId})</div>
                <div><span style={{ color: 'var(--text-muted)' }}>Email: </span><b>{ticketDetail.requesterEmail}</b></div>
                <div><span style={{ color: 'var(--text-muted)' }}>Location: </span><b>{ticketDetail.requesterLocation}</b></div>
                <div><span style={{ color: 'var(--text-muted)' }}>Team: </span><b>{ticketDetail.assignedTeam || 'Unassigned'}</b></div>
              </div>
            </div>

            {/* Resolution Information if Resolved */}
            {ticketDetail.status === 'RESOLVED' && (
              <div className="card" style={{ padding: '1.25rem', background: 'rgba(16, 185, 129, 0.1)', border: '1px solid rgba(16, 185, 129, 0.3)' }}>
                <div style={{ display: 'flex', alignItems: 'center', gap: '0.5rem', marginBottom: '0.5rem', color: '#34d399', fontWeight: 700 }}>
                  <CheckCircle2 size={18} /> Ticket Resolved
                </div>
                <div style={{ fontSize: '0.875rem', marginBottom: '0.5rem' }}>
                  <b>Summary:</b> {ticketDetail.resolutionSummary || 'Resolved by engineering'}
                </div>
                <div style={{ fontSize: '0.8125rem', color: 'var(--text-secondary)' }}>
                  <b>Root Cause:</b> {ticketDetail.rootCauseCategory || 'CODE_DEFECT'} • <b>Resolved At:</b> {ticketDetail.resolvedAt ? new Date(ticketDetail.resolvedAt).toLocaleString() : 'Just now'}
                </div>
              </div>
            )}

            {/* External Bug Trackers Integration */}
            <div className="card" style={{ padding: '1.25rem' }}>
              <div style={{ display: 'flex', justifyContent: 'space-between', alignItems: 'center', marginBottom: '1rem' }}>
                <div style={{ display: 'flex', alignItems: 'center', gap: '0.5rem' }}>
                  <GitBranch size={18} color="var(--primary)" />
                  <span style={{ fontWeight: 700, fontSize: '0.95rem' }}>External Bug Trackers (1-Click Sync)</span>
                </div>
                <div style={{ display: 'flex', gap: '0.5rem' }}>
                  <button
                    onClick={() => setIsJiraModalOpen(true)}
                    className="btn btn-secondary"
                    style={{ fontSize: '0.8125rem', display: 'flex', alignItems: 'center', gap: '0.35rem' }}
                  >
                    <ExternalLink size={13} /> Link Jira Bug
                  </button>
                  <button
                    onClick={() => setIsAdoModalOpen(true)}
                    className="btn btn-secondary"
                    style={{ fontSize: '0.8125rem', display: 'flex', alignItems: 'center', gap: '0.35rem' }}
                  >
                    <ExternalLink size={13} /> Link Azure DevOps
                  </button>
                </div>
              </div>
              <p style={{ fontSize: '0.8125rem', color: 'var(--text-secondary)', margin: 0 }}>
                Directly spin up corresponding defect tracking items in enterprise project management backends with automatic bi-directional webhook status synchronisation.
              </p>
            </div>

            {/* Comments & Activity Log */}
            <div className="card" style={{ padding: '1.5rem' }}>
              <div style={{ display: 'flex', alignItems: 'center', gap: '0.5rem', marginBottom: '1rem' }}>
                <MessageSquare size={18} color="var(--primary)" />
                <span style={{ fontWeight: 700, fontSize: '0.95rem' }}>Communication &amp; Engineering Activity</span>
              </div>

              {/* Existing comments */}
              <div style={{ display: 'flex', flexDirection: 'column', gap: '0.75rem', marginBottom: '1.5rem', maxHeight: 250, overflowY: 'auto' }}>
                {ticketDetail.comments && ticketDetail.comments.length > 0 ? (
                  ticketDetail.comments.map(c => (
                    <div
                      key={c.id}
                      style={{
                        padding: '0.75rem 1rem',
                        borderRadius: 'var(--radius-md)',
                        background: c.isInternal ? 'rgba(245, 158, 11, 0.08)' : 'rgba(255,255,255,0.03)',
                        border: `1px solid ${c.isInternal ? 'rgba(245, 158, 11, 0.3)' : 'var(--border-subtle)'}`
                      }}
                    >
                      <div style={{ display: 'flex', justifyContent: 'space-between', alignItems: 'center', marginBottom: '0.25rem' }}>
                        <div style={{ display: 'flex', alignItems: 'center', gap: '0.4rem', fontSize: '0.8125rem', fontWeight: 600 }}>
                          <span>{c.authorName}</span>
                          {c.isInternal && (
                            <span style={{ fontSize: '0.7rem', color: '#f59e0b', display: 'flex', alignItems: 'center', gap: '0.2rem' }}>
                              <Lock size={10} /> Internal Note
                            </span>
                          )}
                        </div>
                        <span style={{ fontSize: '0.75rem', color: 'var(--text-muted)' }}>
                          {new Date(c.createdAt).toLocaleTimeString([], { hour: '2-digit', minute: '2-digit' })}
                        </span>
                      </div>
                      <div style={{ fontSize: '0.85rem', color: 'var(--text-secondary)' }}>{c.commentText}</div>
                    </div>
                  ))
                ) : (
                  <div style={{ fontSize: '0.8125rem', color: 'var(--text-muted)', textAlign: 'center', padding: '1rem' }}>
                    No comments or notes posted yet.
                  </div>
                )}
              </div>

              {/* Add comment box */}
              <form onSubmit={handleAddComment}>
                <div style={{ display: 'flex', flexDirection: 'column', gap: '0.5rem' }}>
                  <textarea
                    className="input"
                    rows={2}
                    placeholder="Write a message to requester or engineering team..."
                    value={commentText}
                    onChange={(e) => setCommentText(e.target.value)}
                    required
                  />
                  <div style={{ display: 'flex', justifyContent: 'space-between', alignItems: 'center' }}>
                    <label style={{ display: 'flex', alignItems: 'center', gap: '0.4rem', fontSize: '0.8125rem', cursor: 'pointer', color: 'var(--text-secondary)' }}>
                      <input
                        type="checkbox"
                        checked={isInternalComment}
                        onChange={(e) => setIsInternalComment(e.target.checked)}
                      />
                      Internal note only (invisible to requester)
                    </label>
                    <button
                      type="submit"
                      disabled={actionLoading}
                      className="btn btn-secondary"
                      style={{ fontSize: '0.8125rem', display: 'flex', alignItems: 'center', gap: '0.35rem' }}
                    >
                      <Send size={13} /> Send Note
                    </button>
                  </div>
                </div>
              </form>
            </div>

            {/* Lifecycle Transition History (F-12) */}
            <div style={{ marginTop: '0.25rem' }}>
              <TicketHistoryView ticketId={ticketDetail.id} />
            </div>
          </div>
        ) : (
          <div className="card" style={{ display: 'flex', flexDirection: 'column', alignItems: 'center', justifyContent: 'center', height: 'calc(100vh - 220px)', color: 'var(--text-muted)' }}>
            <FileText size={48} style={{ opacity: 0.3, marginBottom: '1rem' }} />
            <div style={{ fontSize: '1.1rem', fontWeight: 600, color: 'var(--text-primary)' }}>Select an Assigned Ticket</div>
            <p style={{ fontSize: '0.875rem' }}>Click any ticket on the left to start work, pause SLA, or record a resolution.</p>
          </div>
        )}
      </div>

      {/* Resolution Modal */}
      {isResolveModalOpen && (
        <div style={{
          position: 'fixed',
          top: 0,
          left: 0,
          right: 0,
          bottom: 0,
          background: 'rgba(0,0,0,0.7)',
          backdropFilter: 'blur(8px)',
          display: 'flex',
          alignItems: 'center',
          justifyContent: 'center',
          zIndex: 100,
          padding: '1rem'
        }}>
          <div className="card" style={{ width: '100%', maxWidth: 520, padding: '1.75rem' }}>
            <h2 style={{ fontSize: '1.25rem', fontWeight: 700, margin: '0 0 0.5rem 0', display: 'flex', alignItems: 'center', gap: '0.5rem' }}>
              <CheckCircle2 size={20} color="var(--success)" />
              Resolve Ticket {selectedTicket?.ticketNumber}
            </h2>
            <p style={{ fontSize: '0.8125rem', color: 'var(--text-secondary)', marginBottom: '1.25rem' }}>
              Finalize resolution details and classify the root cause for reporting and analytics.
            </p>

            <form onSubmit={handleResolveSubmit} style={{ display: 'flex', flexDirection: 'column', gap: '1rem' }}>
              <div>
                <label className="form-label">Root Cause Category *</label>
                <select
                  className="input"
                  value={rootCauseCategory}
                  onChange={(e) => setRootCauseCategory(e.target.value)}
                  required
                >
                  <option value="CODE_DEFECT">Code Defect / Software Bug</option>
                  <option value="INFRASTRUCTURE">Infrastructure / Hardware Outage</option>
                  <option value="CONFIGURATION">Configuration / Environment Drift</option>
                  <option value="USER_ERROR">User Error / Misunderstanding</option>
                  <option value="THIRD_PARTY">Third-Party Vendor / External API</option>
                  <option value="DATA_CORRUPTION">Data Corruption / Database Issue</option>
                  <option value="OTHER">Other / Uncategorized</option>
                </select>
              </div>

              <div>
                <label className="form-label">Resolution Summary *</label>
                <textarea
                  className="input"
                  rows={4}
                  placeholder="Describe how the problem was remediated, patches deployed, or workarounds applied..."
                  value={resolutionSummary}
                  onChange={(e) => setResolutionSummary(e.target.value)}
                  required
                />
              </div>

              <div style={{ display: 'flex', justifyContent: 'flex-end', gap: '0.75rem', marginTop: '0.5rem' }}>
                <button
                  type="button"
                  onClick={() => setIsResolveModalOpen(false)}
                  className="btn btn-secondary"
                >
                  Cancel
                </button>
                <button
                  type="submit"
                  disabled={actionLoading}
                  className="btn btn-primary"
                >
                  Confirm Resolution
                </button>
              </div>
            </form>
          </div>
        </div>
      )}

      {/* Jira Modal */}
      {isJiraModalOpen && (
        <div style={{
          position: 'fixed',
          top: 0,
          left: 0,
          right: 0,
          bottom: 0,
          background: 'rgba(0,0,0,0.7)',
          backdropFilter: 'blur(8px)',
          display: 'flex',
          alignItems: 'center',
          justifyContent: 'center',
          zIndex: 100,
          padding: '1rem'
        }}>
          <div className="card" style={{ width: '100%', maxWidth: 480, padding: '1.75rem' }}>
            <h2 style={{ fontSize: '1.25rem', fontWeight: 700, margin: '0 0 0.5rem 0', display: 'flex', alignItems: 'center', gap: '0.5rem' }}>
              <ExternalLink size={20} color="var(--primary)" />
              Create Jira Defect
            </h2>
            <p style={{ fontSize: '0.8125rem', color: 'var(--text-secondary)', marginBottom: '1.25rem' }}>
              Push issue details into corporate Jira repository.
            </p>

            <form onSubmit={handleCreateJira} style={{ display: 'flex', flexDirection: 'column', gap: '1rem' }}>
              <div style={{ display: 'grid', gridTemplateColumns: '1fr 1fr', gap: '1rem' }}>
                <div>
                  <label className="form-label">Project Key *</label>
                  <input
                    type="text"
                    className="input"
                    value={jiraProjectKey}
                    onChange={(e) => setJiraProjectKey(e.target.value)}
                    required
                  />
                </div>
                <div>
                  <label className="form-label">Issue Type *</label>
                  <select
                    className="input"
                    value={jiraIssueType}
                    onChange={(e) => setJiraIssueType(e.target.value)}
                  >
                    <option value="Bug">Bug</option>
                    <option value="Task">Task</option>
                    <option value="Incident">Incident</option>
                  </select>
                </div>
              </div>

              <div>
                <label className="form-label">Summary *</label>
                <input
                  type="text"
                  className="input"
                  value={jiraSummary}
                  onChange={(e) => setJiraSummary(e.target.value)}
                  required
                />
              </div>

              <div style={{ display: 'flex', justifyContent: 'flex-end', gap: '0.75rem', marginTop: '0.5rem' }}>
                <button
                  type="button"
                  onClick={() => setIsJiraModalOpen(false)}
                  className="btn btn-secondary"
                >
                  Cancel
                </button>
                <button
                  type="submit"
                  disabled={actionLoading}
                  className="btn btn-primary"
                >
                  Create Jira Issue
                </button>
              </div>
            </form>
          </div>
        </div>
      )}

      {/* Azure DevOps Modal */}
      {isAdoModalOpen && (
        <div style={{
          position: 'fixed',
          top: 0,
          left: 0,
          right: 0,
          bottom: 0,
          background: 'rgba(0,0,0,0.7)',
          backdropFilter: 'blur(8px)',
          display: 'flex',
          alignItems: 'center',
          justifyContent: 'center',
          zIndex: 100,
          padding: '1rem'
        }}>
          <div className="card" style={{ width: '100%', maxWidth: 480, padding: '1.75rem' }}>
            <h2 style={{ fontSize: '1.25rem', fontWeight: 700, margin: '0 0 0.5rem 0', display: 'flex', alignItems: 'center', gap: '0.5rem' }}>
              <ExternalLink size={20} color="var(--primary)" />
              Create Azure DevOps Work Item
            </h2>
            <p style={{ fontSize: '0.8125rem', color: 'var(--text-secondary)', marginBottom: '1.25rem' }}>
              Create tracking entity in Azure DevOps project board.
            </p>

            <form onSubmit={handleCreateAdo} style={{ display: 'flex', flexDirection: 'column', gap: '1rem' }}>
              <div style={{ display: 'grid', gridTemplateColumns: '1fr 1fr', gap: '1rem' }}>
                <div>
                  <label className="form-label">Project *</label>
                  <input
                    type="text"
                    className="input"
                    value={adoProject}
                    onChange={(e) => setAdoProject(e.target.value)}
                    required
                  />
                </div>
                <div>
                  <label className="form-label">Work Item Type *</label>
                  <select
                    className="input"
                    value={adoWorkItemType}
                    onChange={(e) => setAdoWorkItemType(e.target.value)}
                  >
                    <option value="Bug">Bug</option>
                    <option value="Issue">Issue</option>
                    <option value="Task">Task</option>
                  </select>
                </div>
              </div>

              <div>
                <label className="form-label">Title *</label>
                <input
                  type="text"
                  className="input"
                  value={adoTitle}
                  onChange={(e) => setAdoTitle(e.target.value)}
                  required
                />
              </div>

              <div style={{ display: 'flex', justifyContent: 'flex-end', gap: '0.75rem', marginTop: '0.5rem' }}>
                <button
                  type="button"
                  onClick={() => setIsAdoModalOpen(false)}
                  className="btn btn-secondary"
                >
                  Cancel
                </button>
                <button
                  type="submit"
                  disabled={actionLoading}
                  className="btn btn-primary"
                >
                  Create Work Item
                </button>
              </div>
            </form>
          </div>
        </div>
      )}
    </div>
  );
};
