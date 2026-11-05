import React, { useState, useEffect, useCallback } from 'react';
import type { TicketSummary, TicketDetail, TicketStatus } from '../types';
import { api } from '../services/api';
import { TicketHistoryView } from './TicketHistoryView';
import { TicketAttachmentsView } from './TicketAttachmentsView';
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
    <div style={{ maxWidth: 1400, margin: 'var(--space-2000) auto', padding: '0 var(--space-1500)' }}>
      {/* Notifications */}
      {notification && (
        <div className={`notice notice-${notification.type === 'success' ? 'success' : 'error'}`} role="status">
          <span>{notification.message}</span>
          <button onClick={() => setNotification(null)} style={{ background: 'none', border: 'none', color: 'inherit', cursor: 'pointer' }}>
            <X size={18} />
          </button>
        </div>
      )}

      {/* Header bar */}
      <div style={{ display: 'flex', justifyContent: 'space-between', alignItems: 'center', marginBottom: 'var(--space-1500)' }}>
        <div>
          <h1 style={{ fontSize: 'var(--fs-1750)', fontWeight: 700, margin: 0, display: 'flex', alignItems: 'center', gap: 'var(--space-750)' }}>
            <Wrench color="var(--primary)" size={26} />
            Resolver Workstation &bull; Engineering Execution
          </h1>
          <p style={{ color: 'var(--text-secondary)', margin: 'var(--space-250) 0 0 0', fontSize: 'var(--fs-875)' }}>
            Manage assigned incidents, track SLA countdowns, pause/resume timelines, and link bugs to Jira &amp; Azure DevOps.
          </p>
        </div>
        <div style={{ display: 'flex', gap: 'var(--space-750)' }}>
          <select
            aria-label="Filter tickets by status"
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
            style={{ display: 'flex', alignItems: 'center', gap: 'var(--space-500)' }}
          >
            <RefreshCw size={16} className={loading ? 'spin' : ''} />
            Refresh
          </button>
        </div>
      </div>

      {/* Main split grid */}
      <div className="split-grid">
        {/* Left Column: Assigned Tickets List */}
        <div className="card scroll-pane" style={{ padding: 'var(--space-1250)' }}>
          <div style={{ display: 'flex', justifyContent: 'space-between', alignItems: 'center', marginBottom: 'var(--space-1000)', paddingBottom: 'var(--space-750)', borderBottom: '1px solid var(--border-subtle)' }}>
            <span style={{ fontWeight: 600, fontSize: 'var(--fs-875)', textTransform: 'uppercase', letterSpacing: '0.05em', color: 'var(--text-secondary)' }}>
              Assigned Tickets
            </span>
            <span className="badge badge-info">{tickets.length}</span>
          </div>

          {loading && tickets.length === 0 ? (
            <div style={{ textAlign: 'center', padding: 'var(--space-3000) var(--space-1000)', color: 'var(--text-muted)' }}>
              <RefreshCw size={24} className="spin" style={{ marginBottom: 'var(--space-750)' }} />
              <div>Loading tickets...</div>
            </div>
          ) : tickets.length === 0 ? (
            <div style={{ textAlign: 'center', padding: 'var(--space-3000) var(--space-1000)', color: 'var(--text-muted)' }}>
              <CheckCircle2 size={36} color="var(--success)" style={{ marginBottom: 'var(--space-750)', opacity: 0.8 }} />
              <div style={{ fontWeight: 600, color: 'var(--text-primary)' }}>No Tickets Assigned</div>
              <p style={{ fontSize: 'var(--fs-812)' }}>There are currently no tickets matching this filter.</p>
            </div>
          ) : (
            <div style={{ display: 'flex', flexDirection: 'column', gap: 'var(--space-750)' }}>
              {tickets.map(ticket => {
                const isSelected = selectedTicket?.id === ticket.id;
                return (
                  <button
                    type="button"
                    key={ticket.id}
                    onClick={() => selectTicket(ticket)}
                    aria-pressed={isSelected}
                    className={`list-item${isSelected ? " is-selected" : ""}`}
                  >
                    <div style={{ display: 'flex', justifyContent: 'space-between', alignItems: 'flex-start', marginBottom: 'var(--space-350)' }}>
                      <span style={{ fontWeight: 700, fontSize: 'var(--fs-850)', color: 'var(--primary)' }}>
                        {ticket.ticketNumber}
                      </span>
                      <div style={{ display: 'flex', gap: 'var(--space-350)' }}>
                        {ticket.slaBreached && (
                          <span className="badge badge-danger" style={{ display: 'flex', alignItems: 'center', gap: 'var(--space-200)' }}>
                            <AlertOctagon size={11} /> BREACHED
                          </span>
                        )}
                        {!ticket.slaBreached && ticket.slaAtRisk && (
                          <span className="badge badge-warning" style={{ display: 'flex', alignItems: 'center', gap: 'var(--space-200)' }}>
                            <AlertTriangle size={11} /> AT RISK
                          </span>
                        )}
                        <span className={`badge badge-${ticket.priority?.toLowerCase() || 'p3'}`}>
                          {ticket.priority || 'P3'}
                        </span>
                      </div>
                    </div>
                    <div style={{ fontWeight: 600, fontSize: 'var(--fs-900)', marginBottom: 'var(--space-400)', color: 'var(--text-primary)', whiteSpace: 'nowrap', overflow: 'hidden', textOverflow: 'ellipsis' }}>
                      {ticket.title}
                    </div>
                    <div style={{ display: 'flex', justifyContent: 'space-between', alignItems: 'center', fontSize: 'var(--fs-750)', color: 'var(--text-muted)' }}>
                      <span className="badge badge-secondary">{ticket.status}</span>
                      <span>{ticket.requesterName}</span>
                    </div>
                  </button>
                );
              })}
            </div>
          )}
        </div>

        {/* Right Column: Ticket Workspace */}
        {selectedTicket && ticketDetail ? (
          <div className="scroll-pane" style={{ display: 'flex', flexDirection: 'column', gap: 'var(--space-1250)' }}>
            {/* Top Workspace Bar & Workflow Actions */}
            <div className="card" style={{ padding: 'var(--space-1500)' }}>
              <div style={{ display: 'flex', justifyContent: 'space-between', alignItems: 'flex-start', marginBottom: 'var(--space-1250)' }}>
                <div>
                  <div style={{ display: 'flex', alignItems: 'center', gap: 'var(--space-750)', marginBottom: 'var(--space-350)' }}>
                    <span style={{ fontSize: 'var(--fs-1350)', fontWeight: 800, color: 'var(--primary)' }}>
                      {ticketDetail.ticketNumber}
                    </span>
                    <span className="badge badge-info">{ticketDetail.submissionType}</span>
                    <span className={`badge badge-${ticketDetail.priority?.toLowerCase() || 'p3'}`}>{ticketDetail.priority}</span>
                    <span className="badge badge-secondary">{ticketDetail.status}</span>
                  </div>
                  <h2 style={{ fontSize: 'var(--fs-1300)', fontWeight: 700, margin: '0 0 var(--space-500) 0' }}>
                    {ticketDetail.title}
                  </h2>
                </div>

                {/* State Transition Action Bar */}
                <div style={{ display: 'flex', gap: 'var(--space-500)', flexWrap: 'wrap' }}>
                  {(ticketDetail.status === 'ASSIGNED' || ticketDetail.status === 'TRIAGED') && (
                    <button
                      onClick={() => handleTransition('IN_PROGRESS', 'Resolver accepted and initiated investigation')}
                      disabled={actionLoading}
                      className="btn btn-primary"
                      style={{ display: 'flex', alignItems: 'center', gap: 'var(--space-400)' }}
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
                        style={{ display: 'flex', alignItems: 'center', gap: 'var(--space-400)' }}
                      >
                        <Pause size={15} color="var(--warning-strong)" /> Wait for Requester (Pause SLA)
                      </button>
                      <button
                        onClick={() => setIsResolveModalOpen(true)}
                        disabled={actionLoading}
                        className="btn btn-primary"
                        style={{ display: 'flex', alignItems: 'center', gap: 'var(--space-400)' }}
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
                      style={{ display: 'flex', alignItems: 'center', gap: 'var(--space-400)' }}
                    >
                      <Play size={15} /> Resume Work (Unpause SLA)
                    </button>
                  )}
                </div>
              </div>

              {/* SLA & Deadlines Banner */}
              <div style={{
                background: ticketDetail.slaBreached 
                  ? 'var(--p1-bg)' 
                  : ticketDetail.slaAtRisk 
                    ? 'var(--p2-bg)' 
                    : 'var(--bg-primary)',
                border: `1px solid ${
                  ticketDetail.slaBreached 
                    ? 'var(--p1-border)' 
                    : ticketDetail.slaAtRisk 
                      ? 'var(--p2-border)' 
                      : 'var(--border-subtle)'
                }`,
                padding: 'var(--space-1000)',
                borderRadius: 'var(--radius-md)',
                display: 'grid',
                gridTemplateColumns: 'repeat(auto-fit, minmax(180px, 1fr))',
                gap: 'var(--space-1000)',
                fontSize: 'var(--fs-812)',
                marginBottom: 'var(--space-1000)'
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
                  <div style={{ fontWeight: 700, color: ticketDetail.slaBreached ? 'var(--p1-text)' : ticketDetail.slaAtRisk ? 'var(--p2-text)' : 'var(--primary)' }}>
                    {ticketDetail.slaBreached ? 'BREACHED' : ticketDetail.slaAtRisk ? 'AT RISK' : 'ON TRACK'}
                  </div>
                </div>
              </div>

              {/* Description */}
              <div style={{ background: 'var(--bg-primary)', border: '1px solid var(--border-subtle)', padding: 'var(--space-1000)', borderRadius: 'var(--radius-md)', marginBottom: 'var(--space-1000)' }}>
                <div style={{ fontSize: 'var(--fs-750)', color: 'var(--text-muted)', textTransform: 'uppercase', marginBottom: 'var(--space-350)' }}>Description</div>
                <div style={{ color: 'var(--text-primary)', fontSize: 'var(--fs-900)', lineHeight: 1.6 }}>{ticketDetail.description}</div>
              </div>

              {/* Requester & Metadata */}
              <div style={{ display: 'grid', gridTemplateColumns: 'repeat(auto-fit, minmax(200px, 1fr))', gap: 'var(--space-750)', fontSize: 'var(--fs-812)' }}>
                <div><span style={{ color: 'var(--text-muted)' }}>Requester: </span><b>{ticketDetail.requesterName}</b> ({ticketDetail.requesterEmpId})</div>
                <div><span style={{ color: 'var(--text-muted)' }}>Email: </span><b>{ticketDetail.requesterEmail}</b></div>
                <div><span style={{ color: 'var(--text-muted)' }}>Location: </span><b>{ticketDetail.requesterLocation}</b></div>
                <div><span style={{ color: 'var(--text-muted)' }}>Team: </span><b>{ticketDetail.assignedTeam || 'Unassigned'}</b></div>
              </div>

              {/* Attached Visual Evidence (F-5A1-02) */}
              <div style={{ marginTop: 'var(--space-1250)' }}>
                <TicketAttachmentsView
                  attachments={ticketDetail.attachments}
                  ticketNumber={ticketDetail.ticketNumber}
                />
              </div>
            </div>

            {/* Resolution Information if Resolved */}
            {ticketDetail.status === 'RESOLVED' && (
              <div className="card" style={{ padding: 'var(--space-1250)', background: 'var(--bg-accent)', border: '1px solid var(--success-border)' }}>
                <div style={{ display: 'flex', alignItems: 'center', gap: 'var(--space-500)', marginBottom: 'var(--space-500)', color: 'var(--primary)', fontWeight: 700 }}>
                  <CheckCircle2 size={18} /> Ticket Resolved
                </div>
                <div style={{ fontSize: 'var(--fs-875)', marginBottom: 'var(--space-500)', color: 'var(--text-primary)' }}>
                  <b>Summary:</b> {ticketDetail.resolutionSummary || 'Resolved by engineering'}
                </div>
                <div style={{ fontSize: 'var(--fs-812)', color: 'var(--text-secondary)' }}>
                  <b>Root Cause:</b> {ticketDetail.rootCauseCategory || 'CODE_DEFECT'} &bull; <b>Resolved At:</b> {ticketDetail.resolvedAt ? new Date(ticketDetail.resolvedAt).toLocaleString() : 'Just now'}
                </div>
              </div>
            )}

            {/* External Bug Trackers Integration */}
            <div className="card" style={{ padding: 'var(--space-1250)' }}>
              <div style={{ display: 'flex', justifyContent: 'space-between', alignItems: 'center', marginBottom: 'var(--space-1000)' }}>
                <div style={{ display: 'flex', alignItems: 'center', gap: 'var(--space-500)' }}>
                  <GitBranch size={18} color="var(--primary)" />
                  <span style={{ fontWeight: 700, fontSize: 'var(--fs-950)' }}>External Bug Trackers (1-Click Sync)</span>
                </div>
                <div style={{ display: 'flex', gap: 'var(--space-500)' }}>
                  <button
                    onClick={() => setIsJiraModalOpen(true)}
                    className="btn btn-secondary"
                    style={{ fontSize: 'var(--fs-812)', display: 'flex', alignItems: 'center', gap: 'var(--space-350)' }}
                  >
                    <ExternalLink size={13} /> Link Jira Bug
                  </button>
                  <button
                    onClick={() => setIsAdoModalOpen(true)}
                    className="btn btn-secondary"
                    style={{ fontSize: 'var(--fs-812)', display: 'flex', alignItems: 'center', gap: 'var(--space-350)' }}
                  >
                    <ExternalLink size={13} /> Link Azure DevOps
                  </button>
                </div>
              </div>
              <p style={{ fontSize: 'var(--fs-812)', color: 'var(--text-secondary)', margin: 0 }}>
                Directly spin up corresponding defect tracking items in enterprise project management backends with automatic bi-directional webhook status synchronisation.
              </p>
            </div>

            {/* Comments & Activity Log */}
            <div className="card" style={{ padding: 'var(--space-1500)' }}>
              <div style={{ display: 'flex', alignItems: 'center', gap: 'var(--space-500)', marginBottom: 'var(--space-1000)' }}>
                <MessageSquare size={18} color="var(--primary)" />
                <span style={{ fontWeight: 700, fontSize: 'var(--fs-950)' }}>Communication &amp; Engineering Activity</span>
              </div>

              {/* Existing comments */}
              <div style={{ display: 'flex', flexDirection: 'column', gap: 'var(--space-750)', marginBottom: 'var(--space-1500)', maxHeight: 250, overflowY: 'auto' }}>
                {ticketDetail.comments && ticketDetail.comments.length > 0 ? (
                  ticketDetail.comments.map(c => (
                    <div
                      key={c.id}
                      style={{
                        padding: 'var(--space-750) var(--space-1000)',
                        borderRadius: 'var(--radius-md)',
                        background: c.isInternal ? 'var(--warning-bg)' : 'var(--bg-primary)',
                        border: `1px solid ${c.isInternal ? 'var(--warning-border)' : 'var(--border-subtle)'}`
                      }}
                    >
                      <div style={{ display: 'flex', justifyContent: 'space-between', alignItems: 'center', marginBottom: 'var(--space-250)' }}>
                        <div style={{ display: 'flex', alignItems: 'center', gap: 'var(--space-400)', fontSize: 'var(--fs-812)', fontWeight: 600 }}>
                          <span>{c.authorName}</span>
                          {c.isInternal && (
                            <span style={{ fontSize: 'var(--fs-700)', color: 'var(--warning-strong)', display: 'flex', alignItems: 'center', gap: 'var(--space-200)' }}>
                              <Lock size={10} /> Internal Note
                            </span>
                          )}
                        </div>
                        <span style={{ fontSize: 'var(--fs-750)', color: 'var(--text-muted)' }}>
                          {new Date(c.createdAt).toLocaleTimeString([], { hour: '2-digit', minute: '2-digit' })}
                        </span>
                      </div>
                      <div style={{ fontSize: 'var(--fs-850)', color: 'var(--text-secondary)' }}>{c.commentText}</div>
                    </div>
                  ))
                ) : (
                  <div style={{ fontSize: 'var(--fs-812)', color: 'var(--text-muted)', textAlign: 'center', padding: 'var(--space-1000)' }}>
                    No comments or notes posted yet.
                  </div>
                )}
              </div>

              {/* Add comment box */}
              <form onSubmit={handleAddComment}>
                <div style={{ display: 'flex', flexDirection: 'column', gap: 'var(--space-500)' }}>
                  <textarea
                    className="input"
                    rows={2}
                    aria-label="Message to requester or engineering team"
                    placeholder="Write a message to requester or engineering team..."
                    value={commentText}
                    onChange={(e) => setCommentText(e.target.value)}
                    required
                  />
                  <div style={{ display: 'flex', justifyContent: 'space-between', alignItems: 'center' }}>
                    <label style={{ display: 'flex', alignItems: 'center', gap: 'var(--space-400)', fontSize: 'var(--fs-812)', cursor: 'pointer', color: 'var(--text-secondary)' }}>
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
                      style={{ fontSize: 'var(--fs-812)', display: 'flex', alignItems: 'center', gap: 'var(--space-350)' }}
                    >
                      <Send size={13} /> Send Note
                    </button>
                  </div>
                </div>
              </form>
            </div>

            {/* Lifecycle Transition History (F-12) */}
            <div style={{ marginTop: 'var(--space-250)' }}>
              <TicketHistoryView ticketId={ticketDetail.id} />
            </div>
          </div>
        ) : (
          <div className="card fill-pane" style={{ display: 'flex', flexDirection: 'column', alignItems: 'center', justifyContent: 'center', color: 'var(--text-muted)' }}>
            <FileText size={48} style={{ opacity: 0.3, marginBottom: 'var(--space-1000)' }} />
            <div style={{ fontSize: 'var(--fs-1100)', fontWeight: 600, color: 'var(--text-primary)' }}>Select an Assigned Ticket</div>
            <p style={{ fontSize: 'var(--fs-875)' }}>Click any ticket on the left to start work, pause SLA, or record a resolution.</p>
          </div>
        )}
      </div>

      {/* Resolution Modal */}
      {isResolveModalOpen && (
        <div className="modal-overlay">
          <div className="card" style={{ width: '100%', maxWidth: 520, padding: 'var(--space-1750)' }}>
            <h2 style={{ fontSize: 'var(--fs-1250)', fontWeight: 700, margin: '0 0 var(--space-500) 0', display: 'flex', alignItems: 'center', gap: 'var(--space-500)' }}>
              <CheckCircle2 size={20} color="var(--success)" />
              Resolve Ticket {selectedTicket?.ticketNumber}
            </h2>
            <p style={{ fontSize: 'var(--fs-812)', color: 'var(--text-secondary)', marginBottom: 'var(--space-1250)' }}>
              Finalize resolution details and classify the root cause for reporting and analytics.
            </p>

            <form onSubmit={handleResolveSubmit} style={{ display: 'flex', flexDirection: 'column', gap: 'var(--space-1000)' }}>
              <div>
                <label htmlFor="resolverconsole-field-1" className="form-label">Root Cause Category *</label>
                <select id="resolverconsole-field-1"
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
                <label htmlFor="resolverconsole-field-2" className="form-label">Resolution Summary *</label>
                <textarea id="resolverconsole-field-2"
                  className="input"
                  rows={4}
                  placeholder="Describe how the problem was remediated, patches deployed, or workarounds applied..."
                  value={resolutionSummary}
                  onChange={(e) => setResolutionSummary(e.target.value)}
                  required
                />
              </div>

              <div style={{ display: 'flex', justifyContent: 'flex-end', gap: 'var(--space-750)', marginTop: 'var(--space-500)' }}>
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
        <div className="modal-overlay">
          <div className="card" style={{ width: '100%', maxWidth: 480, padding: 'var(--space-1750)' }}>
            <h2 style={{ fontSize: 'var(--fs-1250)', fontWeight: 700, margin: '0 0 var(--space-500) 0', display: 'flex', alignItems: 'center', gap: 'var(--space-500)' }}>
              <ExternalLink size={20} color="var(--primary)" />
              Create Jira Defect
            </h2>
            <p style={{ fontSize: 'var(--fs-812)', color: 'var(--text-secondary)', marginBottom: 'var(--space-1250)' }}>
              Push issue details into corporate Jira repository.
            </p>

            <form onSubmit={handleCreateJira} style={{ display: 'flex', flexDirection: 'column', gap: 'var(--space-1000)' }}>
              <div className="two-col" style={{ gap: 'var(--space-1000)' }}>
                <div>
                  <label htmlFor="resolverconsole-field-3" className="form-label">Project Key *</label>
                  <input id="resolverconsole-field-3"
                    type="text"
                    className="input"
                    value={jiraProjectKey}
                    onChange={(e) => setJiraProjectKey(e.target.value)}
                    required
                  />
                </div>
                <div>
                  <label htmlFor="resolverconsole-field-4" className="form-label">Issue Type *</label>
                  <select id="resolverconsole-field-4"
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
                <label htmlFor="resolverconsole-field-5" className="form-label">Summary *</label>
                <input id="resolverconsole-field-5"
                  type="text"
                  className="input"
                  value={jiraSummary}
                  onChange={(e) => setJiraSummary(e.target.value)}
                  required
                />
              </div>

              <div style={{ display: 'flex', justifyContent: 'flex-end', gap: 'var(--space-750)', marginTop: 'var(--space-500)' }}>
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
        <div className="modal-overlay">
          <div className="card" style={{ width: '100%', maxWidth: 480, padding: 'var(--space-1750)' }}>
            <h2 style={{ fontSize: 'var(--fs-1250)', fontWeight: 700, margin: '0 0 var(--space-500) 0', display: 'flex', alignItems: 'center', gap: 'var(--space-500)' }}>
              <ExternalLink size={20} color="var(--primary)" />
              Create Azure DevOps Work Item
            </h2>
            <p style={{ fontSize: 'var(--fs-812)', color: 'var(--text-secondary)', marginBottom: 'var(--space-1250)' }}>
              Create tracking entity in Azure DevOps project board.
            </p>

            <form onSubmit={handleCreateAdo} style={{ display: 'flex', flexDirection: 'column', gap: 'var(--space-1000)' }}>
              <div className="two-col" style={{ gap: 'var(--space-1000)' }}>
                <div>
                  <label htmlFor="resolverconsole-field-6" className="form-label">Project *</label>
                  <input id="resolverconsole-field-6"
                    type="text"
                    className="input"
                    value={adoProject}
                    onChange={(e) => setAdoProject(e.target.value)}
                    required
                  />
                </div>
                <div>
                  <label htmlFor="resolverconsole-field-7" className="form-label">Work Item Type *</label>
                  <select id="resolverconsole-field-7"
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
                <label htmlFor="resolverconsole-field-8" className="form-label">Title *</label>
                <input id="resolverconsole-field-8"
                  type="text"
                  className="input"
                  value={adoTitle}
                  onChange={(e) => setAdoTitle(e.target.value)}
                  required
                />
              </div>

              <div style={{ display: 'flex', justifyContent: 'flex-end', gap: 'var(--space-750)', marginTop: 'var(--space-500)' }}>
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




