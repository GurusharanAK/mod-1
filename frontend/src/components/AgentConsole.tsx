import React, { useState, useEffect, useCallback } from 'react';
import type { TicketSummary, TriageDetails, Department, TicketPriority } from '../types';
import { api } from '../services/api';
import { TicketHistoryView } from './TicketHistoryView';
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
  const [selectedTicket, setSelectedTicket] = useState<TicketSummary | null>(null);
  const [triageDetails, setTriageDetails] = useState<TriageDetails | null>(null);
  const [departments, setDepartments] = useState<Department[]>([]);
  const [loading, setLoading] = useState(false);
  const [actionLoading, setActionLoading] = useState(false);
  const [notification, setNotification] = useState<{ type: 'success' | 'error'; message: string } | null>(null);

  // Override Modal state
  const [isOverrideModalOpen, setIsOverrideModalOpen] = useState(false);
  const [overrideDeptId, setOverrideDeptId] = useState<number | ''>('');
  const [overridePriority, setOverridePriority] = useState<TicketPriority>('P3');
  const [overrideCategory, setOverrideCategory] = useState('SERVICE_REQUEST');
  const [overrideReason, setOverrideReason] = useState('');

  // Reassignment Modal state
  const [isReassignModalOpen, setIsReassignModalOpen] = useState(false);
  const [reassignDeptId, setReassignDeptId] = useState<number | ''>('');
  const [reassignTeam, setReassignTeam] = useState('');
  const [reassignUsername, setReassignUsername] = useState('');
  const [reassignReason, setReassignReason] = useState('');

  const [queueMode, setQueueMode] = useState<'MANUAL' | 'ALL'>('ALL');

  const selectTicket = useCallback(async (ticket: TicketSummary) => {
    setSelectedTicket(ticket);
    try {
      const details = await api.getTriageDetails(ticket.id).catch(() => null);
      setTriageDetails(details);
      
      if (details) {
        setOverridePriority(details.recommendedPriority || 'P3');
        setOverrideCategory(details.category || 'SERVICE_REQUEST');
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
        : api.getTickets({ size: 50 });

      const [queueRes, deptRes] = await Promise.all([
        queuePromise,
        api.getDepartments().catch(() => [] as Department[])
      ]);
      const list = queueRes.content || [];
      setQueue(list);
      setDepartments(deptRes || []);
      if (list.length > 0 && (!selectedTicket || !list.find(t => t.id === selectedTicket.id))) {
        void selectTicket(list[0]);
      }
    } catch (err: any) {
      setNotification({ type: 'error', message: err.message || 'Failed to load triage queue' });
    } finally {
      setLoading(false);
    }
  }, [queueMode, selectedTicket, selectTicket]);

  useEffect(() => {
    let active = true;
    const queuePromise = queueMode === 'MANUAL'
      ? api.getManualTriageQueue(0, 50)
      : api.getTickets({ size: 50 });

    Promise.all([
      queuePromise,
      api.getDepartments().catch(() => [] as Department[])
    ]).then(([queueRes, deptRes]) => {
      if (!active) return;
      const list = queueRes.content || [];
      setQueue(list);
      setDepartments(deptRes || []);
      if (list.length > 0) {
        setSelectedTicket(prev => {
          if (!prev || !list.find(t => t.id === prev.id)) {
            void selectTicket(list[0]);
            return list[0];
          }
          return prev;
        });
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
  }, [queueMode, selectTicket]);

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
        overrideReason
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
    if (score >= 0.85) return '#10b981';
    if (score >= 0.70) return '#f59e0b';
    return '#f43f5e';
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
            <Sparkles color="var(--primary)" size={26} />
            Support Agent • AI Triage &amp; Review Console
          </h1>
          <p style={{ color: 'var(--text-secondary)', margin: '0.25rem 0 0 0', fontSize: '0.875rem' }}>
            Inspect AI recommendations, adjust confidence-flagged tickets, and route to optimal resolver teams.
          </p>
        </div>
        <button
          onClick={() => loadData(queueMode)}
          disabled={loading}
          className="btn btn-secondary"
          style={{ display: 'flex', alignItems: 'center', gap: '0.5rem' }}
        >
          <RefreshCw size={16} className={loading ? 'spin' : ''} />
          Refresh Queue ({queue.length})
        </button>
      </div>

      {/* Main split grid */}
      <div style={{ display: 'grid', gridTemplateColumns: '380px 1fr', gap: '1.5rem' }}>
        {/* Left Column: Triage Queue */}
        <div className="card" style={{ padding: '1.25rem', height: 'calc(100vh - 220px)', overflowY: 'auto' }}>
          <div style={{ display: 'flex', justifyContent: 'space-between', alignItems: 'center', marginBottom: '1rem', paddingBottom: '0.75rem', borderBottom: '1px solid var(--border-subtle)' }}>
            <div style={{ display: 'flex', gap: '0.35rem' }}>
              <button
                type="button"
                onClick={() => setQueueMode('ALL')}
                style={{
                  background: queueMode === 'ALL' ? 'var(--primary)' : 'transparent',
                  color: queueMode === 'ALL' ? '#fff' : 'var(--text-secondary)',
                  border: '1px solid var(--border-subtle)',
                  borderRadius: 'var(--radius-sm)',
                  fontSize: '0.75rem',
                  padding: '0.3rem 0.6rem',
                  cursor: 'pointer',
                  fontWeight: 600
                }}
              >
                All Pipeline
              </button>
              <button
                type="button"
                onClick={() => setQueueMode('MANUAL')}
                style={{
                  background: queueMode === 'MANUAL' ? 'var(--primary)' : 'transparent',
                  color: queueMode === 'MANUAL' ? '#fff' : 'var(--text-secondary)',
                  border: '1px solid var(--border-subtle)',
                  borderRadius: 'var(--radius-sm)',
                  fontSize: '0.75rem',
                  padding: '0.3rem 0.6rem',
                  cursor: 'pointer',
                  fontWeight: 600
                }}
              >
                Manual Review
              </button>
            </div>
            <span className="badge badge-info">{queue.length}</span>
          </div>

          {loading && queue.length === 0 ? (
            <div style={{ textAlign: 'center', padding: '3rem 1rem', color: 'var(--text-muted)' }}>
              <RefreshCw size={24} className="spin" style={{ marginBottom: '0.75rem' }} />
              <div>Fetching pending tickets...</div>
            </div>
          ) : queue.length === 0 ? (
            <div style={{ textAlign: 'center', padding: '3rem 1rem', color: 'var(--text-muted)' }}>
              <CheckCircle2 size={36} color="var(--success)" style={{ marginBottom: '0.75rem', opacity: 0.8 }} />
              <div style={{ fontWeight: 600, color: 'var(--text-primary)' }}>Queue is Clear!</div>
              <p style={{ fontSize: '0.8125rem' }}>All tickets have been auto-triaged above the confidence threshold.</p>
            </div>
          ) : (
            <div style={{ display: 'flex', flexDirection: 'column', gap: '0.75rem' }}>
              {queue.map(ticket => {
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
                      <span className={`badge badge-${ticket.priority?.toLowerCase() || 'p3'}`}>
                        {ticket.priority || 'UNSET'}
                      </span>
                    </div>
                    <div style={{ fontWeight: 600, fontSize: '0.9rem', marginBottom: '0.4rem', color: 'var(--text-primary)', whiteSpace: 'nowrap', overflow: 'hidden', textOverflow: 'ellipsis' }}>
                      {ticket.title}
                    </div>
                    <div style={{ display: 'flex', justifyContent: 'space-between', alignItems: 'center', fontSize: '0.75rem', color: 'var(--text-muted)' }}>
                      <span>{ticket.requesterName}</span>
                      <span>{new Date(ticket.createdAt).toLocaleTimeString([], { hour: '2-digit', minute: '2-digit' })}</span>
                    </div>
                  </div>
                );
              })}
            </div>
          )}
        </div>

        {/* Right Column: Selected Ticket Triage Assessment */}
        {selectedTicket ? (
          <div style={{ display: 'flex', flexDirection: 'column', gap: '1.25rem', height: 'calc(100vh - 220px)', overflowY: 'auto' }}>
            {/* Top Ticket Overview Card */}
            <div className="card" style={{ padding: '1.5rem' }}>
              <div style={{ display: 'flex', justifyContent: 'space-between', alignItems: 'flex-start', marginBottom: '1rem' }}>
                <div>
                  <div style={{ display: 'flex', alignItems: 'center', gap: '0.75rem', marginBottom: '0.35rem' }}>
                    <span style={{ fontSize: '1.25rem', fontWeight: 700, color: 'var(--primary)' }}>
                      {selectedTicket.ticketNumber}
                    </span>
                    <span className="badge badge-info">{selectedTicket.submissionType}</span>
                    <span className="badge badge-warning">{selectedTicket.status}</span>
                  </div>
                  <h2 style={{ fontSize: '1.25rem', fontWeight: 600, margin: '0 0 0.5rem 0' }}>
                    {selectedTicket.title}
                  </h2>
                </div>
                
                {/* Actions */}
                <div style={{ display: 'flex', gap: '0.5rem' }}>
                  <button
                    onClick={() => setIsReassignModalOpen(true)}
                    className="btn btn-secondary"
                    style={{ fontSize: '0.8125rem', display: 'flex', alignItems: 'center', gap: '0.35rem' }}
                  >
                    <ArrowRightLeft size={14} /> Reassign
                  </button>
                  <button
                    onClick={() => setIsOverrideModalOpen(true)}
                    className="btn btn-secondary"
                    style={{ fontSize: '0.8125rem', display: 'flex', alignItems: 'center', gap: '0.35rem' }}
                  >
                    <AlertTriangle size={14} color="#f59e0b" /> Human Override
                  </button>
                  <button
                    onClick={handleConfirmTriage}
                    disabled={actionLoading}
                    className="btn btn-primary"
                    style={{ fontSize: '0.8125rem', display: 'flex', alignItems: 'center', gap: '0.35rem' }}
                  >
                    <CheckCircle2 size={14} /> Confirm Recommendation
                  </button>
                </div>
              </div>

              <p style={{ color: 'var(--text-secondary)', fontSize: '0.9rem', lineHeight: 1.6, background: 'rgba(0,0,0,0.2)', padding: '1rem', borderRadius: 'var(--radius-md)' }}>
                {selectedTicket.description}
              </p>

              <div style={{ display: 'grid', gridTemplateColumns: 'repeat(auto-fit, minmax(200px, 1fr))', gap: '1rem', marginTop: '1rem', fontSize: '0.8125rem' }}>
                <div>
                  <span style={{ color: 'var(--text-muted)' }}>Requester: </span>
                  <span style={{ fontWeight: 600 }}>{selectedTicket.requesterName}</span>
                </div>
                <div>
                  <span style={{ color: 'var(--text-muted)' }}>Department: </span>
                  <span style={{ fontWeight: 600 }}>{selectedTicket.requesterDepartment}</span>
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
            </div>

            {/* AI Recommendation Deep-Dive */}
            {triageDetails ? (
              <div className="card" style={{ padding: '1.5rem', border: '1px solid rgba(99, 102, 241, 0.3)', background: 'linear-gradient(180deg, rgba(30, 41, 59, 0.7) 0%, rgba(15, 23, 42, 0.8) 100%)' }}>
                <div style={{ display: 'flex', justifyContent: 'space-between', alignItems: 'center', marginBottom: '1.25rem' }}>
                  <div style={{ display: 'flex', alignItems: 'center', gap: '0.5rem' }}>
                    <Sparkles size={20} color="var(--primary)" />
                    <span style={{ fontWeight: 700, fontSize: '1rem' }}>AI Triage Recommendation Breakdown</span>
                  </div>
                  <div style={{ display: 'flex', alignItems: 'center', gap: '0.75rem' }}>
                    <span style={{ fontSize: '0.8125rem', color: 'var(--text-muted)' }}>Confidence Score:</span>
                    <div style={{
                      display: 'flex',
                      alignItems: 'center',
                      gap: '0.4rem',
                      fontWeight: 800,
                      fontSize: '1rem',
                      color: getConfidenceColor(triageDetails.confidenceScore)
                    }}>
                      {Math.round(triageDetails.confidenceScore * 100)}%
                    </div>
                  </div>
                </div>

                {/* Progress bar */}
                <div style={{ width: '100%', height: 6, background: 'rgba(255,255,255,0.1)', borderRadius: 3, overflow: 'hidden', marginBottom: '1.5rem' }}>
                  <div style={{
                    width: `${Math.round(triageDetails.confidenceScore * 100)}%`,
                    height: '100%',
                    background: getConfidenceColor(triageDetails.confidenceScore),
                    transition: 'width 0.4s ease'
                  }} />
                </div>

                <div style={{ display: 'grid', gridTemplateColumns: '1fr 1fr', gap: '1.25rem', marginBottom: '1.25rem' }}>
                  <div style={{ padding: '1rem', background: 'rgba(0,0,0,0.25)', borderRadius: 'var(--radius-md)' }}>
                    <div style={{ fontSize: '0.75rem', color: 'var(--text-muted)', marginBottom: '0.25rem' }}>RECOMMENDED RESOLVER DEPARTMENT</div>
                    <div style={{ fontSize: '1.1rem', fontWeight: 700, color: 'var(--text-primary)' }}>
                      {triageDetails.recommendedDepartmentName || triageDetails.recommendedDepartment || 'Unassigned'}
                    </div>
                  </div>
                  <div style={{ padding: '1rem', background: 'rgba(0,0,0,0.25)', borderRadius: 'var(--radius-md)' }}>
                    <div style={{ fontSize: '0.75rem', color: 'var(--text-muted)', marginBottom: '0.25rem' }}>RECOMMENDED PRIORITY</div>
                    <div style={{ display: 'flex', alignItems: 'center', gap: '0.5rem' }}>
                      <span className={`badge badge-${(triageDetails.recommendedPriority || 'P3').toLowerCase()}`} style={{ fontSize: '0.9rem', padding: '0.35rem 0.75rem' }}>
                        {triageDetails.recommendedPriority || 'P3'}
                      </span>
                    </div>
                  </div>
                </div>

                {/* AI Rationale */}
                <div style={{ marginBottom: '1.25rem' }}>
                  <div style={{ fontSize: '0.8125rem', fontWeight: 600, color: 'var(--text-secondary)', marginBottom: '0.4rem', display: 'flex', alignItems: 'center', gap: '0.4rem' }}>
                    <FileText size={15} /> AI Decision Rationale
                  </div>
                  <div style={{ fontSize: '0.875rem', color: 'var(--text-secondary)', background: 'rgba(0,0,0,0.2)', padding: '0.875rem', borderRadius: 'var(--radius-md)', borderLeft: '3px solid var(--primary)' }}>
                    {triageDetails.rationale || 'Assessed based on ticket context, keywords, and affected systems.'}
                  </div>
                </div>

                {/* Extracted Symptoms & Urgency Indicators */}
                <div style={{ display: 'grid', gridTemplateColumns: '1fr 1fr', gap: '1rem' }}>
                  <div>
                    <div style={{ fontSize: '0.8125rem', fontWeight: 600, color: 'var(--text-secondary)', marginBottom: '0.4rem', display: 'flex', alignItems: 'center', gap: '0.4rem' }}>
                      <Tag size={14} /> Extracted Symptoms
                    </div>
                    <div style={{ display: 'flex', flexWrap: 'wrap', gap: '0.35rem' }}>
                      {(() => {
                        const symptoms = parseArrayField(triageDetails.extractedSymptoms);
                        return symptoms.length > 0 ? (
                          symptoms.map((sym, i) => (
                            <span key={i} style={{ background: 'rgba(99, 102, 241, 0.15)', color: '#a5b4fc', fontSize: '0.75rem', padding: '0.2rem 0.5rem', borderRadius: 'var(--radius-sm)' }}>
                              {sym}
                            </span>
                          ))
                        ) : (
                          <span style={{ fontSize: '0.75rem', color: 'var(--text-muted)' }}>None extracted</span>
                        );
                      })()}
                    </div>
                  </div>

                  <div>
                    <div style={{ fontSize: '0.8125rem', fontWeight: 600, color: 'var(--text-secondary)', marginBottom: '0.4rem', display: 'flex', alignItems: 'center', gap: '0.4rem' }}>
                      <Zap size={14} color="#f59e0b" /> Urgency Indicators
                    </div>
                    <div style={{ display: 'flex', flexWrap: 'wrap', gap: '0.35rem' }}>
                      {(() => {
                        const urgencies = parseArrayField(triageDetails.urgencyIndicators);
                        return urgencies.length > 0 ? (
                          urgencies.map((urg, i) => (
                            <span key={i} style={{ background: 'rgba(245, 158, 11, 0.15)', color: '#fcd34d', fontSize: '0.75rem', padding: '0.2rem 0.5rem', borderRadius: 'var(--radius-sm)' }}>
                              {urg}
                            </span>
                          ))
                        ) : (
                          <span style={{ fontSize: '0.75rem', color: 'var(--text-muted)' }}>Normal urgency</span>
                        );
                      })()}
                    </div>
                  </div>
                </div>

                {/* Override History if any */}
                {triageDetails.overrides && triageDetails.overrides.length > 0 && (
                  <div style={{ marginTop: '1.5rem', paddingTop: '1rem', borderTop: '1px solid var(--border-subtle)' }}>
                    <div style={{ fontSize: '0.8125rem', fontWeight: 600, color: 'var(--text-secondary)', marginBottom: '0.5rem' }}>
                      Past Human Overrides ({triageDetails.overrides.length})
                    </div>
                    <div style={{ display: 'flex', flexDirection: 'column', gap: '0.5rem' }}>
                      {triageDetails.overrides.map((ovr, i) => (
                        <div key={ovr.id || i} style={{ fontSize: '0.8125rem', padding: '0.6rem 0.8rem', background: 'rgba(255,255,255,0.03)', borderRadius: 'var(--radius-sm)', borderLeft: '2px solid #f59e0b' }}>
                          <span style={{ fontWeight: 600 }}>{ovr.overriddenByName}</span> changed <b>{ovr.fieldName || 'attribute'}</b> to <b>{ovr.newValue || ovr.newDepartmentName || 'updated value'}</b>.
                          <div style={{ color: 'var(--text-muted)', marginTop: '0.2rem' }}>Reason: "{ovr.overrideReason}"</div>
                        </div>
                      ))}
                    </div>
                  </div>
                )}
              </div>
            ) : (
              <div className="card" style={{ padding: '2rem', textAlign: 'center', color: 'var(--text-muted)' }}>
                <HelpCircle size={32} style={{ marginBottom: '0.5rem', opacity: 0.5 }} />
                <div>No automated AI triage profile recorded for this ticket.</div>
                <p style={{ fontSize: '0.8125rem' }}>Use Human Override to assign department and priority manually.</p>
              </div>
            )}

            {/* Lifecycle Transition History (F-12) */}
            <div style={{ marginTop: '1.25rem' }}>
              <TicketHistoryView ticketId={selectedTicket.id} />
            </div>
          </div>
        ) : (
          <div className="card" style={{ display: 'flex', flexDirection: 'column', alignItems: 'center', justifyContent: 'center', height: 'calc(100vh - 220px)', color: 'var(--text-muted)' }}>
            <FileText size={48} style={{ opacity: 0.3, marginBottom: '1rem' }} />
            <div style={{ fontSize: '1.1rem', fontWeight: 600, color: 'var(--text-primary)' }}>Select a Ticket from Queue</div>
            <p style={{ fontSize: '0.875rem' }}>Click any ticket on the left panel to inspect the AI triage recommendation.</p>
          </div>
        )}
      </div>

      {/* Human Override Modal */}
      {isOverrideModalOpen && selectedTicket && (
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
          <div className="card" style={{ width: '100%', maxWidth: 520, padding: '1.75rem', position: 'relative' }}>
            <h2 style={{ fontSize: '1.25rem', fontWeight: 700, margin: '0 0 0.5rem 0', display: 'flex', alignItems: 'center', gap: '0.5rem' }}>
              <AlertTriangle size={20} color="#f59e0b" />
              Human Override for {selectedTicket.ticketNumber}
            </h2>
            <p style={{ fontSize: '0.8125rem', color: 'var(--text-secondary)', marginBottom: '1.25rem' }}>
              Override AI decisions with audit logging. A detailed justification is required.
            </p>

            <form onSubmit={handleOverrideTriage} style={{ display: 'flex', flexDirection: 'column', gap: '1rem' }}>
              <div>
                <label className="form-label">Target Resolver Department *</label>
                <select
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

              <div style={{ display: 'grid', gridTemplateColumns: '1fr 1fr', gap: '1rem' }}>
                <div>
                  <label className="form-label">Priority *</label>
                  <select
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
                  <label className="form-label">Category</label>
                  <input
                    type="text"
                    className="input"
                    value={overrideCategory}
                    onChange={(e) => setOverrideCategory(e.target.value)}
                    required
                  />
                </div>
              </div>

              <div>
                <label className="form-label">Mandatory Override Justification *</label>
                <textarea
                  className="input"
                  rows={3}
                  placeholder="Explain why AI classification is altered (e.g., misclassified infrastructure impact)..."
                  value={overrideReason}
                  onChange={(e) => setOverrideReason(e.target.value)}
                  required
                />
              </div>

              <div style={{ display: 'flex', justifyContent: 'flex-end', gap: '0.75rem', marginTop: '0.5rem' }}>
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
        </div>
      )}

      {/* Ticket Reassignment Modal */}
      {isReassignModalOpen && selectedTicket && (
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
              <ArrowRightLeft size={20} color="var(--primary)" />
              Reassign Ticket {selectedTicket.ticketNumber}
            </h2>
            <p style={{ fontSize: '0.8125rem', color: 'var(--text-secondary)', marginBottom: '1.25rem' }}>
              Transfer ownership to a new department, team, or specific resolver.
            </p>

            <form onSubmit={handleReassign} style={{ display: 'flex', flexDirection: 'column', gap: '1rem' }}>
              <div>
                <label className="form-label">Department</label>
                <select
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

              <div style={{ display: 'grid', gridTemplateColumns: '1fr 1fr', gap: '1rem' }}>
                <div>
                  <label className="form-label">Assign to Team</label>
                  <input
                    type="text"
                    className="input"
                    placeholder="e.g. SRE-Team-A"
                    value={reassignTeam}
                    onChange={(e) => setReassignTeam(e.target.value)}
                  />
                </div>
                <div>
                  <label className="form-label">Assign to Username</label>
                  <input
                    type="text"
                    className="input"
                    placeholder="e.g. resolver.charlie"
                    value={reassignUsername}
                    onChange={(e) => setReassignUsername(e.target.value)}
                  />
                </div>
              </div>

              <div>
                <label className="form-label">Reassignment Reason *</label>
                <textarea
                  className="input"
                  rows={3}
                  placeholder="Reason for transferring ticket..."
                  value={reassignReason}
                  onChange={(e) => setReassignReason(e.target.value)}
                  required
                />
              </div>

              <div style={{ display: 'flex', justifyContent: 'flex-end', gap: '0.75rem', marginTop: '0.5rem' }}>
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
        </div>
      )}
    </div>
  );
};
