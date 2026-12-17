import React, { useState, useEffect, useCallback, useRef } from 'react';
import type { JiraConnectionStatus, TicketSummary, TicketDetail, TicketStatus } from '../../types';
import { api } from '../../services/api';
import { useAuth } from '../../hooks/useAuth';
import { TicketHistoryView } from '../../components/ticket/TicketHistoryView';
import { TicketAttachmentsView } from '../../components/ticket/TicketAttachmentsView';
import { ModalDialog } from '../../components/common/ModalDialog';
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
  UserCheck,
  X
} from 'lucide-react';

const ACTIVE_WORKLOAD_STATUSES = [
  'CLASSIFIED',
  'ASSIGNMENT_PENDING',
  'ASSIGNED',
  'IN_PROGRESS',
  'PENDING_REQUESTER',
  'REOPENED',
];

export const ResolverConsole: React.FC = () => {
  const { user } = useAuth();
  const [tickets, setTickets] = useState<TicketSummary[]>([]);
  const [selectedTicket, setSelectedTicket] = useState<TicketSummary | null>(null);
  const selectedTicketIdRef = useRef<number | null>(null);
  const [ticketDetail, setTicketDetail] = useState<TicketDetail | null>(null);
  const [historyRefreshTrigger, setHistoryRefreshTrigger] = useState(0);
  const [statusFilter, setStatusFilter] = useState<string>('ACTIVE');
  const [priorityFilter, setPriorityFilter] = useState<string>('');
  const [slaStateFilter, setSlaStateFilter] = useState<string>('');
  const [keywordFilter, setKeywordFilter] = useState<string>('');
  const [loading, setLoading] = useState(false);
  const [actionLoading, setActionLoading] = useState(false);
  const [notification, setNotification] = useState<{ type: 'success' | 'error'; message: string } | null>(null);

  // Duplicate / Reject modal state
  const [isDuplicateModalOpen, setIsDuplicateModalOpen] = useState(false);
  const [duplicateOfTicketNumber, setDuplicateOfTicketNumber] = useState('');
  const [duplicateReason, setDuplicateReason] = useState('');
  const [isRejectModalOpen, setIsRejectModalOpen] = useState(false);
  const [rejectReason, setRejectReason] = useState('');

  // Resolution Modal State
  const [isResolveModalOpen, setIsResolveModalOpen] = useState(false);
  const [resolutionSummary, setResolutionSummary] = useState('');
  const [rootCauseCategory, setRootCauseCategory] = useState('CODE_DEFECT');

  // Jira Modal State
  const [isJiraModalOpen, setIsJiraModalOpen] = useState(false);
  const [jiraMode, setJiraMode] = useState<'CREATE' | 'LINK'>('CREATE');
  const [jiraProjectKey, setJiraProjectKey] = useState('PROJ');
  const [jiraIssueType, setJiraIssueType] = useState('Bug');
  const [jiraSummary, setJiraSummary] = useState('');
  const [jiraExternalKey, setJiraExternalKey] = useState('');

  // Per-User Jira Connection State
  const [jiraConnection, setJiraConnection] = useState<JiraConnectionStatus | null>(null);
  const [jiraConnectionLoaded, setJiraConnectionLoaded] = useState(false);
  const [isLinkJiraAccountOpen, setIsLinkJiraAccountOpen] = useState(false);
  const [linkJiraSiteUrl, setLinkJiraSiteUrl] = useState('');
  const [linkJiraEmail, setLinkJiraEmail] = useState('');
  const [linkJiraToken, setLinkJiraToken] = useState('');
  const [linkJiraLoading, setLinkJiraLoading] = useState(false);
  const [linkJiraError, setLinkJiraError] = useState<string | null>(null);

  // Azure DevOps Modal State
  const [isAdoModalOpen, setIsAdoModalOpen] = useState(false);
  const [adoMode, setAdoMode] = useState<'CREATE' | 'LINK'>('CREATE');
  const [adoProject, setAdoProject] = useState('Operations');
  const [adoWorkItemType, setAdoWorkItemType] = useState('Bug');
  const [adoTitle, setAdoTitle] = useState('');
  const [adoExternalKey, setAdoExternalKey] = useState('');

  // Comment State
  const [commentText, setCommentText] = useState('');
  const [isInternalComment, setIsInternalComment] = useState(false);

  useEffect(() => {
    selectedTicketIdRef.current = selectedTicket?.id ?? null;
  }, [selectedTicket]);

  useEffect(() => {
    if (typeof api.getMyJiraConnection !== 'function') {
      return;
    }
    let active = true;
    api.getMyJiraConnection()
      .then((status) => {
        if (active) {
          setJiraConnection(status);
          setJiraConnectionLoaded(true);
        }
      })
      .catch(() => {
        if (active) setJiraConnectionLoaded(true);
      });
    return () => {
      active = false;
    };
  }, []);

  const handleLinkJiraAccountSubmit = async (e: React.FormEvent) => {
    e.preventDefault();
    setLinkJiraError(null);
    if (!linkJiraEmail.trim() || !linkJiraToken.trim()) {
      setLinkJiraError('Jira email and API token are required.');
      return;
    }
    setLinkJiraLoading(true);
    try {
      const updated = await api.connectMyJiraAccount({
        jiraSiteUrl: linkJiraSiteUrl.trim() || undefined,
        jiraEmail: linkJiraEmail.trim(),
        apiToken: linkJiraToken.trim(),
      });
      setJiraConnection(updated);
      setLinkJiraToken('');
      setIsLinkJiraAccountOpen(false);
      setNotification({ type: 'success', message: `Jira account linked (${updated.jiraEmail}).` });
    } catch (err: any) {
      setLinkJiraError(err?.message || 'Failed to verify Jira credentials');
    } finally {
      setLinkJiraLoading(false);
    }
  };

  const selectTicket = useCallback(async (ticket: TicketSummary) => {
    selectedTicketIdRef.current = ticket.id;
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
      const res = await api.getTickets({
        status: statusFilter !== 'ACTIVE' && statusFilter !== 'ALL' ? statusFilter : undefined,
        priority: priorityFilter || undefined,
        slaState: slaStateFilter || undefined,
        keyword: keywordFilter.trim() || undefined,
        size: 100,
      });
      let all = res.content || [];
      if (statusFilter === 'ACTIVE') {
        all = all.filter(t => ACTIVE_WORKLOAD_STATUSES.includes(t.status));
      }
      setTickets(all);
      if (all.length > 0 && (!selectedTicketIdRef.current || !all.some(t => t.id === selectedTicketIdRef.current))) {
        void selectTicket(all[0]);
      }
    } catch (err: any) {
      setNotification({ type: 'error', message: err.message || 'Failed to load assigned tickets' });
    } finally {
      setLoading(false);
    }
  }, [statusFilter, priorityFilter, slaStateFilter, keywordFilter, selectTicket]);

  useEffect(() => {
    let active = true;
    api.getTickets({
      status: statusFilter !== 'ACTIVE' && statusFilter !== 'ALL' ? statusFilter : undefined,
      priority: priorityFilter || undefined,
      slaState: slaStateFilter || undefined,
      keyword: keywordFilter.trim() || undefined,
      size: 100,
    }).then(res => {
      if (!active) return;
      let all = res.content || [];
      if (statusFilter === 'ACTIVE') {
        all = all.filter(t => ACTIVE_WORKLOAD_STATUSES.includes(t.status));
      }
      setTickets(all);
      if (all.length > 0 && (!selectedTicketIdRef.current || !all.some(t => t.id === selectedTicketIdRef.current))) {
        void selectTicket(all[0]);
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
  }, [statusFilter, priorityFilter, slaStateFilter, keywordFilter, selectTicket]);

  const isTicketAcceptable = (ticket: TicketSummary): boolean => {
    if (['ASSIGNMENT_PENDING', 'ASSIGNED', 'REOPENED'].includes(ticket.status)) {
      return true;
    }
    return ticket.status === 'IN_PROGRESS' && !ticket.assignedUserId && !ticket.assignedUserName;
  };

  const isOwnedByCurrentUser = (ticket: TicketSummary): boolean => {
    if (ticket.assignedUserId && user?.id) {
      return ticket.assignedUserId === user.id;
    }
    if (!ticket.assignedUserId && ticket.assignedUserName && user?.fullName) {
      return ticket.assignedUserName === user.fullName;
    }
    return false;
  };

  const handleAcceptTicket = async (ticket: TicketSummary) => {
    setActionLoading(true);
    try {
      const updated = await api.acceptTicket(ticket.id, ticket.version);
      setTicketDetail(updated);
      setSelectedTicket(updated);
      setHistoryRefreshTrigger(prev => prev + 1);
      setNotification({ type: 'success', message: `Ownership accepted for ${updated.ticketNumber}` });
      await loadTickets();
    } catch (err: any) {
      const status = err?.status ?? err?.response?.status;
      if (status === 409) {
        setNotification({
          type: 'error',
          message: err?.message || 'Ticket was modified or accepted by another user. Reloading latest state...',
        });
        await loadTickets();
        if (selectedTicket?.id === ticket.id) {
          void selectTicket(ticket);
        }
      } else {
        setNotification({ type: 'error', message: err?.message || 'Failed to accept ticket ownership' });
      }
    } finally {
      setActionLoading(false);
    }
  };

  const handleTransition = async (
    targetStatus: TicketStatus,
    reason?: string,
    resSummary?: string,
    rcCategory?: string,
    dupTarget?: string
  ) => {
    if (!selectedTicket) return;
    setActionLoading(true);
    try {
      const updated = await api.transitionTicket(
        selectedTicket.id,
        targetStatus,
        reason,
        resSummary,
        rcCategory,
        dupTarget,
        ticketDetail?.version
      );
      setTicketDetail(updated);
      setSelectedTicket(updated);
      setHistoryRefreshTrigger(prev => prev + 1);
      setNotification({ type: 'success', message: `Ticket moved to ${targetStatus} successfully!` });
      setIsResolveModalOpen(false);
      setIsDuplicateModalOpen(false);
      setIsRejectModalOpen(false);
      setResolutionSummary('');
      setDuplicateOfTicketNumber('');
      setDuplicateReason('');
      setRejectReason('');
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
    if (!selectedTicket) return;
    setActionLoading(true);
    try {
      const res = jiraMode === 'LINK'
        ? await api.linkJiraIssue(selectedTicket.id, jiraExternalKey.trim())
        : await api.createJiraIssue(selectedTicket.id, jiraProjectKey.trim(), jiraIssueType, jiraSummary.trim());
      setNotification({ type: 'success', message: `Jira Issue Linked: ${res.externalKey || 'Success'}` });
      setIsJiraModalOpen(false);
      setJiraExternalKey('');
      if (selectedTicket) selectTicket(selectedTicket);
    } catch (err: any) {
      const msg = err?.message || 'Failed to link Jira issue';
      if (msg.toLowerCase().includes('link your jira account') || err?.errorCode === 'JIRA_ACCOUNT_NOT_LINKED') {
        setNotification({ type: 'error', message: 'Link your Jira account in your profile before creating or syncing Jira issues.' });
      } else {
        setNotification({ type: 'error', message: msg });
      }
    } finally {
      setActionLoading(false);
    }
  };

  const handleCreateAdo = async (e: React.FormEvent) => {
    e.preventDefault();
    if (!selectedTicket) return;
    setActionLoading(true);
    try {
      const res = adoMode === 'LINK'
        ? await api.linkAdoWorkItem(selectedTicket.id, adoExternalKey.trim())
        : await api.createAdoWorkItem(selectedTicket.id, adoProject.trim(), adoWorkItemType, adoTitle.trim());
      setNotification({ type: 'success', message: `Azure DevOps Item Linked: ${res.externalKey || 'Success'}` });
      setIsAdoModalOpen(false);
      setAdoExternalKey('');
      if (selectedTicket) selectTicket(selectedTicket);
    } catch (err: any) {
      setNotification({ type: 'error', message: err.message || 'Failed to link ADO item' });
    } finally {
      setActionLoading(false);
    }
  };

  const handleSyncExternalStatus = async (systemType: string) => {
    if (!selectedTicket) return;
    setActionLoading(true);
    try {
      if (systemType === 'JIRA') {
        await api.syncJiraStatus(selectedTicket.id);
      } else {
        await api.syncAdoStatus(selectedTicket.id);
      }
      setNotification({ type: 'success', message: `${systemType} status synchronized!` });
      selectTicket(selectedTicket);
    } catch (err: any) {
      setNotification({ type: 'error', message: err.message || `Failed to sync ${systemType}` });
    } finally {
      setActionLoading(false);
    }
  };

  const handleOpenRejectModal = () => {
    setRejectReason('');
    setIsRejectModalOpen(true);
  };

  const handleRejectSubmit = async (e: React.FormEvent) => {
    e.preventDefault();
    if (!rejectReason.trim()) {
      setNotification({ type: 'error', message: 'Rejection justification reason is mandatory (FR-34)' });
      return;
    }
    await handleTransition('REJECTED', rejectReason.trim());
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
        <div
          className={`notice notice-${notification.type === 'success' ? 'success' : 'error'}`}
          role={notification.type === 'error' ? 'alert' : 'status'}
        >
          <span>{notification.message}</span>
          <button
            type="button"
            onClick={() => setNotification(null)}
            aria-label="Dismiss notification"
            className="icon-btn-hit"
            style={{ background: 'none', border: 'none', color: 'inherit', cursor: 'pointer' }}
          >
            <X size={18} aria-hidden="true" />
          </button>
        </div>
      )}

      {/* Header bar */}
      {jiraConnectionLoaded && !jiraConnection?.connected && (
        <div
          className="notice notice-warning"
          role="region"
          aria-label="Jira account setup"
          style={{ display: 'flex', justifyContent: 'space-between', alignItems: 'center', flexWrap: 'wrap', gap: 'var(--space-500)', marginBottom: 'var(--space-1000)' }}
        >
          <span>Link your Jira account to create or sync Jira issues.</span>
          <button
            type="button"
            className="btn btn-primary btn-sm"
            onClick={() => {
              setLinkJiraEmail(user?.email || '');
              setLinkJiraError(null);
              setIsLinkJiraAccountOpen(true);
            }}
          >
            Link Jira Account
          </button>
        </div>
      )}

      <div style={{ display: 'flex', justifyContent: 'space-between', alignItems: 'center', flexWrap: 'wrap', gap: 'var(--space-1000)', marginBottom: 'var(--space-1500)' }}>
        <div>
          <h1 style={{ fontSize: 'var(--fs-1750)', fontWeight: 700, margin: 0, display: 'flex', alignItems: 'center', gap: 'var(--space-750)', flexWrap: 'wrap' }}>
            <Wrench color="var(--primary)" size={26} />
            <span>Resolver Workstation &bull; Engineering Execution</span>
            {user?.department && (
              <span className="badge badge-info" style={{ fontSize: 'var(--fs-750)' }}>
                Dept: {user.department}
              </span>
            )}
          </h1>
          <p style={{ color: 'var(--text-secondary)', margin: 'var(--space-250) 0 0 0', fontSize: 'var(--fs-875)' }}>
            Manage assigned incidents, track SLA countdowns, pause/resume timelines, and link bugs to Jira &amp; Azure DevOps.
          </p>
        </div>
        <div style={{ display: 'flex', gap: 'var(--space-500)', flexWrap: 'wrap' }}>
          <input
            type="text"
            className="input"
            style={{ width: 180 }}
            aria-label="Search assigned tickets by keyword"
            placeholder="Keyword / ID..."
            value={keywordFilter}
            onChange={(e) => setKeywordFilter(e.target.value)}
          />
          <select
            aria-label="Filter tickets by priority"
            className="input"
            style={{ width: 'auto' }}
            value={priorityFilter}
            onChange={(e) => setPriorityFilter(e.target.value)}
          >
            <option value="">All Priorities</option>
            <option value="P1">P1</option>
            <option value="P2">P2</option>
            <option value="P3">P3</option>
            <option value="P4">P4</option>
          </select>
          <select
            aria-label="Filter tickets by SLA state"
            className="input"
            style={{ width: 'auto' }}
            value={slaStateFilter}
            onChange={(e) => setSlaStateFilter(e.target.value)}
          >
            <option value="">All SLA States</option>
            <option value="ON_TRACK">On Track</option>
            <option value="AT_RISK">At Risk</option>
            <option value="BREACHED">Breached</option>
          </select>
          <select
            aria-label="Filter tickets by status"
            className="input"
            style={{ width: 'auto' }}
            value={statusFilter}
            onChange={(e) => setStatusFilter(e.target.value)}
          >
            <option value="ACTIVE">Active Workload</option>
            <option value="ALL">All Statuses</option>
            <option value="ASSIGNMENT_PENDING">Assignment Pending</option>
            <option value="ASSIGNED">Assigned</option>
            <option value="IN_PROGRESS">In Progress</option>
            <option value="PENDING_REQUESTER">Pending Requester</option>
            <option value="REOPENED">Reopened</option>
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
                const ownedByYou = isOwnedByCurrentUser(ticket);
                const acceptable = isTicketAcceptable(ticket);
                return (
                  <div
                    key={ticket.id}
                    className={`list-item${isSelected ? " is-selected" : ""}`}
                    style={{ display: 'flex', flexDirection: 'column', gap: 'var(--space-450)' }}
                  >
                    <button
                      type="button"
                      onClick={() => selectTicket(ticket)}
                      aria-pressed={isSelected}
                      style={{
                        display: 'block',
                        width: '100%',
                        textAlign: 'left',
                        background: 'transparent',
                        border: 'none',
                        padding: 0,
                        cursor: 'pointer',
                        color: 'inherit',
                      }}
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
                      <div style={{ display: 'flex', justifyContent: 'space-between', alignItems: 'center', gap: 'var(--space-350)', flexWrap: 'wrap', fontSize: 'var(--fs-750)', color: 'var(--text-muted)' }}>
                        <div style={{ display: 'flex', alignItems: 'center', gap: 'var(--space-300)', flexWrap: 'wrap' }}>
                          <span className="badge badge-secondary">{ticket.status}</span>
                          <span className="badge badge-secondary">
                            {ticket.departmentName || ticket.assignedTeam || 'Unassigned'}
                          </span>
                          {ownedByYou ? (
                            <span className="badge badge-success">Owned by You</span>
                          ) : ticket.assignedUserName ? (
                            <span className="badge badge-info">Assigned: {ticket.assignedUserName}</span>
                          ) : (
                            <span className="badge badge-warning">Unassigned (Dept Queue)</span>
                          )}
                        </div>
                        <span>{ticket.requesterName}</span>
                      </div>
                    </button>
                    {acceptable && (
                      <div style={{ display: 'flex', justifyContent: 'flex-end' }}>
                        <button
                          type="button"
                          onClick={() => handleAcceptTicket(ticket)}
                          disabled={actionLoading}
                          className="btn btn-primary btn-sm"
                          style={{ display: 'inline-flex', alignItems: 'center', gap: 'var(--space-300)' }}
                        >
                          <UserCheck size={13} aria-hidden="true" /> Accept Ticket
                        </button>
                      </div>
                    )}
                  </div>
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
                  <div style={{ display: 'flex', alignItems: 'center', gap: 'var(--space-750)', flexWrap: 'wrap', marginBottom: 'var(--space-350)' }}>
                    <span style={{ fontSize: 'var(--fs-1350)', fontWeight: 800, color: 'var(--primary)' }}>
                      {ticketDetail.ticketNumber}
                    </span>
                    <span className="badge badge-info">{ticketDetail.submissionType}</span>
                    <span className={`badge badge-${ticketDetail.priority?.toLowerCase() || 'p3'}`}>{ticketDetail.priority}</span>
                    <span className="badge badge-secondary">{ticketDetail.status}</span>
                    {isOwnedByCurrentUser(ticketDetail) ? (
                      <span className="badge badge-success">Owned by You</span>
                    ) : ticketDetail.assignedUserName ? (
                      <span className="badge badge-info">Assigned: {ticketDetail.assignedUserName}</span>
                    ) : (
                      <span className="badge badge-warning">Unassigned (Dept Queue)</span>
                    )}
                  </div>
                  <h2 style={{ fontSize: 'var(--fs-1300)', fontWeight: 700, margin: '0 0 var(--space-500) 0' }}>
                    {ticketDetail.title}
                  </h2>
                </div>

                {/* State Transition Action Bar */}
                <div style={{ display: 'flex', gap: 'var(--space-500)', flexWrap: 'wrap' }}>
                  {isTicketAcceptable(ticketDetail) && (
                    <button
                      type="button"
                      onClick={() => handleAcceptTicket(ticketDetail)}
                      disabled={actionLoading}
                      className="btn btn-primary"
                      style={{ display: 'flex', alignItems: 'center', gap: 'var(--space-400)' }}
                    >
                      <UserCheck size={15} aria-hidden="true" /> Accept Ticket
                    </button>
                  )}

                  {ticketDetail.status === 'CLASSIFIED' && (
                    <button
                      type="button"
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

                  {(ticketDetail.status === 'ASSIGNED' || ticketDetail.status === 'IN_PROGRESS') && (
                    <>
                      <button
                        onClick={() => setIsDuplicateModalOpen(true)}
                        disabled={actionLoading}
                        className="btn btn-secondary"
                        style={{ fontSize: 'var(--fs-800)' }}
                      >
                        Mark Duplicate
                      </button>
                      <button
                        type="button"
                        onClick={handleOpenRejectModal}
                        disabled={actionLoading}
                        className="btn btn-secondary"
                        style={{ fontSize: 'var(--fs-800)' }}
                      >
                        Reject
                      </button>
                    </>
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
                <div><span style={{ color: 'var(--text-muted)' }}>Department / Team: </span><b>{ticketDetail.departmentName || ticketDetail.assignedTeam || 'Unassigned'}</b></div>
                {ticketDetail.requesterContactPhone && (
                  <div><span style={{ color: 'var(--text-muted)' }}>Phone: </span><b>{ticketDetail.requesterContactPhone}</b></div>
                )}
                {ticketDetail.firstRespondedAt && (
                  <div><span style={{ color: 'var(--text-muted)' }}>First Response: </span><b>{new Date(ticketDetail.firstRespondedAt).toLocaleString()}</b></div>
                )}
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
              {ticketDetail.integrationLinks && ticketDetail.integrationLinks.length > 0 && (
                <div style={{ display: 'flex', flexDirection: 'column', gap: 'var(--space-500)', marginTop: 'var(--space-1000)' }}>
                  {ticketDetail.integrationLinks.map(link => (
                    <div key={link.id} style={{
                      display: 'flex',
                      justifyContent: 'space-between',
                      alignItems: 'center',
                      padding: 'var(--space-600) var(--space-850)',
                      background: 'var(--bg-primary)',
                      borderRadius: 'var(--radius-sm)',
                      border: '1px solid var(--border-subtle)',
                      fontSize: 'var(--fs-812)'
                    }}>
                      <div>
                        <span className="badge badge-info" style={{ marginRight: 'var(--space-400)' }}>{link.systemType}</span>
                        <b>{link.externalKey}</b>
                        <span style={{ color: 'var(--text-muted)', marginLeft: 'var(--space-400)' }}>({link.syncStatus})</span>
                      </div>
                      <button
                        type="button"
                        onClick={() => handleSyncExternalStatus(link.systemType)}
                        disabled={actionLoading}
                        className="btn btn-secondary btn-sm"
                      >
                        <RefreshCw size={12} /> Sync Status
                      </button>
                    </div>
                  ))}
                </div>
              )}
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
              <TicketHistoryView ticketId={ticketDetail.id} refreshTrigger={historyRefreshTrigger} />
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

      {/* Reject Ticket Modal (FR-34) */}
      <ModalDialog
        isOpen={Boolean(isRejectModalOpen && selectedTicket)}
        onClose={() => setIsRejectModalOpen(false)}
        title={selectedTicket ? `Reject Ticket ${selectedTicket.ticketNumber}` : 'Reject Ticket'}
        maxWidth="480px"
      >
        {selectedTicket && (
          <form onSubmit={handleRejectSubmit} style={{ display: 'flex', flexDirection: 'column', gap: 'var(--space-1000)' }}>
            <div>
              <label htmlFor="resolverconsole-reject-reason" className="form-label">Mandatory Rejection Reason (FR-34) *</label>
              <textarea
                id="resolverconsole-reject-reason"
                className="input"
                rows={3}
                placeholder="Provide detailed justification for rejecting this ticket..."
                value={rejectReason}
                onChange={(e) => setRejectReason(e.target.value)}
                required
              />
            </div>
            <div style={{ display: 'flex', justifyContent: 'flex-end', gap: 'var(--space-750)', flexWrap: 'wrap' }}>
              <button type="button" onClick={() => setIsRejectModalOpen(false)} className="btn btn-secondary">
                Cancel
              </button>
              <button type="submit" disabled={actionLoading} className="btn btn-primary">
                Confirm Rejection
              </button>
            </div>
          </form>
        )}
      </ModalDialog>

      {/* Mark Duplicate Modal */}
      <ModalDialog
        isOpen={Boolean(isDuplicateModalOpen && selectedTicket)}
        onClose={() => setIsDuplicateModalOpen(false)}
        title={selectedTicket ? `Mark ${selectedTicket.ticketNumber} as Duplicate` : 'Mark as Duplicate'}
        maxWidth="480px"
      >
        {selectedTicket && (
          <form
            onSubmit={(e) => {
              e.preventDefault();
              if (!duplicateOfTicketNumber.trim() || !duplicateReason.trim()) return;
              handleTransition('DUPLICATE', duplicateReason.trim(), undefined, undefined, duplicateOfTicketNumber.trim());
            }}
            style={{ display: 'flex', flexDirection: 'column', gap: 'var(--space-1000)' }}
          >
            <div>
              <label htmlFor="resolverconsole-dup-target" className="form-label">Original Ticket Number *</label>
              <input
                id="resolverconsole-dup-target"
                type="text"
                className="input"
                placeholder="e.g. DOS-20261125-0001"
                value={duplicateOfTicketNumber}
                onChange={(e) => setDuplicateOfTicketNumber(e.target.value)}
                required
              />
            </div>
            <div>
              <label htmlFor="resolverconsole-dup-reason" className="form-label">Reason *</label>
              <textarea
                id="resolverconsole-dup-reason"
                className="input"
                rows={3}
                value={duplicateReason}
                onChange={(e) => setDuplicateReason(e.target.value)}
                required
              />
            </div>
            <div style={{ display: 'flex', justifyContent: 'flex-end', gap: 'var(--space-750)', flexWrap: 'wrap' }}>
              <button type="button" onClick={() => setIsDuplicateModalOpen(false)} className="btn btn-secondary">
                Cancel
              </button>
              <button type="submit" disabled={actionLoading} className="btn btn-primary">
                Confirm Duplicate
              </button>
            </div>
          </form>
        )}
      </ModalDialog>

      {/* Resolution Modal */}
      <ModalDialog
        isOpen={isResolveModalOpen}
        onClose={() => setIsResolveModalOpen(false)}
        title={`Resolve Ticket ${selectedTicket?.ticketNumber ?? ''}`}
        maxWidth="520px"
      >
        <div>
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

            <div style={{ display: 'flex', justifyContent: 'flex-end', gap: 'var(--space-750)', marginTop: 'var(--space-500)', flexWrap: 'wrap' }}>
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
      </ModalDialog>

      {/* Jira Modal */}
      <ModalDialog
        isOpen={isJiraModalOpen}
        onClose={() => setIsJiraModalOpen(false)}
        title={jiraMode === 'LINK' ? 'Link Existing Jira Issue' : 'Create Jira Defect'}
        maxWidth="480px"
      >
        <div>
          <p style={{ fontSize: 'var(--fs-812)', color: 'var(--text-secondary)', marginBottom: 'var(--space-1250)' }}>
            Push issue details into corporate Jira repository.
          </p>

          <form onSubmit={handleCreateJira} style={{ display: 'flex', flexDirection: 'column', gap: 'var(--space-1000)' }}>
            <div>
              <div style={{ display: 'flex', gap: 'var(--space-500)', marginBottom: 'var(--space-750)', flexWrap: 'wrap' }}>
                <button type="button" onClick={() => setJiraMode('CREATE')} className={`tab-btn${jiraMode === 'CREATE' ? ' is-active' : ''}`}>Create New</button>
                <button type="button" onClick={() => setJiraMode('LINK')} className={`tab-btn${jiraMode === 'LINK' ? ' is-active' : ''}`}>Link Existing Key</button>
              </div>
            </div>
            {jiraMode === 'LINK' ? (
              <div>
                <label htmlFor="resolverconsole-jira-link-key" className="form-label">Existing Jira Key *</label>
                <input id="resolverconsole-jira-link-key"
                  type="text"
                  className="input"
                  placeholder="e.g. PROJ-1024"
                  value={jiraExternalKey}
                  onChange={(e) => setJiraExternalKey(e.target.value)}
                  required
                />
              </div>
            ) : (
              <>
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
              </>
            )}

            <div style={{ display: 'flex', justifyContent: 'flex-end', gap: 'var(--space-750)', marginTop: 'var(--space-500)', flexWrap: 'wrap' }}>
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
                {jiraMode === 'LINK' ? 'Link Issue' : 'Create Jira Issue'}
              </button>
            </div>
          </form>
        </div>
      </ModalDialog>

      {/* Azure DevOps Modal */}
      <ModalDialog
        isOpen={isAdoModalOpen}
        onClose={() => setIsAdoModalOpen(false)}
        title={adoMode === 'LINK' ? 'Link Existing Azure DevOps Work Item' : 'Create Azure DevOps Work Item'}
        maxWidth="480px"
      >
        <div>
          <p style={{ fontSize: 'var(--fs-812)', color: 'var(--text-secondary)', marginBottom: 'var(--space-1250)' }}>
            Create tracking entity in Azure DevOps project board.
          </p>

          <form onSubmit={handleCreateAdo} style={{ display: 'flex', flexDirection: 'column', gap: 'var(--space-1000)' }}>
            <div>
              <div style={{ display: 'flex', gap: 'var(--space-500)', marginBottom: 'var(--space-750)', flexWrap: 'wrap' }}>
                <button type="button" onClick={() => setAdoMode('CREATE')} className={`tab-btn${adoMode === 'CREATE' ? ' is-active' : ''}`}>Create New</button>
                <button type="button" onClick={() => setAdoMode('LINK')} className={`tab-btn${adoMode === 'LINK' ? ' is-active' : ''}`}>Link Existing ID</button>
              </div>
            </div>
            {adoMode === 'LINK' ? (
              <div>
                <label htmlFor="resolverconsole-ado-link-key" className="form-label">Existing Work Item ID *</label>
                <input id="resolverconsole-ado-link-key"
                  type="text"
                  className="input"
                  placeholder="Enter numeric Work Item ID (e.g. 50042)"
                  value={adoExternalKey}
                  onChange={(e) => setAdoExternalKey(e.target.value)}
                  required
                />
                <p style={{ margin: 'var(--space-250) 0 0 0', fontSize: 'var(--fs-750)', color: 'var(--text-muted)' }}>
                  Enter a numeric Azure DevOps Work Item ID (e.g., 50042). Optional # or ADO- prefixes are stripped automatically.
                </p>
              </div>
            ) : (
              <>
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
              </>
            )}

            <div style={{ display: 'flex', justifyContent: 'flex-end', gap: 'var(--space-750)', marginTop: 'var(--space-500)', flexWrap: 'wrap' }}>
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
                {adoMode === 'LINK' ? 'Link Work Item' : 'Create Work Item'}
              </button>
            </div>
          </form>
        </div>
      </ModalDialog>

      {/* Link Personal Jira Account Modal */}
      <ModalDialog
        isOpen={isLinkJiraAccountOpen}
        onClose={() => {
          setIsLinkJiraAccountOpen(false);
          setLinkJiraError(null);
        }}
        title="Link Jira Cloud Account"
        maxWidth="460px"
      >
        <form onSubmit={handleLinkJiraAccountSubmit} style={{ display: 'flex', flexDirection: 'column', gap: 'var(--space-800)' }}>
          {linkJiraError && (
            <div className="notice notice-error" role="alert">
              <AlertTriangle size={16} aria-hidden="true" />
              <span>{linkJiraError}</span>
            </div>
          )}
          <div>
            <label htmlFor="resolver-jira-site-url" className="form-label">Jira Site URL (optional)</label>
            <input
              id="resolver-jira-site-url"
              type="url"
              className="input"
              placeholder="https://your-domain.atlassian.net"
              value={linkJiraSiteUrl}
              onChange={(e) => setLinkJiraSiteUrl(e.target.value)}
            />
          </div>
          <div>
            <label htmlFor="resolver-jira-email" className="form-label">Jira Email *</label>
            <input
              id="resolver-jira-email"
              type="email"
              className="input"
              value={linkJiraEmail}
              onChange={(e) => setLinkJiraEmail(e.target.value)}
              required
            />
          </div>
          <div>
            <label htmlFor="resolver-jira-token" className="form-label">Jira API Token *</label>
            <input
              id="resolver-jira-token"
              type="password"
              className="input"
              value={linkJiraToken}
              onChange={(e) => setLinkJiraToken(e.target.value)}
              required
            />
          </div>
          <div style={{ display: 'flex', justifyContent: 'flex-end', gap: 'var(--space-500)', flexWrap: 'wrap' }}>
            <button type="button" onClick={() => setIsLinkJiraAccountOpen(false)} className="btn btn-secondary">
              Cancel
            </button>
            <button type="submit" disabled={linkJiraLoading} className="btn btn-primary">
              {linkJiraLoading ? 'Verifying...' : 'Verify & Connect'}
            </button>
          </div>
        </form>
      </ModalDialog>
    </div>
  );
};




