import React, { useState, useEffect, useCallback, useRef } from 'react';
import type { TicketSummary, TicketDetail, TriageDetails, Department, TicketPriority, AssigneeOption } from '../../types';
import { api } from '../../services/api';
import { TicketHistoryView } from '../../components/ticket/TicketHistoryView';
import { TicketAttachmentsView } from '../../components/ticket/TicketAttachmentsView';
import { ModalDialog } from '../../components/common/ModalDialog';
import { 
  Sparkles, 
  CheckCircle2, 
  AlertTriangle, 
  ArrowRightLeft, 
  RefreshCw, 
  Tag, 
  Zap, 
  HelpCircle,
  X,
  FileText
} from 'lucide-react';

export const AgentConsole: React.FC = () => {
  const [queue, setQueue] = useState<TicketSummary[]>([]);
  const [selectedTicket, setSelectedTicket] = useState<TicketDetail | TicketSummary | null>(null);
  const selectedTicketIdRef = useRef<number | null>(null);
  const [triageDetails, setTriageDetails] = useState<TriageDetails | null>(null);
  const [departments, setDepartments] = useState<Department[]>([]);
  const [loading, setLoading] = useState(false);
  const [actionLoading, setActionLoading] = useState(false);
  const [notification, setNotification] = useState<{ type: 'success' | 'error'; message: string } | null>(null);

  // Override Modal state
  const [isOverrideModalOpen, setIsOverrideModalOpen] = useState(false);
  const [overrideDeptId, setOverrideDeptId] = useState<number | ''>('');
  const [overridePriority, setOverridePriority] = useState<TicketPriority>('P3');
  const [overrideCategory, setOverrideCategory] = useState('REQUEST');
  const [overrideAffectedService, setOverrideAffectedService] = useState('');
  const [overrideSubmissionType, setOverrideSubmissionType] = useState<'BUG' | 'REQUEST' | 'INCIDENT' | 'OTHER' | ''>('');
  const [overrideReason, setOverrideReason] = useState('');

  // Search / Filter state (FR-35)
  const [filterPriority, setFilterPriority] = useState('');
  const [filterSlaState, setFilterSlaState] = useState('');
  const [filterKeyword, setFilterKeyword] = useState('');

  // Reassignment Modal state
  const [isReassignModalOpen, setIsReassignModalOpen] = useState(false);
  const [reassignDeptId, setReassignDeptId] = useState<number | ''>('');
  const [reassignTeam, setReassignTeam] = useState('');
  const [reassignUsername, setReassignUsername] = useState('');
  const [reassignReason, setReassignReason] = useState('');
  const [assignableUsers, setAssignableUsers] = useState<AssigneeOption[]>([]);

  const [queueMode, setQueueMode] = useState<'MANUAL' | 'ALL'>('ALL');

  useEffect(() => {
    selectedTicketIdRef.current = selectedTicket?.id ?? null;
  }, [selectedTicket]);

  useEffect(() => {
    if (!isReassignModalOpen || typeof api.getAssignableUsers !== 'function') {
      return;
    }
    let active = true;
    const deptFilter = reassignDeptId ? Number(reassignDeptId) : undefined;
    api.getAssignableUsers(deptFilter)
      .then((users) => {
        if (active && Array.isArray(users)) {
          setAssignableUsers(users);
        }
      })
      .catch(() => {
        // Ignore suggestion fetch failure so manual username/email/ID entry still works
      });
    return () => {
      active = false;
    };
  }, [isReassignModalOpen, reassignDeptId]);

  const selectTicket = useCallback(async (ticket: TicketSummary) => {
    selectedTicketIdRef.current = ticket.id;
    setSelectedTicket(ticket);
    try {
      const [details, fullDetail] = await Promise.all([
        api.getTriageDetails(ticket.id).catch(() => null),
        api.getTicketDetail(ticket.id).catch(() => null),
      ]);
      if (fullDetail) {
        setSelectedTicket(fullDetail);
      }
      setTriageDetails(details);
      
      if (details) {
        setOverridePriority(details.recommendedPriority || 'P3');
        setOverrideCategory(details.recommendedCategory || details.category || 'REQUEST');
        setOverrideAffectedService(details.recommendedAffectedService || details.affectedService || '');
        setOverrideSubmissionType(details.recommendedType || ticket.submissionType);
        setOverrideDeptId(details.recommendedDepartmentId ?? '');
      } else {
        setOverridePriority(ticket.priority || 'P3');
        setOverrideCategory(ticket.category || 'REQUEST');
        setOverrideAffectedService(ticket.affectedService || '');
        setOverrideSubmissionType(ticket.submissionType);
        setOverrideDeptId('');
      }
    } catch (err: any) {
      console.error('Failed to load triage details', err);
    }
  }, []);

  const loadData = useCallback(async (mode: 'MANUAL' | 'ALL' = queueMode) => {
    setLoading(true);
    try {
      const queuePromise = mode === 'MANUAL'
        ? api.getManualTriageQueue(0, 50)
        : api.getTickets({
            priority: filterPriority || undefined,
            slaState: filterSlaState || undefined,
            keyword: filterKeyword.trim() || undefined,
            size: 50,
          });

      const [queueRes, deptRes] = await Promise.all([
        queuePromise,
        api.getTriageDepartments().catch(() => api.getDepartments().catch(() => [] as Department[])),
      ]);
      const list = queueRes.content || [];
      setQueue(list);
      setDepartments(deptRes || []);
      if (list.length > 0 && (!selectedTicketIdRef.current || !list.some(t => t.id === selectedTicketIdRef.current))) {
        void selectTicket(list[0]);
      }
    } catch (err: any) {
      setNotification({ type: 'error', message: err.message || 'Failed to load triage queue' });
    } finally {
      setLoading(false);
    }
  }, [queueMode, filterPriority, filterSlaState, filterKeyword, selectTicket]);

  useEffect(() => {
    let active = true;
    const queuePromise = queueMode === 'MANUAL'
      ? api.getManualTriageQueue(0, 50)
      : api.getTickets({
          priority: filterPriority || undefined,
          slaState: filterSlaState || undefined,
          keyword: filterKeyword.trim() || undefined,
          size: 50,
        });

    Promise.all([
      queuePromise,
      api.getTriageDepartments().catch(() => api.getDepartments().catch(() => [] as Department[])),
    ]).then(([queueRes, deptRes]) => {
      if (!active) return;
      const list = queueRes.content || [];
      setQueue(list);
      setDepartments(deptRes || []);
      if (list.length > 0 && (!selectedTicketIdRef.current || !list.some(t => t.id === selectedTicketIdRef.current))) {
        void selectTicket(list[0]);
      }
      setLoading(false);
    }).catch((err: any) => {
      if (!active) return;
      setNotification({ type: 'error', message: err.message || 'Failed to load triage queue' });
      setLoading(false);
    });

    return () => {
      active = false;
    };
  }, [queueMode, filterPriority, filterSlaState, filterKeyword, selectTicket]);

  const handleConfirmTriage = async () => {
    if (!selectedTicket) return;
    setActionLoading(true);
    try {
      await api.confirmTriage(selectedTicket.id);
      setNotification({ type: 'success', message: `Ticket ${selectedTicket.ticketNumber} AI Triage confirmed!` });
      await loadData();
      setSelectedTicket(null);
      setTriageDetails(null);
    } catch (err: any) {
      setNotification({ type: 'error', message: err.message || 'Confirmation failed' });
    } finally {
      setActionLoading(false);
    }
  };

  const handleOverrideTriage = async (e: React.FormEvent) => {
    e.preventDefault();
    if (!selectedTicket || !overrideDeptId || !overrideReason.trim()) {
      setNotification({ type: 'error', message: 'Department and Override Reason are required' });
      return;
    }
    setActionLoading(true);
    try {
      await api.overrideTriage(
        selectedTicket.id,
        Number(overrideDeptId),
        overridePriority,
        overrideCategory,
        overrideReason,
        overrideAffectedService.trim() || undefined,
        overrideSubmissionType || undefined
      );
      setNotification({ type: 'success', message: `Ticket ${selectedTicket.ticketNumber} overridden & routed!` });
      setIsOverrideModalOpen(false);
      setOverrideReason('');
      await loadData();
      setSelectedTicket(null);
      setTriageDetails(null);
    } catch (err: any) {
      setNotification({ type: 'error', message: err.message || 'Override failed' });
    } finally {
      setActionLoading(false);
    }
  };

  const handleReassign = async (e: React.FormEvent) => {
    e.preventDefault();
    if (!selectedTicket || !reassignReason.trim()) {
      setNotification({ type: 'error', message: 'Reassignment reason is mandatory' });
      return;
    }
    setActionLoading(true);
    try {
      await api.reassignTicket(
        selectedTicket.id,
        reassignDeptId ? Number(reassignDeptId) : undefined,
        reassignUsername.trim() || undefined,
        reassignTeam.trim() || undefined,
        reassignReason
      );
      setNotification({ type: 'success', message: `Ticket ${selectedTicket.ticketNumber} successfully reassigned!` });
      setIsReassignModalOpen(false);
      setReassignDeptId('');
      setReassignTeam('');
      setReassignUsername('');
      setReassignReason('');
      await loadData();
      if (selectedTicket) {
        selectTicket(selectedTicket);
      }
    } catch (err: any) {
      setNotification({ type: 'error', message: err.message || 'Reassignment failed' });
    } finally {
      setActionLoading(false);
    }
  };

  const getConfidenceColor = (score: number) => {
    if (score >= 0.85) return 'var(--success-strong)';
    if (score >= 0.70) return 'var(--warning-strong)';
    return 'var(--danger-strong)';
  };

  const parseArrayField = (field?: string | string[]): string[] => {
    if (!field) return [];
    if (Array.isArray(field)) return field;
    try {
      const parsed = JSON.parse(field);
      return Array.isArray(parsed) ? parsed : [String(parsed)];
    } catch {
      return [field];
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
      <div style={{ display: 'flex', justifyContent: 'space-between', alignItems: 'center', flexWrap: 'wrap', gap: 'var(--space-1000)', marginBottom: 'var(--space-1500)' }}>
        <div>
          <h1 style={{ fontSize: 'var(--fs-1750)', fontWeight: 700, margin: 0, display: 'flex', alignItems: 'center', gap: 'var(--space-750)' }}>
            <Sparkles color="var(--primary)" size={26} />
            Support Agent &bull; AI Triage &amp; Review Console
          </h1>
          <p style={{ color: 'var(--text-secondary)', margin: 'var(--space-250) 0 0 0', fontSize: 'var(--fs-875)' }}>
            Inspect AI recommendations, adjust confidence-flagged tickets, and route to optimal resolver teams.
          </p>
        </div>
        <button
          onClick={() => loadData(queueMode)}
          disabled={loading}
          className="btn btn-secondary"
          style={{ display: 'flex', alignItems: 'center', gap: 'var(--space-500)' }}
        >
          <RefreshCw size={16} className={loading ? 'spin' : ''} />
          Refresh Queue ({queue.length})
        </button>
      </div>

      {/* Main split grid */}
      <div className="split-grid">
        {/* Left Column: Triage Queue */}
        <div className="card scroll-pane" style={{ padding: 'var(--space-1250)' }}>
          <div style={{ display: 'flex', justifyContent: 'space-between', alignItems: 'center', marginBottom: 'var(--space-1000)', paddingBottom: 'var(--space-750)', borderBottom: '1px solid var(--border-subtle)' }}>
            <div style={{ display: 'flex', gap: 'var(--space-350)' }}>
              <button
                type="button"
                onClick={() => setQueueMode('ALL')}
                aria-pressed={queueMode === 'ALL'}
                className={`tab-btn${queueMode === 'ALL' ? ' is-active' : ''}`}
              >
                All Pipeline
              </button>
              <button
                type="button"
                onClick={() => setQueueMode('MANUAL')}
                aria-pressed={queueMode === 'MANUAL'}
                className={`tab-btn${queueMode === 'MANUAL' ? ' is-active' : ''}`}
              >
                Manual Review
              </button>
            </div>
            <span className="badge badge-info">{queue.length}</span>
          </div>

          {queueMode === 'ALL' && (
            <div style={{ display: 'flex', flexDirection: 'column', gap: 'var(--space-500)', marginBottom: 'var(--space-1000)' }}>
              <input
                type="text"
                className="input"
                aria-label="Filter pipeline tickets by keyword"
                placeholder="Search ID, title, or keyword..."
                value={filterKeyword}
                onChange={(e) => setFilterKeyword(e.target.value)}
              />
              <div className="two-col" style={{ gap: 'var(--space-500)' }}>
                <select
                  aria-label="Filter by priority"
                  className="input"
                  value={filterPriority}
                  onChange={(e) => setFilterPriority(e.target.value)}
                >
                  <option value="">All Priorities</option>
                  <option value="P1">P1</option>
                  <option value="P2">P2</option>
                  <option value="P3">P3</option>
                  <option value="P4">P4</option>
                </select>
                <select
                  aria-label="Filter by SLA state"
                  className="input"
                  value={filterSlaState}
                  onChange={(e) => setFilterSlaState(e.target.value)}
                >
                  <option value="">All SLA States</option>
                  <option value="ON_TRACK">On Track</option>
                  <option value="AT_RISK">At Risk</option>
                  <option value="BREACHED">Breached</option>
                </select>
              </div>
            </div>
          )}

          {loading && queue.length === 0 ? (
            <div style={{ textAlign: 'center', padding: 'var(--space-3000) var(--space-1000)', color: 'var(--text-muted)' }}>
              <RefreshCw size={24} className="spin" style={{ marginBottom: 'var(--space-750)' }} />
              <div>Fetching pending tickets...</div>
            </div>
          ) : queue.length === 0 ? (
            <div style={{ textAlign: 'center', padding: 'var(--space-3000) var(--space-1000)', color: 'var(--text-muted)' }}>
              <CheckCircle2 size={36} color="var(--success)" style={{ marginBottom: 'var(--space-750)', opacity: 0.8 }} />
              <div style={{ fontWeight: 600, color: 'var(--text-primary)' }}>Queue is Clear!</div>
              <p style={{ fontSize: 'var(--fs-812)' }}>All tickets have been auto-triaged above the confidence threshold.</p>
            </div>
          ) : (
            <div style={{ display: 'flex', flexDirection: 'column', gap: 'var(--space-750)' }}>
              {queue.map(ticket => {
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
                      <span className={`badge badge-${ticket.priority?.toLowerCase() || 'p3'}`}>
                        {ticket.priority || 'UNSET'}
                      </span>
                    </div>
                    <div style={{ fontWeight: 600, fontSize: 'var(--fs-900)', marginBottom: 'var(--space-400)', color: 'var(--text-primary)', whiteSpace: 'nowrap', overflow: 'hidden', textOverflow: 'ellipsis' }}>
                      {ticket.title}
                    </div>
                    <div style={{ display: 'flex', justifyContent: 'space-between', alignItems: 'center', gap: 'var(--space-350)', flexWrap: 'wrap', fontSize: 'var(--fs-750)', color: 'var(--text-muted)' }}>
                      <div style={{ display: 'flex', alignItems: 'center', gap: 'var(--space-300)', flexWrap: 'wrap' }}>
                        <span className="badge badge-secondary">
                          {ticket.departmentName || ticket.assignedTeam || 'Unassigned'}
                        </span>
                        <span>{ticket.requesterName}</span>
                      </div>
                      <span>{new Date(ticket.createdAt).toLocaleTimeString([], { hour: '2-digit', minute: '2-digit' })}</span>
                    </div>
                  </button>
                );
              })}
            </div>
          )}
        </div>

        {/* Right Column: Selected Ticket Triage Assessment */}
        {selectedTicket ? (
          <div className="scroll-pane" style={{ display: 'flex', flexDirection: 'column', gap: 'var(--space-1250)' }}>
            {/* Top Ticket Overview Card */}
            <div className="card" style={{ padding: 'var(--space-1500)' }}>
              <div style={{ display: 'flex', justifyContent: 'space-between', alignItems: 'flex-start', marginBottom: 'var(--space-1000)' }}>
                <div>
                  <div style={{ display: 'flex', alignItems: 'center', gap: 'var(--space-750)', marginBottom: 'var(--space-350)' }}>
                    <span style={{ fontSize: 'var(--fs-1250)', fontWeight: 700, color: 'var(--primary)' }}>
                      {selectedTicket.ticketNumber}
                    </span>
                    <span className="badge badge-info">{selectedTicket.submissionType}</span>
                    <span className="badge badge-warning">{selectedTicket.status}</span>
                  </div>
                  <h2 style={{ fontSize: 'var(--fs-1250)', fontWeight: 600, margin: '0 0 var(--space-500) 0' }}>
                    {selectedTicket.title}
                  </h2>
                </div>
                
                {/* Actions */}
                <div style={{ display: 'flex', gap: 'var(--space-500)' }}>
                  <button
                    onClick={() => setIsReassignModalOpen(true)}
                    className="btn btn-secondary"
                    style={{ fontSize: 'var(--fs-812)', display: 'flex', alignItems: 'center', gap: 'var(--space-350)' }}
                  >
                    <ArrowRightLeft size={14} /> Reassign
                  </button>
                  <button
                    onClick={() => setIsOverrideModalOpen(true)}
                    className="btn btn-secondary"
                    style={{ fontSize: 'var(--fs-812)', display: 'flex', alignItems: 'center', gap: 'var(--space-350)' }}
                  >
                    <AlertTriangle size={14} color="var(--warning-strong)" /> Human Override
                  </button>
                  <button
                    onClick={handleConfirmTriage}
                    disabled={actionLoading || !triageDetails || !['MANUAL_TRIAGE', 'CLASSIFIED'].includes(selectedTicket.status)}
                    className="btn btn-primary"
                    style={{ fontSize: 'var(--fs-812)', display: 'flex', alignItems: 'center', gap: 'var(--space-350)' }}
                  >
                    <CheckCircle2 size={14} /> Confirm Recommendation
                  </button>
                </div>
              </div>

              <p style={{ color: 'var(--text-primary)', fontSize: 'var(--fs-900)', lineHeight: 1.6, background: 'var(--bg-primary)', padding: 'var(--space-1000)', borderRadius: 'var(--radius-md)', border: '1px solid var(--border-subtle)' }}>
                {selectedTicket.description}
              </p>

              <div style={{ display: 'grid', gridTemplateColumns: 'repeat(auto-fit, minmax(200px, 1fr))', gap: 'var(--space-1000)', marginTop: 'var(--space-1000)', fontSize: 'var(--fs-812)' }}>
                <div>
                  <span style={{ color: 'var(--text-muted)' }}>Requester: </span>
                  <span style={{ fontWeight: 600 }}>{selectedTicket.requesterName}</span>
                </div>
                <div>
                  <span style={{ color: 'var(--text-muted)' }}>Requester Dept: </span>
                  <span style={{ fontWeight: 600 }}>{selectedTicket.requesterDepartment || 'Unspecified'}</span>
                </div>
                <div>
                  <span style={{ color: 'var(--text-muted)' }}>Assigned Dept: </span>
                  <span style={{ fontWeight: 600 }}>{selectedTicket.departmentName || selectedTicket.assignedTeam || 'Unassigned'}</span>
                </div>
                <div>
                  <span style={{ color: 'var(--text-muted)' }}>Assigned Resolver: </span>
                  <span style={{ fontWeight: 600 }}>{selectedTicket.assignedUserName || 'Unassigned'}</span>
                </div>
                <div>
                  <span style={{ color: 'var(--text-muted)' }}>Service: </span>
                  <span style={{ fontWeight: 600 }}>{selectedTicket.affectedService || 'Unspecified'}</span>
                </div>
                <div>
                  <span style={{ color: 'var(--text-muted)' }}>Created At: </span>
                  <span style={{ fontWeight: 600 }}>{new Date(selectedTicket.createdAt).toLocaleString()}</span>
                </div>
              </div>

              {/* Attached Visual Evidence (F-5A1-02) */}
              <div style={{ marginTop: 'var(--space-1250)' }}>
                <TicketAttachmentsView
                  attachments={(selectedTicket as TicketDetail).attachments}
                  ticketNumber={selectedTicket.ticketNumber}
                />
              </div>
            </div>

            {/* AI Recommendation Deep-Dive */}
            {triageDetails ? (
              <div className="card" style={{ padding: 'var(--space-1500)', border: '1px solid var(--border-subtle)', background: 'var(--bg-card)' }}>
                <div style={{ display: 'flex', justifyContent: 'space-between', alignItems: 'center', marginBottom: 'var(--space-1250)' }}>
                  <div style={{ display: 'flex', alignItems: 'center', gap: 'var(--space-500)' }}>
                    <Sparkles size={20} color="var(--primary)" />
                    <span style={{ fontWeight: 700, fontSize: 'var(--fs-1000)' }}>AI Triage Recommendation Breakdown</span>
                  </div>
                  <div style={{ display: 'flex', alignItems: 'center', gap: 'var(--space-750)' }}>
                    <span style={{ fontSize: 'var(--fs-812)', color: 'var(--text-muted)' }}>Confidence Score:</span>
                    <div style={{
                      display: 'flex',
                      alignItems: 'center',
                      gap: 'var(--space-400)',
                      fontWeight: 800,
                      fontSize: 'var(--fs-1000)',
                      color: getConfidenceColor(triageDetails.confidenceScore)
                    }}>
                      {Math.round(triageDetails.confidenceScore * 100)}%
                    </div>
                  </div>
                </div>

                {/* Progress bar */}
                <div style={{ width: '100%', height: 6, background: 'var(--border-subtle)', borderRadius: 'var(--radius-sm)', overflow: 'hidden', marginBottom: 'var(--space-1500)' }}>
                  <div style={{
                    width: `${Math.round(triageDetails.confidenceScore * 100)}%`,
                    height: '100%',
                    background: getConfidenceColor(triageDetails.confidenceScore),
                    transition: 'var(--transition)'
                  }} />
                </div>

                <div className="two-col" style={{ gap: 'var(--space-1250)', marginBottom: 'var(--space-1250)' }}>
                  <div style={{ padding: 'var(--space-1000)', background: 'var(--bg-primary)', borderRadius: 'var(--radius-md)', border: '1px solid var(--border-subtle)' }}>
                    <div style={{ fontSize: 'var(--fs-750)', color: 'var(--text-muted)', marginBottom: 'var(--space-250)' }}>RECOMMENDED RESOLVER DEPARTMENT</div>
                    <div style={{ fontSize: 'var(--fs-1100)', fontWeight: 700, color: 'var(--text-primary)' }}>
                      {triageDetails.recommendedDepartmentName || triageDetails.recommendedDepartment || 'Unassigned'}
                    </div>
                  </div>
                  <div style={{ padding: 'var(--space-1000)', background: 'var(--bg-primary)', borderRadius: 'var(--radius-md)', border: '1px solid var(--border-subtle)' }}>
                    <div style={{ fontSize: 'var(--fs-750)', color: 'var(--text-muted)', marginBottom: 'var(--space-250)' }}>RECOMMENDED PRIORITY</div>
                    <div style={{ display: 'flex', alignItems: 'center', gap: 'var(--space-500)' }}>
                      <span className={`badge badge-${(triageDetails.recommendedPriority || 'P3').toLowerCase()}`} style={{ fontSize: 'var(--fs-900)', padding: 'var(--space-350) var(--space-750)' }}>
                        {triageDetails.recommendedPriority || 'P3'}
                      </span>
                    </div>
                  </div>
                </div>

                {/* AI Rationale */}
                <div style={{ marginBottom: 'var(--space-1250)' }}>
                  <div style={{ fontSize: 'var(--fs-812)', fontWeight: 600, color: 'var(--text-secondary)', marginBottom: 'var(--space-400)', display: 'flex', alignItems: 'center', gap: 'var(--space-400)' }}>
                    <FileText size={15} /> AI Decision Rationale
                  </div>
                  <div style={{ fontSize: 'var(--fs-875)', color: 'var(--text-primary)', background: 'var(--bg-primary)', padding: 'var(--space-875)', borderRadius: 'var(--radius-md)', border: '1px solid var(--border-subtle)', borderLeft: '3px solid var(--primary)' }}>
                    {triageDetails.rationale || 'Assessed based on ticket context, keywords, and affected systems.'}
                  </div>
                </div>

                {/* Extracted Symptoms & Urgency Indicators */}
                <div className="two-col" style={{ gap: 'var(--space-1000)' }}>
                  <div>
                    <div style={{ fontSize: 'var(--fs-812)', fontWeight: 600, color: 'var(--text-secondary)', marginBottom: 'var(--space-400)', display: 'flex', alignItems: 'center', gap: 'var(--space-400)' }}>
                      <Tag size={14} /> Extracted Symptoms
                    </div>
                    <div style={{ display: 'flex', flexWrap: 'wrap', gap: 'var(--space-350)' }}>
                      {(() => {
                        const symptoms = parseArrayField(triageDetails.extractedSymptoms);
                        return symptoms.length > 0 ? (
                          symptoms.map((sym, i) => (
                            <span key={i} style={{ background: 'var(--success-bg)', color: 'var(--success-text)', border: '1px solid var(--success-border)', fontSize: 'var(--fs-750)', padding: 'var(--space-200) var(--space-500)', borderRadius: 'var(--radius-sm)' }}>
                              {sym}
                            </span>
                          ))
                        ) : (
                          <span style={{ fontSize: 'var(--fs-750)', color: 'var(--text-muted)' }}>None extracted</span>
                        );
                      })()}
                    </div>
                  </div>

                  <div>
                    <div style={{ fontSize: 'var(--fs-812)', fontWeight: 600, color: 'var(--text-secondary)', marginBottom: 'var(--space-400)', display: 'flex', alignItems: 'center', gap: 'var(--space-400)' }}>
                      <Zap size={14} color="var(--warning-strong)" /> Urgency Indicators
                    </div>
                    <div style={{ display: 'flex', flexWrap: 'wrap', gap: 'var(--space-350)' }}>
                      {(() => {
                        const urgencies = parseArrayField(triageDetails.urgencyIndicators);
                        return urgencies.length > 0 ? (
                          urgencies.map((urg, i) => (
                            <span key={i} style={{ background: 'var(--warning-bg)', color: 'var(--warning-text)', border: '1px solid var(--warning-border)', fontSize: 'var(--fs-750)', padding: 'var(--space-200) var(--space-500)', borderRadius: 'var(--radius-sm)' }}>
                              {urg}
                            </span>
                          ))
                        ) : (
                          <span style={{ fontSize: 'var(--fs-750)', color: 'var(--text-muted)' }}>Normal urgency</span>
                        );
                      })()}
                    </div>
                  </div>
                </div>

                {/* Override History if any */}
                {triageDetails.overrides && triageDetails.overrides.length > 0 && (
                  <div style={{ marginTop: 'var(--space-1500)', paddingTop: 'var(--space-1000)', borderTop: '1px solid var(--border-subtle)' }}>
                    <div style={{ fontSize: 'var(--fs-812)', fontWeight: 600, color: 'var(--text-secondary)', marginBottom: 'var(--space-500)' }}>
                      Past Human Overrides ({triageDetails.overrides.length})
                    </div>
                    <div style={{ display: 'flex', flexDirection: 'column', gap: 'var(--space-500)' }}>
                      {triageDetails.overrides.map((ovr, i) => (
                        <div key={ovr.id || i} style={{ fontSize: 'var(--fs-812)', padding: 'var(--space-600) var(--space-800)', background: 'var(--bg-primary)', borderRadius: 'var(--radius-sm)', border: '1px solid var(--border-subtle)', borderLeft: '3px solid var(--warning-strong)' }}>
                          <span style={{ fontWeight: 600 }}>{ovr.overriddenByName}</span> changed <b>{ovr.fieldName || 'attribute'}</b> to <b>{ovr.newValue || ovr.newDepartmentName || 'updated value'}</b>.
                          <div style={{ color: 'var(--text-muted)', marginTop: 'var(--space-200)' }}>Reason: "{ovr.overrideReason}"</div>
                        </div>
                      ))}
                    </div>
                  </div>
                )}
              </div>
            ) : (
              <div className="card" style={{ padding: 'var(--space-2000)', textAlign: 'center', color: 'var(--text-muted)' }}>
                <HelpCircle size={32} style={{ marginBottom: 'var(--space-500)', opacity: 0.5 }} />
                <div>No automated AI triage profile recorded for this ticket.</div>
                <p style={{ fontSize: 'var(--fs-812)' }}>Use Human Override to assign department and priority manually.</p>
              </div>
            )}

            {/* Lifecycle Transition History (F-12) */}
            <div style={{ marginTop: 'var(--space-1250)' }}>
              <TicketHistoryView ticketId={selectedTicket.id} />
            </div>
          </div>
        ) : (
          <div className="card fill-pane" style={{ display: 'flex', flexDirection: 'column', alignItems: 'center', justifyContent: 'center', color: 'var(--text-muted)' }}>
            <FileText size={48} style={{ opacity: 0.3, marginBottom: 'var(--space-1000)' }} />
            <div style={{ fontSize: 'var(--fs-1100)', fontWeight: 600, color: 'var(--text-primary)' }}>Select a Ticket from Queue</div>
            <p style={{ fontSize: 'var(--fs-875)' }}>Click any ticket on the left panel to inspect the AI triage recommendation.</p>
          </div>
        )}
      </div>

      {/* Human Override Modal */}
      <ModalDialog
        isOpen={Boolean(isOverrideModalOpen && selectedTicket)}
        onClose={() => setIsOverrideModalOpen(false)}
        title={selectedTicket ? `Human Override for ${selectedTicket.ticketNumber}` : 'Human Override'}
        maxWidth="520px"
      >
        {selectedTicket && (
          <div>
            <p style={{ fontSize: 'var(--fs-812)', color: 'var(--text-secondary)', marginBottom: 'var(--space-1250)' }}>
              Override AI decisions with audit logging. A detailed justification is required.
            </p>

            <form onSubmit={handleOverrideTriage} style={{ display: 'flex', flexDirection: 'column', gap: 'var(--space-1000)' }}>
              <div>
                <label htmlFor="agentconsole-field-1" className="form-label">Target Resolver Department *</label>
                <select id="agentconsole-field-1"
                  className="input"
                  value={overrideDeptId}
                  onChange={(e) => setOverrideDeptId(Number(e.target.value))}
                  required
                >
                  <option value="">Select Resolver Department...</option>
                  {departments.map(d => (
                    <option key={d.id} value={d.id}>
                      {d.name} ({d.code})
                    </option>
                  ))}
                </select>
              </div>

              <div className="two-col" style={{ gap: 'var(--space-1000)' }}>
                <div>
                  <label htmlFor="agentconsole-field-2" className="form-label">Priority *</label>
                  <select id="agentconsole-field-2"
                    className="input"
                    value={overridePriority}
                    onChange={(e) => setOverridePriority(e.target.value as TicketPriority)}
                    required
                  >
                    <option value="P1">P1 - Critical</option>
                    <option value="P2">P2 - High</option>
                    <option value="P3">P3 - Medium</option>
                    <option value="P4">P4 - Low</option>
                  </select>
                </div>
                <div>
                  <label htmlFor="agentconsole-field-3" className="form-label">Category</label>
                  <input id="agentconsole-field-3"
                    type="text"
                    className="input"
                    value={overrideCategory}
                    onChange={(e) => setOverrideCategory(e.target.value)}
                    required
                  />
                </div>
              </div>

              <div className="two-col" style={{ gap: 'var(--space-1000)' }}>
                <div>
                  <label htmlFor="agentconsole-field-3b" className="form-label">Affected Service</label>
                  <input id="agentconsole-field-3b"
                    type="text"
                    className="input"
                    value={overrideAffectedService}
                    onChange={(e) => setOverrideAffectedService(e.target.value)}
                    placeholder="e.g. Kubernetes Cluster"
                  />
                </div>
                <div>
                  <label htmlFor="agentconsole-field-3c" className="form-label">Submission Type</label>
                  <select id="agentconsole-field-3c"
                    className="input"
                    value={overrideSubmissionType}
                    onChange={(e) => setOverrideSubmissionType(e.target.value as 'BUG' | 'REQUEST' | 'INCIDENT' | 'OTHER' | '')}
                  >
                    <option value="">Keep Current</option>
                    <option value="BUG">BUG</option>
                    <option value="INCIDENT">INCIDENT</option>
                    <option value="REQUEST">REQUEST</option>
                    <option value="OTHER">OTHER</option>
                  </select>
                </div>
              </div>

              <div>
                <label htmlFor="agentconsole-field-4" className="form-label">Mandatory Override Justification *</label>
                <textarea id="agentconsole-field-4"
                  className="input"
                  rows={3}
                  placeholder="Explain why AI classification is altered (e.g., misclassified infrastructure impact)..."
                  value={overrideReason}
                  onChange={(e) => setOverrideReason(e.target.value)}
                  required
                />
              </div>

              <div style={{ display: 'flex', justifyContent: 'flex-end', gap: 'var(--space-750)', marginTop: 'var(--space-500)', flexWrap: 'wrap' }}>
                <button
                  type="button"
                  onClick={() => setIsOverrideModalOpen(false)}
                  className="btn btn-secondary"
                >
                  Cancel
                </button>
                <button
                  type="submit"
                  disabled={actionLoading}
                  className="btn btn-primary"
                >
                  Confirm &amp; Route
                </button>
              </div>
            </form>
          </div>
        )}
      </ModalDialog>

      {/* Ticket Reassignment Modal */}
      <ModalDialog
        isOpen={Boolean(isReassignModalOpen && selectedTicket)}
        onClose={() => setIsReassignModalOpen(false)}
        title={selectedTicket ? `Reassign Ticket ${selectedTicket.ticketNumber}` : 'Reassign Ticket'}
        maxWidth="520px"
      >
        {selectedTicket && (
          <div>
            <p style={{ fontSize: 'var(--fs-812)', color: 'var(--text-secondary)', marginBottom: 'var(--space-1250)' }}>
              Transfer ownership to a new department, team, or specific resolver.
            </p>

            <form onSubmit={handleReassign} style={{ display: 'flex', flexDirection: 'column', gap: 'var(--space-1000)' }}>
              <div>
                <label htmlFor="agentconsole-field-5" className="form-label">Department</label>
                <select id="agentconsole-field-5"
                  className="input"
                  value={reassignDeptId}
                  onChange={(e) => setReassignDeptId(e.target.value ? Number(e.target.value) : '')}
                >
                  <option value="">Keep current department</option>
                  {departments.map(d => (
                    <option key={d.id} value={d.id}>
                      {d.name} ({d.code})
                    </option>
                  ))}
                </select>
              </div>

              <div className="two-col" style={{ gap: 'var(--space-1000)' }}>
                <div>
                  <label htmlFor="agentconsole-field-6" className="form-label">Assign to Team</label>
                  <input id="agentconsole-field-6"
                    type="text"
                    className="input"
                    placeholder="e.g. SRE-Team-A"
                    value={reassignTeam}
                    onChange={(e) => setReassignTeam(e.target.value)}
                  />
                </div>
                <div>
                  <label htmlFor="agentconsole-field-7" className="form-label">Assign to Username / Email / ID</label>
                  <input id="agentconsole-field-7"
                    type="text"
                    className="input"
                    list="reassign-assignee-options"
                    placeholder="e.g. resolver, hello@gmail.com, EMP-..."
                    value={reassignUsername}
                    onChange={(e) => setReassignUsername(e.target.value)}
                  />
                  <datalist id="reassign-assignee-options">
                    {assignableUsers.map((u) => (
                      <option
                        key={u.id}
                        value={u.username}
                        label={`${u.fullName} (${u.username} • ${u.email} • ${u.employeeId})`}
                      />
                    ))}
                  </datalist>
                </div>
              </div>

              <div>
                <label htmlFor="agentconsole-field-8" className="form-label">Reassignment Reason *</label>
                <textarea id="agentconsole-field-8"
                  className="input"
                  rows={3}
                  placeholder="Reason for transferring ticket..."
                  value={reassignReason}
                  onChange={(e) => setReassignReason(e.target.value)}
                  required
                />
              </div>

              <div style={{ display: 'flex', justifyContent: 'flex-end', gap: 'var(--space-750)', marginTop: 'var(--space-500)', flexWrap: 'wrap' }}>
                <button
                  type="button"
                  onClick={() => setIsReassignModalOpen(false)}
                  className="btn btn-secondary"
                >
                  Cancel
                </button>
                <button
                  type="submit"
                  disabled={actionLoading}
                  className="btn btn-primary"
                >
                  Reassign
                </button>
              </div>
            </form>
          </div>
        )}
      </ModalDialog>
    </div>
  );
};





